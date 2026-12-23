package fit.daft.training.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.roundToLong

/**
 * Reads stored ride and health rows, also those written by the Capacitor app and restored from its
 * backup (`if` for the intensity, `durability` nested by kJ, `restingHr`, empty bests as null). A row
 * that can't be read gives null, so one bad row never empties a whole page.
 */
object StoredRows {
    private val json = Json { ignoreUnknownKeys = true }
    private val WHOLE = setOf(
        "start", "version", "movingSeconds", "lthr", "runningPace", "rating", "rpe", "runVersion", "fileVersion", "updatedAt",
    )
    private val CURVES = setOf("best", "bestGap", "bestPace", "bestEfforts", "bestRunPower")

    private fun number(el: JsonElement?): Double? = (el as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    private fun numbersOnly(el: JsonElement): JsonObject =
        JsonObject((el as? JsonObject).orEmpty().filterValues { number(it) != null })

    private fun plain(row: JsonObject): LinkedHashMap<String, JsonElement> {
        val out = LinkedHashMap<String, JsonElement>()
        for ((k, v) in row) {
            if (v is JsonNull) continue
            out[k] = if (k in WHOLE) number(v)?.let { JsonPrimitive(it.roundToLong()) } ?: v else v
        }
        return out
    }

    fun ride(row: JsonObject): RideSummary? {
        if ((row["deleted"] as? JsonPrimitive)?.booleanOrNull == true) return null
        val out = plain(row)
        for (k in CURVES) out[k]?.let { out[k] = numbersOnly(it) }
        if ("intensity" !in out) out["if"]?.let { out["intensity"] = it }
        if ("notes" !in out) out["note"]?.let { out["notes"] = it }
        (out["zoneSeconds"] as? JsonArray)?.let { z -> out["zoneSeconds"] = JsonArray(z.map { JsonPrimitive(number(it) ?: 0.0) }) }
        (out["durability"] as? JsonObject)?.let { d ->
            val flat = LinkedHashMap<String, JsonElement>()
            for ((kj, v) in d) {
                if (v is JsonObject) for ((sec, watts) in v) number(watts)?.let { flat["$kj:$sec"] = JsonPrimitive(it) }
                else number(v)?.let { flat[kj] = JsonPrimitive(it) }
            }
            out["durability"] = JsonObject(flat)
        }
        return runCatching { json.decodeFromJsonElement(RideSummary.serializer(), JsonObject(out)) }.getOrNull()
    }

    fun wellness(row: JsonObject): WellnessDay? {
        val out = plain(row)
        out["restingHr"]?.let { if ("rhr" !in out) out["rhr"] = it; if ("restingHR" !in out) out["restingHR"] = it }
        (out["hrvBaseline"] as? JsonObject)?.let { b ->
            number(b["low"])?.let { out["hrvBaselineLow"] = JsonPrimitive(it) }
            number(b["high"])?.let { out["hrvBaselineHigh"] = JsonPrimitive(it) }
        }
        return runCatching { json.decodeFromJsonElement(WellnessDay.serializer(), JsonObject(out)) }.getOrNull()
    }
}
