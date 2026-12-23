package fit.daft.sync.phonelink

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.training.history.Wellness
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs

/**
 * What a planned workout, a rating or a library workout says, without what a device noted on it
 * (times, sync marks). The phone and the computer both work out a record's version from this: a
 * change names the version it was made on (`base`), and a sync alone never makes a new one.
 *
 * Ported from `src/daft-backend/phone-records.js`; the web app has to get the same versions.
 */
object PhoneRecords {
    /** A day's health values that travel between devices, by the names both apps use for them. */
    val METRIC_FIELDS: List<String> = listOf(
        "hrv", "hrvWeekly", "hrvBaseline", "hrvStatus", "restingHr", "sleepSeconds", "sleepScore",
        "bodyBattery", "stress", "spo2", "weight", "vo2max",
    )

    val FIELDS: Map<String, List<String>> = mapOf(
        "plan" to listOf("day", "kind", "event", "name", "workout", "rideId", "original"),
        "ratings" to listOf("rpe", "notes", "aiNotes", "shoeId", "bikeId"),
        "bikes" to listOf("name", "type", "isDefault", "startDate", "initialKm", "serviceKm", "servicedAt", "defaults", "retiredAt", "addedAt"),
        "shoes" to listOf("name", "brand", "startMeters", "retireMeters", "isDefault", "defaults", "retiredAt", "addedAt"),
        "wellness" to METRIC_FIELDS + "sources",
        "share-requests" to listOf("rideId", "audience", "circle", "withFile"),
        "sign-requests" to listOf("type", "rules", "coordinate", "rideId", "circle", "post", "bundle", "awardIds", "rideIds", "partAwardIds"),
    )

    /** A device's own notes on a record of any other collection. */
    private val NOTES = setOf("id", "dirty", "updatedAt", "from")

    val ASKS: Set<String> = setOf("share-requests", "sign-requests")

    fun contentOf(collection: String, record: JsonObject?): JsonObject {
        if (record == null) return JsonObject(emptyMap())
        val keys = FIELDS[collection] ?: record.keys.filter { it !in NOTES }
        val out = LinkedHashMap<String, JsonElement>()
        for (k in keys) record[k]?.takeIf { it !is JsonNull }?.let { out[k] = it }
        return JsonObject(out)
    }

    /** JSON with sorted keys, so equal records print alike, character for character as the web app prints them. */
    fun stableJson(el: JsonElement): String = when (el) {
        JsonNull -> "null"
        is JsonPrimitive -> if (el.isString) quoted(el.content) else el.booleanOrNull?.toString() ?: number(el.content)
        is JsonArray -> el.joinToString(prefix = "[", postfix = "]", separator = ",") { stableJson(it) }
        is JsonObject -> el.keys.sorted().joinToString(prefix = "{", postfix = "}", separator = ",") { k ->
            "${quoted(k)}:${stableJson(el.getValue(k))}"
        }
    }

    private fun quoted(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
        append('"')
    }

    /** A number as JavaScript prints it: 40.0 is `40`, 1.0E-7 is `1e-7`. */
    private fun number(text: String): String {
        val d = text.toDoubleOrNull() ?: return text
        if (d == 0.0) return "0"
        val sign = if (d < 0) "-" else ""
        val printed = abs(d).toString().uppercase()
        val mantissa = printed.substringBefore('E')
        val exponent = printed.substringAfter('E', "0").toInt()
        val whole = mantissa.substringBefore('.')
        val fraction = mantissa.substringAfter('.', "").trimEnd('0')
        val all = (whole + fraction)
        val digits = all.trimStart('0').trimEnd('0').ifEmpty { "0" }
        // the decimal point's place, counted from the first digit that isn't 0
        val point = whole.length + exponent - (all.length - all.trimStart('0').length)
        val body = when {
            point in digits.length..21 -> digits + "0".repeat(point - digits.length)
            point in 1..21 -> digits.substring(0, point) + "." + digits.substring(point)
            point in -5..0 -> "0." + "0".repeat(-point) + digits
            else -> {
                val e = point - 1
                digits.take(1) + (if (digits.length > 1) "." + digits.drop(1) else "") + "e" + (if (e < 0) "-" else "+") + abs(e)
            }
        }
        return sign + body
    }

    fun isDeleted(record: JsonObject?): Boolean = (record?.get("deleted") as? JsonPrimitive)?.booleanOrNull == true

    /** The version of a record; "none" when there is none, or it says nothing (a rating that was taken away). */
    fun versionOf(collection: String, record: JsonObject?): String {
        val content = if (record == null || isDeleted(record)) JsonObject(emptyMap()) else contentOf(collection, record)
        if (content.isEmpty()) return NONE
        return ByteEncoding.bytesToHex(CryptoPrimitives.sha256(stableJson(content).encodeToByteArray()))
    }

    // --- health data: one record a day, each value with where it came from ---

    private fun rank(source: String?): Int = Wellness.SOURCE_PRECEDENCE[source] ?: 0

    private fun text(o: JsonObject?, key: String): String? = (o?.get(key) as? JsonPrimitive)?.contentOrNull

