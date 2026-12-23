package fit.daft.sync.social

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.ChallengeBlobRef
import fit.daft.protocol.ChallengeJson
import fit.daft.protocol.ChallengeV2Input
import fit.daft.protocol.Circles
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * A Challenge Studio bundle: what a computer asks the phone to publish in one go, after one yes on
 * the phone. Up to 13 challenges in order (a quest's stages before the quest), the circles to post
 * the last one to with a note, and the files they point at. Nothing in it is secret.
 *
 * The computer makes it with [build]; the phone reads it with [check] before it waits for the
 * rider, and again before signing. Ported from `src/daft-backend/studio-bundle.js`.
 */
class StudioBundle private constructor(
    val bundleId: String,
    val definitions: List<ChallengeV2Input>,
    val circles: List<String>,
    val noteText: String,
    val assets: Map<String, ByteArray>,
) {
    val main: ChallengeV2Input get() = definitions.last()
    /** a quest's number of stages, else 0 */
    val stages: Int get() = (main.spec.block as? BlockSpec.Quest)?.parts?.size ?: 0

    companion object {
        const val MAX_DEFINITIONS: Int = 13
        const val MAX_CIRCLES: Int = 8
        const val NOTE_MAX: Int = 1000
        const val ASSETS_MAX_BYTES: Int = 256 * 1024
        private val KEYS = setOf("assets", "bundleId", "circles", "definitions", "noteText")

        /** One challenge (and its file), to some circles. */
        fun build(input: ChallengeV2Input, asset: ByteArray? = null, circles: List<String> = emptyList(), noteText: String = ""): JsonObject {
            val hash = asset?.let { ByteEncoding.bytesToHex(CryptoPrimitives.sha256(it)) }
            val kind = if (input.spec.block is BlockSpec.Segment) "segment" else "workout"
            val full = input.copy(blob = hash?.let { ChallengeBlobRef(it, kind) })
            val bundle = buildJsonObject {
                put("bundleId", Circles.newCircleId())
                put("definitions", buildJsonArray { add(ChallengeJson.inputToJson(full)) })
                put("circles", buildJsonArray { circles.forEach { add(it) } })
                put("noteText", noteText)
                put(
                    "assets",
                    buildJsonArray {
                        if (asset != null) add(buildJsonObject { put("sha256", hash); put("kind", kind); put("base64", ByteEncoding.bytesToBase64(asset)) })
                    },
                )
            }
            if (check(bundle) == null) throw ShareException("Not a Studio bundle")
            return bundle
        }

        private fun text(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        /** The bundle, unpacked; null when anything is off. */
        fun check(raw: JsonElement?): StudioBundle? {
            val b = raw as? JsonObject ?: return null
            if (b.keys != KEYS) return null
            val id = text(b["bundleId"])?.takeIf { ProtocolValidation.isHex32(it) } ?: return null
            val circles = (b["circles"] as? JsonArray)?.map { text(it)?.takeIf(ProtocolValidation::isHex32) ?: return null } ?: return null
            val note = text(b["noteText"]) ?: return null
            val files = b["assets"] as? JsonArray ?: return null
            val defs = b["definitions"] as? JsonArray ?: return null
            if (circles.size > MAX_CIRCLES || note.length > NOTE_MAX || files.size > MAX_DEFINITIONS || defs.size !in 1..MAX_DEFINITIONS) return null
            val assets = HashMap<String, ByteArray>()
            for (f in files) {
                val o = f as? JsonObject ?: return null
                if (o.keys != setOf("base64", "kind", "sha256") || text(o["kind"]) !in setOf("segment", "workout")) return null
                val bytes = runCatching { ByteEncoding.base64ToBytes(text(o["base64"])!!) }.getOrNull() ?: return null
                if (assets.values.sumOf { it.size } + bytes.size > ASSETS_MAX_BYTES) return null
                val sha = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes))
                if (sha != text(o["sha256"])) return null
                assets[sha] = bytes
            }
            val inputs = defs.map { ChallengeJson.inputFromJson(it) ?: return null }
            if (inputs.map { it.id }.toSet().size != inputs.size) return null
            if (inputs.any { i -> i.blob?.let { it.sha256 !in assets } == true }) return null
            return StudioBundle(id, inputs, circles, note, assets)
        }
    }
}
