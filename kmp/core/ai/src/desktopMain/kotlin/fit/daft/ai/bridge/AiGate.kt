package fit.daft.ai.bridge

import fit.daft.ai.coach.CoachContract
import fit.daft.ai.coach.CoachError
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Exact Kotlin port of `createGate` in `electron/ai-bridge.cjs`.
 * Enforces `v == 1`, valid bearer token, tool existence, scope authorization,
 * mid-request revocation re-check, output allowlist filtering, and `assertNoSecrets`.
 */
class AiGate(
    private val grants: AiGrants,
    private val ask: suspend (tool: String, args: JsonObject, scopes: List<String>, rider: String) -> JsonElement,
    private val output: Map<String, CoachContract.Shape> = CoachContract.OUTPUT,
) {
    suspend fun answer(req: JsonElement?): JsonObject {
        val obj = req as? JsonObject ?: return CoachContract.refusalJson("bad-request")
        val v = (obj["v"] as? JsonPrimitive)?.intOrNull
        if (v != 1) return CoachContract.refusalJson("bad-request")

        val token = (obj["token"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val grant = grants.check(token) ?: return CoachContract.refusalJson("bad-key")

        val tool = (obj["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: return CoachContract.refusalJson("bad-request")
        val requiredScope = CoachContract.TOOLS[tool] ?: return CoachContract.refusalJson("bad-request")

        val argsEl = obj["args"]
        val args = when (argsEl) {
            null, is JsonNull -> buildJsonObject {}
            is JsonObject -> argsEl
            else -> return CoachContract.refusalJson("bad-request")
        }

        if (requiredScope !in grant.scopes) {
            return CoachContract.refusalJson("no-$requiredScope")
        }

        grants.used(grant.id)

        val result = try {
            ask(tool, args, grant.scopes, grant.rider)
        } catch (e: CoachError) {
            if (!grants.has(grant.id)) return CoachContract.refusalJson("bad-key")
            return try {
                val safeMsg = e.message?.take(2000)
                CoachContract.assertNoSecrets(safeMsg)
                CoachContract.refusalJson(e.code, safeMsg)
            } catch (_: CoachError) {
                CoachContract.refusalJson("refused")
            }
        } catch (_: Throwable) {
            return CoachContract.refusalJson("failed")
        }

        // Revoked while working: drop the answer completely
        if (!grants.has(grant.id)) return CoachContract.refusalJson("bad-key")

        return try {
            val filtered = CoachContract.allow(output[tool], result, grant.scopes) ?: buildJsonObject {}
            CoachContract.assertNoSecrets(filtered)
            CoachContract.okJson(filtered)
        } catch (_: CoachError) {
            CoachContract.refusalJson("refused")
        }
    }
}