    /** The value of a health field, also from a row this app stored (its own names, sources beside them). */
    private fun metric(row: JsonObject, field: String): JsonElement? {
        fun known(k: String) = row[k]?.takeIf { it !is JsonNull }
        return known(field) ?: when (field) {
            "restingHr" -> known("rhr") ?: known("restingHR")
            "hrvBaseline" -> {
                val low = known("hrvBaselineLow")
                val high = known("hrvBaselineHigh")
                if (low != null && high != null) JsonObject(mapOf("low" to low, "high" to high)) else null
            }
            else -> null
        }
    }

    /** A day's values and their sources, nothing else. */
    fun healthOf(row: JsonObject?): JsonObject {
        if (row == null) return JsonObject(emptyMap())
        val out = LinkedHashMap<String, JsonElement>()
        val from = LinkedHashMap<String, JsonElement>()
        val sources = row["sources"] as? JsonObject
        val own = row["fieldSources"] as? JsonObject
        for (f in METRIC_FIELDS) {
            val v = metric(row, f) ?: continue
            out[f] = v
            val s = text(sources, f) ?: text(own, if (f == "restingHr") "rhr" else f) ?: text(own, "hrv").takeIf { f == "hrvBaseline" } ?: text(row, "source")?.takeIf { rank(it) > 0 } ?: "garmin"
            from[f] = JsonPrimitive(s)
        }
        if (out.isEmpty()) return JsonObject(emptyMap())
        return JsonObject(out + ("sources" to JsonObject(from)))
    }

    /**
     * The values of [mine] that go before those of [theirs]: missing there, or from a better source.
     * With [equal] also other values from as good a source. Null when there are none.
     */
    fun healthOver(theirs: JsonObject?, mine: JsonObject?, equal: Boolean = false): JsonObject? {
        val a = healthOf(theirs)
        val b = healthOf(mine)
        val aFrom = a["sources"] as? JsonObject
        val bFrom = b["sources"] as? JsonObject
        val out = LinkedHashMap<String, JsonElement>()
        val from = LinkedHashMap<String, JsonElement>()
        for (f in METRIC_FIELDS) {
            val v = b[f] ?: continue
            val old = a[f]
            val better = old == null || rank(text(bFrom, f)) > rank(text(aFrom, f))
            val other = equal && old != null && text(bFrom, f) == text(aFrom, f) && stableJson(v) != stableJson(old)
            if (!better && !other) continue
            out[f] = v
            from[f] = bFrom!!.getValue(f)
        }
        return if (out.isEmpty()) null else JsonObject(out + ("sources" to JsonObject(from)))
    }

    /** [values] (from [healthOver]) written into a day's stored row, under this app's own names. */
    fun withHealth(row: JsonObject?, day: String, rider: String, values: JsonObject, now: Long): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(row ?: emptyMap())
        val had = healthOf(row)["sources"] as? JsonObject
        val fieldSources = LinkedHashMap<String, JsonElement>()
        had?.forEach { (f, s) -> fieldSources[if (f == "restingHr") "rhr" else f] = s }
        (row?.get("fieldSources") as? JsonObject)?.let { fieldSources.putAll(it) }
        val sources = values["sources"] as? JsonObject
        for (f in METRIC_FIELDS) {
            val v = values[f] ?: continue
            val s = sources?.get(f) ?: continue
            when (f) {
                "restingHr" -> {
                    out["rhr"] = v
                    out["restingHR"] = v
                    out.remove("restingHr")
                    fieldSources["rhr"] = s
                }
                "hrvBaseline" -> {
                    (v as? JsonObject)?.let { b ->
                        b["low"]?.let { out["hrvBaselineLow"] = it }
                        b["high"]?.let { out["hrvBaselineHigh"] = it }
                    }
                    out.remove("hrvBaseline")
                    fieldSources["hrvBaseline"] = s
                }
                else -> {
                    out[f] = v
                    if (f == "sleepSeconds") out["sleep"] = v
                    fieldSources[f] = s
                }
            }
        }
        out.remove("sources")
        out["id"] = row?.get("id") ?: JsonPrimitive(Wellness.wellnessRecordId(rider, day))
        out["rider"] = row?.get("rider") ?: JsonPrimitive(rider.ifBlank { "default" })
        out["day"] = JsonPrimitive(day)
        out["fieldSources"] = JsonObject(fieldSources)
        out["source"] = JsonPrimitive(fieldSources.values.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.maxByOrNull(::rank) ?: "garmin")
        out["updatedAt"] = JsonPrimitive(now)
        return JsonObject(out)
    }

    /** Whether these are health values as a device may send them: known fields, positive numbers, known sources. */
    fun isHealth(data: JsonObject): Boolean {
        val sources = data["sources"] as? JsonObject ?: return false
        if ((data.keys - "sources").let { it.isEmpty() || !METRIC_FIELDS.containsAll(it) || it != sources.keys }) return false
        if (sources.values.any { rank((it as? JsonPrimitive)?.contentOrNull) == 0 }) return false
        fun number(el: JsonElement?): Double? = (el as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
        return data.filterKeys { it != "sources" }.all { (f, v) ->
            when (f) {
                "hrvStatus" -> (v as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() && it.content.length <= 100 } == true
                "hrvBaseline" -> (v as? JsonObject)?.let { b -> b.keys == setOf("low", "high") && b.values.all { (number(it) ?: 0.0) > 0 } } == true
                "stress" -> (number(v) ?: -1.0) >= 0
                else -> (number(v) ?: 0.0) > 0
            }
        }
    }

    const val NONE: String = "none"
}
