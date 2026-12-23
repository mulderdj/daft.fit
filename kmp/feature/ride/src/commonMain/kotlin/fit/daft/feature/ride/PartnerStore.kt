package fit.daft.feature.ride

import fit.daft.domain.partner.PartnerAttempt
import fit.daft.domain.partner.PartnerResult
import fit.daft.domain.partner.VirtualPartner
import fit.daft.training.history.KeyValueStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The best rides kept per route for the virtual partner (web `partner:routes`: `{key: [{date, time, splits}]}`). */
internal object PartnerStore {
    const val KV_KEY: String = "daft.partner.routes"

    private fun all(kv: KeyValueStore): JsonObject =
        kv.getString(KV_KEY)?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())

    fun attempts(kv: KeyValueStore, routeKey: String?): List<PartnerAttempt> =
        (all(kv)[routeKey ?: return emptyList()] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            PartnerAttempt(
                dateMs = (o["date"] as? JsonPrimitive)?.longOrNull ?: 0L,
                time = (o["time"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null,
                splits = (o["splits"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull },
            )
        }

    fun save(kv: KeyValueStore, result: PartnerResult) {
        val kept = VirtualPartner.mergeAttempts(attempts(kv, result.routeKey), result.attempt)
        val rows = JsonArray(
            kept.map { a ->
                buildJsonObject {
                    put("date", a.dateMs)
                    put("time", a.time)
                    put("splits", JsonArray(a.splits.map { JsonPrimitive(it) }))
                }
            },
        )
        kv.putString(KV_KEY, JsonObject(all(kv) + (result.routeKey to rows)).toString())
    }
}
