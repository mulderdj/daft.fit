package fit.daft.connectors

import kotlin.math.abs
import fit.daft.domain.workouts.secondsForDistance
import fit.daft.domain.model.TextCue
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.fit.FitCrc
import fit.daft.training.fit.FileSummary
import fit.daft.training.history.Summary
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.training.model.WellnessDay
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.delay
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class IntervalsConnectorError(
    message: String,
    val code: String = "intervals-error",
    val status: Int = 0,
    val revoked: Boolean = false,
    val rateLimited: Boolean = false,
    val retryAfterMs: Long = 0L,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class IntervalsStatus(
    val state: String,
    val connected: Boolean,
    val athleteId: String,
    val rateLimitedUntil: Long?,
    val lastSyncAt: Long?,
    val lastError: String?,
)

data class IntervalsPlanSyncResult(
    val pulled: Int,
    val pushed: Int,
    val deleted: Int,
    val skipped: Int,
    val conflicts: Int,
)

data class IntervalsSyncResult(
    val activitiesImported: Int,
    val activitiesIgnored: Int,
    val stubsSkipped: Int,
    val wellnessDaysSaved: Int,
    val plan: IntervalsPlanSyncResult,
    val fitFilesImported: Int = 0,
    val fitFilesMissing: Int = 0,
    val fitProblem: String? = null,
)

/**
 * Pure-Kotlin mappers and deterministic two-way plan sync helpers ported from
 * `src/connectors/intervals.js`.
 */
@OptIn(ExperimentalEncodingApi::class)
object IntervalsMappers {
    const val INTERVALS_BASE_URL: String = "https://intervals.icu"
    const val PLAN_BACK_DAYS: Int = 14
    const val PLAN_AHEAD_DAYS: Int = 90
    const val DAY_MS: Long = 86_400_000L
    private const val SWEET_SPOT_ZONE: Int = 2 // 0-indexed Z3

    private val CYCLING_TYPES: Set<String> = setOf(
        "Ride", "VirtualRide", "GravelRide", "MountainBikeRide",
        "EBikeRide", "EMountainBikeRide", "Handcycle", "Velomobile", "TrackCycling",
    )

    private val SUB_TYPES: Map<String, String> = mapOf(
        "VirtualRide" to "virtual",
        "GravelRide" to "gravel",
        "MountainBikeRide" to "mtb",
        "EBikeRide" to "ebike",
        "EMountainBikeRide" to "ebike",
        "TrackCycling" to "track",
        "TrailRun" to "trail",
        "VirtualRun" to "virtual",
        "TreadmillRun" to "treadmill",
        "TrackRun" to "track",
    )

    private val ISO_DAY_PREFIX = Regex("""^\d{4}-\d{2}-\d{2}""")
    internal val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    internal fun num(el: JsonElement?): Double? {
        val prim = el as? JsonPrimitive ?: return null
        if (prim.isString) {
            val s = prim.content.trim()
            if (s.isEmpty()) return null
            return s.toDoubleOrNull()?.takeIf { it.isFinite() }
        }
        return prim.doubleOrNull?.takeIf { it.isFinite() }
    }

    internal fun firstNum(vararg els: JsonElement?): Double? {
        for (el in els) {
            val n = num(el)
            if (n != null) return n
        }
        return null
    }

    internal fun str(el: JsonElement?): String? =
        (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    internal fun bool(el: JsonElement?): Boolean? =
        (el as? JsonPrimitive)?.contentOrNull?.let {
            when (it.lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
        }

    fun normalizeAthleteId(athleteId: String?): String {
        val trimmed = athleteId?.trim().orEmpty()
        return if (trimmed.isEmpty()) "0" else trimmed
    }

    fun apiRoot(baseUrl: String): String {
        val clean = baseUrl.trimEnd('/')
        return if (clean.endsWith("/api/v1")) clean else "$clean/api/v1"
    }

    fun isoDay(ms: Long): String =
        Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).date.toString()

    fun sportOf(type: String?): String {
        if (type.isNullOrBlank()) return "other"
        if (type in CYCLING_TYPES) return "cycling"
        val k = type.lowercase()
        if (k.endsWith("run")) return "run"
        if (k.endsWith("swim")) return "swim"
        return k
    }

    fun subSportOf(a: JsonObject): String? {
        val type = str(a["type"]).orEmpty()
        SUB_TYPES[type]?.let { return it }
        if (type == "Ride") return if (bool(a["trainer"]) == true) "indoor" else "road"
        if (type == "Run") return if (bool(a["trainer"]) == true) "treadmill" else "road"
        return null
    }

    fun isStub(a: JsonObject): Boolean {
        val startLocal = str(a["start_date_local"]) ?: return true
        if (!ISO_DAY_PREFIX.containsMatchIn(startLocal)) return true
        return num(a["moving_time"]) == null && num(a["elapsed_time"]) == null
    }

    fun bestFromPowerCurve(curve: JsonElement?): Map<Int, Double> {
        val points = ArrayList<Pair<Int, Double>>()
        when (curve) {
            is JsonArray -> for (el in curve) {
                val obj = el as? JsonObject ?: continue
                val secs = num(obj["secs"])?.toInt() ?: continue
                val w = firstNum(obj["watts"], obj["value"]) ?: continue
                points += secs to w
            }
            is JsonObject -> {
                val list = curve["list"] as? JsonArray
                val secsArr = curve["secs"] as? JsonArray
                val wattsArr = (curve["watts"] ?: curve["values"]) as? JsonArray
                if (list != null) {
                    for (el in list) {
                        val obj = el as? JsonObject ?: continue
                        val secs = num(obj["secs"])?.toInt() ?: continue
                        val w = firstNum(obj["watts"], obj["value"]) ?: continue
                        points += secs to w
                    }
                } else if (secsArr != null && wattsArr != null) {
                    val n = minOf(secsArr.size, wattsArr.size)
                    for (i in 0 until n) {
                        val secs = num(secsArr[i])?.toInt() ?: continue
                        val w = num(wattsArr[i]) ?: continue
                        points += secs to w
                    }
                }
            }
            else -> Unit
        }
        val best = LinkedHashMap<Int, Double>()
        for (w in Summary.DURATIONS) {
            val found = points.firstOrNull { it.first == w }?.second ?: continue
            if (found > 0.0) best[w] = jsRoundInt(found).toDouble()
        }
        return best
    }

    fun zonesFromZoneTimes(zoneTimes: JsonElement?): List<Double> {
        val zones = DoubleArray(7)
        val arr = zoneTimes as? JsonArray ?: return zones.toList()
        arr.forEachIndexed { i, el ->
            val asNum = num(el)
            if (asNum != null) {
                if (i < 7) zones[i] += asNum
                return@forEachIndexed
            }
            val obj = el as? JsonObject ?: return@forEachIndexed
            val secs = num(obj["secs"]) ?: return@forEachIndexed
            val id = str(obj["id"]).orEmpty()
            val m = Regex("""^Z(\d)$""", RegexOption.IGNORE_CASE).matchEntire(id)
            if (m != null) {
                val z = m.groupValues[1].toIntOrNull() ?: return@forEachIndexed
                if (z in 1..7) zones[z - 1] += secs
            } else if (id.equals("SS", ignoreCase = true)) {
                zones[SWEET_SPOT_ZONE] += secs
            }
        }
        return zones.toList()
    }

    fun activityToSummary(
        a: JsonObject,
        powerCurve: JsonElement? = null,
        auukiRideId: String? = null,
    ): RideSummary? {
        val rawId = str(a["id"]) ?: return null
        if (isStub(a)) return null
        val startLocalStr = str(a["start_date_local"]) ?: return null
        val day = startLocalStr.substring(0, 10)
        val sport = sportOf(str(a["type"]))
        val cycling = sport == "cycling"
        val startUtc = str(a["start_date"])?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
        val startLocalMs = runCatching {
            val normalized = if (Regex("""[zZ]|[+-]\d\d:?\d\d$""").containsMatchIn(startLocalStr)) startLocalStr else "${startLocalStr}Z"
            Instant.parse(normalized).toEpochMilliseconds()
        }.getOrNull()
        val start = startUtc ?: startLocalMs ?: LocalDate.parse(day).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val duration = jsRoundInt(firstNum(a["moving_time"], a["elapsed_time"]) ?: 0.0).toDouble()
        val np = num(a["icu_weighted_avg_watts"])
        val avgPower = num(a["icu_average_watts"])
        val avgHr = num(a["average_heartrate"])
        val steady = cycling && (np ?: 0.0) > 0.0 && (avgPower ?: 0.0) > 0.0 &&
            ((np ?: 0.0) / (avgPower ?: 1.0)) <= 1.10 && duration >= 45 * 60 && (avgHr ?: 0.0) > 0.0
        val feelRpe = firstNum(a["icu_rpe"], a["rpe"])
        val rpe = feelRpe?.takeIf { it in 1.0..10.0 }?.let { jsRoundInt(it) }
        val intensity = num(a["icu_intensity"])?.let { it / 100.0 }
        val kj = num(a["icu_joules"])?.let { jsRoundInt(it / 1000.0).toDouble() }
        val dec = if (steady) num(a["decoupling"])?.let { jsRoundDecimals(it, 1) } else null

        return RideSummary(
            id = "icu-$rawId",
            day = day,
            start = start,
            name = str(a["name"]) ?: str(a["type"]) ?: "Activity",
            sport = sport,
            subSport = subSportOf(a),
            source = "intervals",
            hasFit = false,
            auukiRideId = auukiRideId,
            version = 1,
            duration = duration,
            distance = num(a["distance"]),
            elevationGain = num(a["total_elevation_gain"]),
            tss = num(a["icu_training_load"]),
            intensity = intensity,
            np = np,
            avgPower = avgPower,
            kj = kj,
            zoneSeconds = if (cycling) zonesFromZoneTimes(a["icu_zone_times"]) else List(7) { 0.0 },
            best = if (cycling) bestFromPowerCurve(powerCurve) else emptyMap(),
            decoupling = dec,
            avgHr = avgHr,
            maxHr = num(a["max_heartrate"]),
            ftp = num(a["icu_ftp"]),
            weight = num(a["icu_weight"]),
            notes = str(a["description"])?.trim(),
            rpe = rpe,
        )
    }

    fun wellnessFrom(payload: JsonElement?, rider: String = "default"): List<WellnessDay> {
        val items = when (payload) {
            is JsonArray -> payload.mapNotNull { it as? JsonObject }
            is JsonObject -> (payload["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            else -> emptyList()
        }
        val out = ArrayList<WellnessDay>()
        for (w in items) {
            val idStr = str(w["id"])
            val dateStr = str(w["date"])
            val day = when {
                idStr != null && ISO_DAY_PREFIX.containsMatchIn(idStr) -> idStr.substring(0, 10)
                dateStr != null && ISO_DAY_PREFIX.containsMatchIn(dateStr) -> dateStr.substring(0, 10)
                else -> null
            } ?: continue
            val hrv = firstNum(w["hrv"], w["rmssd"], w["hrvRMSSD"])?.takeIf { it > 0.0 }
            val rhr = firstNum(w["restingHR"], w["restingHr"])?.takeIf { it > 0.0 }
            val sleepSecs = firstNum(w["sleepSecs"], w["sleepSeconds"])?.takeIf { it > 0.0 }
            val sleepScore = firstNum(w["sleepScore"], w["sleepQuality"])?.takeIf { it > 0.0 }
            val bodyBattery = firstNum(w["bodyBattery"], w["readiness"])?.takeIf { it > 0.0 }
            val stress = num(w["stress"])?.takeIf { it >= 0.0 }
            val spo2 = firstNum(w["spO2"], w["spo2"])?.takeIf { it > 0.0 }
            val weight = num(w["weight"])?.takeIf { it > 0.0 }
            val vo2max = firstNum(w["vo2max"], w["vo2Max"])?.takeIf { it > 0.0 }
            out += WellnessDay(
                rider = rider,
                day = day,
                source = "intervals",
                hrv = hrv,
                rhr = rhr,
                restingHR = rhr,
                sleepSeconds = sleepSecs,
                sleep = sleepSecs,
                sleepScore = sleepScore,
                bodyBattery = bodyBattery,
                stress = stress,
                spo2 = spo2,
                weight = weight,
                vo2max = vo2max,
            )
        }
        return out
    }

    fun localPlanExternalId(entryId: String): String = "daftfit:$entryId"
    fun localPlanUid(entryId: String): String = "daftfit-$entryId"

    fun extractLocalEntryIdFromEvent(ev: JsonObject): String? {
        for (candidate in listOf(str(ev["external_id"]), str(ev["uid"]))) {
            if (candidate == null) continue
            if (candidate.startsWith("daftfit:")) return candidate.removePrefix("daftfit:")
            if (candidate.startsWith("daftfit-")) return candidate.removePrefix("daftfit-")
            if (candidate.startsWith("auuki-")) return candidate.removePrefix("auuki-")
        }
        return null
    }

    fun encodeBase64Utf8(text: String): String = Base64.encode(text.encodeToByteArray())
    fun decodeBase64Utf8(b64: String): String = Base64.decode(b64).decodeToString()

    /** Lightweight ZWO serializer preserving steady/ramp intervals for intervals.icu upload. */
    fun writeZwoLite(workout: SimpleWorkout): String? {
        if (workout.intervals.isEmpty()) return null
        fun esc(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
        val run = ActivityKind.isRunSport(workout.meta.sport)
        val body = buildString {
            for (iv in workout.intervals) {
                val steps = iv.steps.ifEmpty {
                    listOf(
                        SimpleWorkoutStep(
                            duration = iv.duration ?: 0.0,
                            power = iv.power,
                            powerStart = iv.powerStart,
                            powerEnd = iv.powerEnd,
                            cadence = iv.cadence,
                            ramp = iv.ramp,
                        ),
                    )
                }
                for (st in steps) {
                    val dur = jsRoundInt(st.duration).coerceAtLeast(1)
                    val runAttrs = if (run) st.distance?.let { " Distance=\"${jsRoundInt(it)}\"" }.orEmpty() + st.slope?.let { " Slope=\"$it\"" }.orEmpty() else ""
                    val cadAttr = st.cadence?.let { " Cadence=\"${jsRoundInt(it)}\"" }.orEmpty() + runAttrs
                    val p = st.power
                    if (st.powerStart != null && st.powerEnd != null) {
                        append("    <Ramp Duration=\"$dur\" PowerLow=\"${st.powerStart}\" PowerHigh=\"${st.powerEnd}\"$cadAttr/>\n")
                    } else if (p != null && p > 0.0) {
                        append("    <SteadyState Duration=\"$dur\" Power=\"$p\"$cadAttr/>\n")
                    } else {
                        append("    <FreeRide Duration=\"$dur\"$cadAttr/>\n")
                    }
                }
            }
        }
        return buildString {
            append("<workout_file>\n")
            append("  <name>${esc(workout.meta.name)}</name>\n")
            if (workout.meta.description.isNotBlank()) {
                append("  <description>${esc(workout.meta.description)}</description>\n")
            }
            append("  <sportType>${if ((workout.meta.sport ?: "cycling").contains("run", true)) "run" else "bike"}</sportType>\n")
            append("  <workout>\n")
            append(body)
            append("  </workout>\n")
            append("</workout_file>\n")
        }
    }

    private const val RAMP_SLICE_S = 10.0

    /** The middle of the running pace zones, as a share of threshold pace. */
    private val RUN_ZONES = listOf(0.7, 0.82, 0.91, 0.97, 1.03, 1.1, 1.2)

    /** One step of a run as intervals.icu writes it: `- 800mtr 107% Pace`. */
    private fun runLine(seconds: Double, meters: Double?, from: Double?, to: Double?): String {
        fun pct(share: Double) = "${jsRoundInt(share * 100.0)}%"
        val length = if (meters != null) {
            "${jsRoundInt(meters)}mtr"
        } else {
            val s = jsRoundInt(seconds).coerceAtLeast(1)
            listOf(s / 3600 to "h", s % 3600 / 60 to "m", s % 60 to "s").filter { it.first > 0 }.joinToString("") { "${it.first}${it.second}" }
        }
        return when {
            from == null || to == null || !(from > 0.0) || from > 5.0 -> "- $length"
            jsRoundInt(from * 100.0) == jsRoundInt(to * 100.0) -> "- $length ${pct(from)} Pace"
            else -> "- $length ramp ${pct(from)}-${pct(to)} Pace"
        }
    }

    /**
     * A run's steps in the text intervals.icu reads from an event's description. Its .zwo files have no
     * distance and take a run's power for a pace of its own, so a run goes up as text.
     */
    fun runSteps(workout: SimpleWorkout): List<String> = workout.intervals.flatMap { iv ->
        val steps = iv.steps
        val first = steps.firstOrNull() ?: return@flatMap listOf(runLine(iv.duration ?: 0.0, null, iv.powerStart ?: iv.power, iv.powerEnd ?: iv.power))
        fun from(s: SimpleWorkoutStep) = s.powerStart ?: s.power
        fun to(s: SimpleWorkoutStep) = s.powerEnd ?: s.power
        val a = from(first)
        val b = to(steps.last())
        val meters = steps.mapNotNull { it.distance }
        val even = steps.size > 1 && a != null && b != null && (meters.isEmpty() || meters.size == steps.size) &&
            steps.withIndex().all { (i, s) -> abs((s.power ?: return@all false) - (a + (b - a) * i / (steps.size - 1))) <= 0.011 }
        if (steps.size == 1 || even) {
            listOf(runLine(steps.sumOf { it.duration }, meters.sum().takeIf { it > 0.0 }, a, b))
        } else {
            steps.map { runLine(it.duration, it.distance, from(it), to(it)) }
        }
    }

    /** A run planned on intervals.icu, from the steps of its `workout_doc`; null when it has none. */
    fun parseRunDoc(doc: JsonObject?, id: String, name: String): SimpleWorkout? {
        val threshold = num(doc?.get("threshold_pace"))?.takeIf { it > 0.0 }
        fun share(value: Double?, units: String): Double? {
            if (value == null || !(value > 0.0)) return null
            val u = units.lowercase()
            if (u == "%pace") return value / 100.0
            if (u == "pace_zone") return RUN_ZONES.getOrNull(jsRoundInt(value) - 1)
            // An absolute pace, in minutes or seconds per km or mile.
            val meters = if ("km" in u) 1000.0 else if ("mi" in u) 1609.344 else return null
            return threshold?.let { meters / (if (value < 30.0) value * 60.0 else value) / it }
        }
        val out = ArrayList<SimpleWorkoutInterval>()
        fun add(steps: JsonArray?, depth: Int) {
            for (el in steps.orEmpty()) {
                val s = el as? JsonObject ?: continue
                val inner = s["steps"] as? JsonArray
                if (inner != null && depth < 3) {
                    repeat((num(s["reps"])?.toInt() ?: 1).coerceIn(1, 50)) { if (out.size < 1000) add(inner, depth + 1) }
                    continue
                }
                val pace = s["pace"] as? JsonObject
                val units = str(pace?.get("units")).orEmpty()
                val low = share(num(pace?.get("start")), units)
                val high = share(num(pace?.get("end")), units)
                val ramp = bool(s["ramp"]) == true && low != null && high != null
                val steady = share(num(pace?.get("value")), units) ?: if (low != null && high != null) (low + high) / 2.0 else low ?: high
                val meters = num(s["distance"])?.takeIf { it > 0.0 }
                val mid = if (ramp) (low!! + high!!) / 2.0 else steady
                val seconds = num(s["duration"])?.takeIf { it > 0.0 } ?: secondsForDistance(meters ?: continue, mid, threshold?.let { 1000.0 / it })
                val n = if (ramp) (seconds / RAMP_SLICE_S).toInt().coerceAtLeast(2) else 1
                out += SimpleWorkoutInterval(
                    duration = seconds,
                    ramp = ramp,
                    steps = List(n) { i ->
                        SimpleWorkoutStep(
                            duration = seconds / n,
                            power = if (ramp) jsRoundDecimals(low!! + (high!! - low) * i / (n - 1), 3) else steady ?: 0.0,
                            distance = meters?.div(n),
                            ramp = ramp,
                            messages = str(s["text"])?.takeIf { i == 0 && it.isNotBlank() }?.let { listOf(TextCue(0.0, it)) }.orEmpty(),
                        )
                    },
                )
            }
        }
        add(doc?.get("steps") as? JsonArray, 0)
        if (out.isEmpty()) return null
        return SimpleWorkout(id = id, meta = SimpleWorkoutMeta(name = name, description = str(doc?.get("description")).orEmpty(), sport = "run"), intervals = out)
    }

    /** Lightweight ZWO parser for intervals.icu `file_contents` / `workout_file_base64`. */
    fun parseZwoLite(xml: String, id: String, fallbackName: String = "Workout"): SimpleWorkout? {
        val nameMatch = Regex("""<name>([^<]*)</name>""", RegexOption.IGNORE_CASE).find(xml)
        val descMatch = Regex("""<description>([^<]*)</description>""", RegexOption.IGNORE_CASE).find(xml)
        val name = nameMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName
        val desc = descMatch?.groupValues?.get(1)?.trim().orEmpty()
        val tagRe = Regex("""<(SteadyState|Warmup|Cooldown|Ramp|FreeRide)\b([^>]*)/?>""", RegexOption.IGNORE_CASE)
        val attrRe = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*=\s*"([^"]*)"""")
        val run = ActivityKind.isRunSport(Regex("""<sportType>([^<]*)</sportType>""", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1))
        val intervals = ArrayList<SimpleWorkoutInterval>()
        for (m in tagRe.findAll(xml)) {
            val tag = m.groupValues[1].lowercase()
            val attrs = attrRe.findAll(m.groupValues[2]).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
            val dur = attrs["duration"]?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: continue
            val cad = attrs["cadence"]?.toDoubleOrNull()
            val meters = if (run) attrs["distance"]?.toDoubleOrNull()?.takeIf { it > 0.0 } else null
            val slope = if (run) attrs["slope"]?.toDoubleOrNull() else null
            when (tag) {
                "warmup", "cooldown", "ramp" -> {
                    val low = attrs["powerlow"]?.toDoubleOrNull() ?: 0.5
                    val high = attrs["powerhigh"]?.toDoubleOrNull() ?: low
                    intervals += SimpleWorkoutInterval(
                        duration = dur,
                        steps = listOf(SimpleWorkoutStep(duration = dur, powerStart = low, powerEnd = high, cadence = cad, ramp = true)),
                        powerStart = low,
                        powerEnd = high,
                        cadence = cad,
                        ramp = true,
                    )
                }
                "steadystate" -> {
                    val p = attrs["power"]?.toDoubleOrNull() ?: 0.65
                    intervals += SimpleWorkoutInterval(
                        duration = dur,
                        steps = listOf(SimpleWorkoutStep(duration = dur, power = p, cadence = cad, slope = slope, distance = meters)),
                        power = p,
                        cadence = cad,
                    )
                }
                "freeride" -> {
                    intervals += SimpleWorkoutInterval(
                        duration = dur,
                        steps = listOf(SimpleWorkoutStep(duration = dur, power = 0.0, cadence = cad, slope = slope, distance = meters)),
                        power = 0.0,
                        cadence = cad,
                    )
                }
            }
        }
        if (intervals.isEmpty()) return null
        return SimpleWorkout(
            id = id,
            meta = SimpleWorkoutMeta(name = name, description = desc, sport = if (run) "run" else null),
            intervals = intervals,
        )
    }

    fun buildEventBody(
        entryId: String,
        day: String,
        workout: SimpleWorkout?,
        name: String,
        externalId: String?,
        zwo: String?,
        pairedActivityId: String? = null,
    ): JsonObject {
        val safeFile = name.replace(Regex("""[^A-Za-z0-9 _-]"""), "").trim().take(60).ifEmpty { "workout" }
        val sport = workout?.meta?.sport?.lowercase().orEmpty()
        val type = if (sport.contains("run")) "Run" else "Ride"
        val extId = if (externalId != null && externalId.startsWith("daftfit:")) externalId else localPlanExternalId(entryId)
        return buildJsonObject {
            put("uid", localPlanUid(entryId))
            put("external_id", extId)
            put("category", "WORKOUT")
            put("type", type)
            put("name", name)
            put("start_date_local", "${day}T00:00:00")
            val desc = workout?.meta?.description
            if (type == "Run" && workout != null) {
                // A line of the description that looks like a step would be read as one.
                val about = desc.orEmpty().lines().joinToString(" ") { it.trim().trimStart('-', ' ') }.trim()
                put("description", listOf(about, runSteps(workout).joinToString("\n")).filter { it.isNotEmpty() }.joinToString("\n\n"))
                if (pairedActivityId != null) put("paired_activity_id", pairedActivityId)
                return@buildJsonObject
            }
            put("filename", "$safeFile.zwo")
            if (zwo != null) put("file_contents", zwo)
            if (!desc.isNullOrBlank()) put("description", desc)
            if (pairedActivityId != null) put("paired_activity_id", pairedActivityId)
        }
    }

    fun computeStatus(meta: JsonObject?, nowMs: Long): IntervalsStatus {
        val hasSecret = (meta?.get("hasSecret") as? JsonPrimitive)?.contentOrNull == "true"
        val revoked = (meta?.get("revoked") as? JsonPrimitive)?.contentOrNull == "true"
        val rateLimitedUntil = num(meta?.get("rateLimitedUntil"))?.toLong()?.takeIf { it > nowMs }
        val athleteId = normalizeAthleteId(str(meta?.get("athleteId")))
        val lastSyncAt = num(meta?.get("lastSyncAt"))?.toLong()
        val lastError = str(meta?.get("lastError"))
        return when {
            revoked -> IntervalsStatus("revoked", false, athleteId, null, lastSyncAt, lastError ?: "intervals.icu rejected the API key.")
            !hasSecret -> IntervalsStatus("disconnected", false, athleteId, null, lastSyncAt, lastError)
            rateLimitedUntil != null -> IntervalsStatus("rate-limited", true, athleteId, rateLimitedUntil, lastSyncAt, lastError)
            else -> IntervalsStatus("active", true, athleteId, null, lastSyncAt, lastError)
        }
    }
}

/**
 * intervals.icu client backed strictly by [ConnectorVault], [DaftStore], and [WellnessStore].
 * Implements activity pull, wellness pull, and deterministic two-way workout/plan sync
 * preserving external IDs and protecting ridden days & conflicting local entries.
 */
@OptIn(ExperimentalEncodingApi::class)
class IntervalsConnector(
    private val httpClient: HttpClient,
    private val vault: ConnectorVault,
    private val store: DaftStore,
    private val wellnessStore: WellnessStore,
    private val baseUrl: String = IntervalsMappers.INTERVALS_BASE_URL,
    private val retryPolicy: RetryAfterBackoff.RetryPolicy = RetryAfterBackoff.RetryPolicy(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val sleep: (suspend (Long) -> Unit)? = null,
    private val json: Json = IntervalsMappers.json,
) {
    private val apiRoot = IntervalsMappers.apiRoot(baseUrl)
    private val files = ActivityFiles(store)
    /** The rider's FTP and weight on a day, which files are read with; the `ftp` and `weight` passed in without it. */
    var profileOn: ((String) -> FileSummary.Profile)? = null

    suspend fun connect(apiKey: String, athleteId: String = "0"): IntervalsStatus {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IntervalsConnectorError("Enter a valid intervals.icu API key.", code = "invalid-key", status = 400)
        }
        val aid = IntervalsMappers.normalizeAthleteId(athleteId)
        val secrets = buildJsonObject { put("apiKey", cleanKey) }
        val meta = buildJsonObject {
            put("athleteId", aid)
            put("revoked", false)
            put("lastError", JsonNull)
            put("rateLimitedUntil", JsonNull)
        }
        vault.saveCredentials(SERVICE, secrets, meta)
        return status()
    }

    fun disconnect(): IntervalsStatus {
        vault.wipeCredentials(SERVICE)
        return status()
    }

    fun status(): IntervalsStatus = IntervalsMappers.computeStatus(vault.getMeta(SERVICE), now())

    private suspend fun authContext(): Pair<String, String> {
        val creds = vault.openCredentials(SERVICE)
            ?: throw IntervalsConnectorError("intervals.icu is not connected.", code = "not-connected")
        val apiKey = IntervalsMappers.str(creds["apiKey"])?.trim()
            ?: throw IntervalsConnectorError("intervals.icu credentials are incomplete.", code = "not-connected")
        val athleteId = IntervalsMappers.normalizeAthleteId(IntervalsMappers.str(vault.getMeta(SERVICE)?.get("athleteId")))
        val auth = "Basic ${IntervalsMappers.encodeBase64Utf8("API_KEY:$apiKey")}"
        return auth to "/athlete/$athleteId"
    }

    suspend fun requestJson(
        method: String,
        path: String,
        body: JsonObject? = null,
        optional: Boolean = false,
        missingOk: Boolean = false,
    ): JsonElement? {
        val (auth, _) = authContext()
        val rel = when {
            path.startsWith("/api/v1/") -> path.removePrefix("/api/v1")
            path.startsWith("/") -> path
            else -> "/$path"
        }
        val response = executeRequest(method, "$apiRoot$rel", auth, body, raw = false)
        val code = response.status.value
        if (code == 403 && optional) return null
        if (missingOk && code in setOf(403, 404, 410, 422)) return null
        if (code == 401 || code == 403) {
            throw IntervalsConnectorError(
                "intervals.icu rejected the API key. Check your key and Athlete ID.",
                code = "revoked",
                status = code,
                revoked = true,
            )
        }
        if (code !in 200..299) {
            if (optional) return null
            throw IntervalsConnectorError("intervals.icu answered $code.", status = code)
        }
        if (code == 204) return null
        val text = response.bodyAsText()
        return if (text.isBlank()) null else json.parseToJsonElement(text)
    }

    suspend fun requestBytes(path: String, optional: Boolean = false): ByteArray? {
        val (auth, _) = authContext()
        val rel = if (path.startsWith("/")) path else "/$path"
        val response = executeRequest("GET", "$apiRoot$rel", auth, body = null, raw = true)
        val code = response.status.value
        if (code == 401 || code == 403) {
            if (optional) return null
            throw IntervalsConnectorError("intervals.icu rejected the API key.", code = "revoked", status = code, revoked = true)
        }
        if (code !in 200..299) {
            if (optional) return null
            throw IntervalsConnectorError("intervals.icu answered $code.", status = code)
        }
        return response.bodyAsBytes()
    }

    private suspend fun executeRequest(
        method: String,
        url: String,
        auth: String,
        body: JsonObject?,
        raw: Boolean,
    ): HttpResponse = RetryAfterBackoff.executeWithRetry(
        policy = retryPolicy,
        now = now,
        sleep = sleep,
        onExhausted = { status, retryAfterMs ->
            throw IntervalsConnectorError(
                "intervals.icu rate limit reached.",
                code = "rate-limited",
                status = status,
                rateLimited = true,
                retryAfterMs = retryAfterMs,
            )
        },
    ) {
        val accept = if (raw) "application/octet-stream" else "application/json"
        when (method.uppercase()) {
            "GET" -> httpClient.get(url) {
                header(HttpHeaders.Authorization, auth)
                header(HttpHeaders.Accept, accept)
            }
            "POST" -> httpClient.post(url) {
                header(HttpHeaders.Authorization, auth)
                header(HttpHeaders.Accept, accept)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(JsonObject.serializer(), body))
                }
            }
            "PUT" -> httpClient.put(url) {
                header(HttpHeaders.Authorization, auth)
                header(HttpHeaders.Accept, accept)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(JsonObject.serializer(), body))
                }
            }
            "DELETE" -> httpClient.delete(url) {
                header(HttpHeaders.Authorization, auth)
                header(HttpHeaders.Accept, accept)
            }
            else -> throw IntervalsConnectorError("Unsupported HTTP method: $method")
        }
    }

    /**
     * Two-way workout/plan sync preserving `externalId`/`intervalsEventId`, keeping
     * season goal events local, protecting ridden days and conflicting local edits
     * from silent overwrite, and propagating tombstones cleanly.
     */
    suspend fun syncPlanTwoWay(
        fromDay: String = IntervalsMappers.isoDay(now() - IntervalsMappers.PLAN_BACK_DAYS * IntervalsMappers.DAY_MS),
        toDay: String = IntervalsMappers.isoDay(now() + IntervalsMappers.PLAN_AHEAD_DAYS * IntervalsMappers.DAY_MS),
    ): IntervalsPlanSyncResult {
        val (_, athletePath) = authContext()
        val remoteRaw = requestJson(
            "GET",
            "$athletePath/events?oldest=$fromDay&newest=$toDay&category=WORKOUT&ext=zwo",
        )
        val remoteEvents = (remoteRaw as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

        val rawLocalRows = store.read(DaftStore.STORE_PLAN)
        val byId = LinkedHashMap<String, JsonObject>()
        val byEventId = HashMap<String, String>()
        val byExternalId = HashMap<String, String>()
        for (row in rawLocalRows) {
            val id = IntervalsMappers.str(row["id"]) ?: continue
            byId[id] = row
            IntervalsMappers.str(row["intervalsEventId"])?.let { byEventId[it] = id }
            IntervalsMappers.str(row["externalId"])?.let { byExternalId[it] = id }
        }

        val seenRemoteIds = HashSet<String>()
        var pulled = 0
        var pushed = 0
        var deleted = 0
        var skipped = 0
        var conflicts = 0

        fun inWindow(day: String?): Boolean = day != null && day >= fromDay && day <= toDay

        for (ev in remoteEvents) {
            val evId = IntervalsMappers.str(ev["id"]) ?: continue
            val startLocal = IntervalsMappers.str(ev["start_date_local"]) ?: continue
            val evDay = startLocal.take(10)
            seenRemoteIds += evId

            var localId = byEventId[evId]
            if (localId == null) {
                IntervalsMappers.str(ev["external_id"])?.let { localId = byExternalId[it] }
            }
            if (localId == null) {
                val matched = IntervalsMappers.extractLocalEntryIdFromEvent(ev)
                if (matched != null && matched in byId) localId = matched
            }
            if (localId == null && "icu-ev-$evId" in byId) {
                localId = "icu-ev-$evId"
            }

            if (localId == null) {
                val created = buildPlanJsonFromEvent(ev, existing = null, evId = evId, evDay = evDay)
                store.put(DaftStore.STORE_PLAN, created)
                val cid = IntervalsMappers.str(created["id"])!!
                byId[cid] = created
                byEventId[evId] = cid
                pulled += 1
                continue
            }

            val local = byId[localId]!!
            val localDeleted = IntervalsMappers.bool(local["deleted"]) == true
            val localEventId = IntervalsMappers.str(local["intervalsEventId"])
            val localRideId = IntervalsMappers.str(local["rideId"])
            val localUpdatedAt = IntervalsMappers.num(local["updatedAt"])?.toLong() ?: 0L
            val localSyncedAt = IntervalsMappers.num(local["intervalsSyncedAt"])?.toLong() ?: 0L
            val localDirty = IntervalsMappers.bool(local["dirty"]) == true
            val localChanged = localUpdatedAt > localSyncedAt || localDirty

            // Link previously unlinked local entry that matched via deterministic external_id / uid
            if (localEventId == null && !localDeleted) {
                val linked = mergeJson(
                    local,
                    buildJsonObject {
                        put("externalId", IntervalsMappers.str(local["externalId"]) ?: IntervalsMappers.localPlanExternalId(localId))
                        put("intervalsEventId", evId)
                        IntervalsMappers.str(ev["updated"])?.let { put("intervalsUpdated", it) }
                        put("intervalsSyncedAt", now())
                        if (localRideId == null) {
                            IntervalsMappers.str(ev["paired_activity_id"])?.let { put("rideId", "icu-$it") }
                        }
                        put("dirty", false)
                    },
                )
                store.put(DaftStore.STORE_PLAN, linked)
                byId[localId] = linked
                byEventId[evId] = localId
                continue
            }

            val remoteUpdated = IntervalsMappers.str(ev["updated"])
            val remoteUpdatedMs = remoteUpdated?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() } ?: 0L
            val remoteChanged = remoteUpdated != IntervalsMappers.str(local["intervalsUpdated"]) ||
                (IntervalsMappers.str(ev["paired_activity_id"]) != null && localRideId == null)
            val remoteNewer = remoteUpdatedMs > localUpdatedAt

            if (localDeleted) {
                if (remoteChanged && remoteNewer) {
                    val revived = buildPlanJsonFromEvent(ev, existing = local, evId = evId, evDay = evDay)
                    store.put(DaftStore.STORE_PLAN, revived)
                    byId[localId] = revived
                    pulled += 1
                } else {
                    requestJson("DELETE", "$athletePath/events/$evId", missingOk = true)
                    val cleaned = mergeJson(
                        local,
                        buildJsonObject {
                            put("intervalsEventId", JsonNull)
                            put("intervalsSyncedAt", now())
                            put("dirty", false)
                        },
                    )
                    store.put(DaftStore.STORE_PLAN, cleaned)
                    byId[localId] = cleaned
                    deleted += 1
                }
                continue
            }

            // Never overwrite ridden days or conflicting local edits silently
            if (remoteChanged && localRideId != null) {
                if (IntervalsMappers.str(ev["paired_activity_id"]) != null) {
                    // Already paired; keep local ride intact, only advance sync metadata
                    val metaOnly = mergeJson(
                        local,
                        buildJsonObject {
                            if (remoteUpdated != null) put("intervalsUpdated", remoteUpdated)
                            put("intervalsSyncedAt", now())
                        },
                    )
                    store.put(DaftStore.STORE_PLAN, metaOnly)
                    byId[localId] = metaOnly
                } else {
                    skipped += 1
                    conflicts += 1
                }
                continue
            }

            if (remoteChanged && localChanged && !remoteNewer) {
                // Conflicting local change newer than remote — do not overwrite local silently
                conflicts += 1
                val zwoText = ensureZwo(local)
                if (zwoText == null) {
                    skipped += 1
                    continue
                }
                val workout = decodeWorkout(local)
                val name = workout?.meta?.name ?: IntervalsMappers.str(local["name"]) ?: "Workout"
                val day = IntervalsMappers.str(local["day"]) ?: evDay
                val body = IntervalsMappers.buildEventBody(
                    entryId = localId,
                    day = day,
                    workout = workout,
                    name = name,
                    externalId = IntervalsMappers.str(local["externalId"]),
                    zwo = zwoText,
                    pairedActivityId = localRideId?.removePrefix("icu-")?.takeIf { localRideId.startsWith("icu-") },
                )
                val out = requestJson("PUT", "$athletePath/events/$evId", body = body) as? JsonObject
                val syncedAt = now()
                val saved = mergeJson(
                    local,
                    buildJsonObject {
                        put("zwo", zwoText)
                        put("externalId", IntervalsMappers.str(out?.get("external_id")) ?: IntervalsMappers.str(local["externalId"]) ?: IntervalsMappers.localPlanExternalId(localId))
                        put("intervalsEventId", IntervalsMappers.str(out?.get("id")) ?: evId)
                        IntervalsMappers.str(out?.get("updated"))?.let { put("intervalsUpdated", it) }
                        put("intervalsSyncedAt", syncedAt)
                        put("dirty", false)
                        put("updatedAt", syncedAt)
                    },
                )
                store.put(DaftStore.STORE_PLAN, saved)
                byId[localId] = saved
                pushed += 1
                continue
            }

            if (remoteChanged && (!localChanged || remoteNewer)) {
                val updated = buildPlanJsonFromEvent(ev, existing = local, evId = evId, evDay = evDay)
                store.put(DaftStore.STORE_PLAN, updated)
                byId[localId] = updated
                pulled += 1
            } else if (localChanged) {
                val zwoText = ensureZwo(local)
                if (zwoText == null) {
                    skipped += 1
                    continue
                }
                val workout = decodeWorkout(local)
                val name = workout?.meta?.name ?: IntervalsMappers.str(local["name"]) ?: "Workout"
                val day = IntervalsMappers.str(local["day"]) ?: evDay
                val body = IntervalsMappers.buildEventBody(
                    entryId = localId,
                    day = day,
                    workout = workout,
                    name = name,
                    externalId = IntervalsMappers.str(local["externalId"]),
                    zwo = zwoText,
                    pairedActivityId = localRideId?.removePrefix("icu-")?.takeIf { localRideId.startsWith("icu-") },
                )
                val out = requestJson("PUT", "$athletePath/events/$evId", body = body) as? JsonObject
                val syncedAt = now()
                val saved = mergeJson(
                    local,
                    buildJsonObject {
                        put("zwo", zwoText)
                        put("externalId", IntervalsMappers.str(out?.get("external_id")) ?: IntervalsMappers.str(local["externalId"]) ?: IntervalsMappers.localPlanExternalId(localId))
                        put("intervalsEventId", IntervalsMappers.str(out?.get("id")) ?: evId)
                        IntervalsMappers.str(out?.get("updated"))?.let { put("intervalsUpdated", it) }
                        put("intervalsSyncedAt", syncedAt)
                        put("dirty", false)
                        put("updatedAt", syncedAt)
                    },
                )
                store.put(DaftStore.STORE_PLAN, saved)
                byId[localId] = saved
                pushed += 1
            }
        }

        // Local entries absent from the remote window
        for ((localId, local) in byId.toList()) {
            val isGoal = IntervalsMappers.str(local["kind"]) == "event" || local["event"] is JsonObject
            if (isGoal) continue
            val day = IntervalsMappers.str(local["day"])
            val evId = IntervalsMappers.str(local["intervalsEventId"])
            val localDeleted = IntervalsMappers.bool(local["deleted"]) == true
            val localRideId = IntervalsMappers.str(local["rideId"])
            val origin = IntervalsMappers.str(local["origin"])

            if (evId != null) {
                if (evId in seenRemoteIds || !inWindow(day)) continue
                if (!localDeleted) {
                    if (localRideId != null) {
                        // Never delete a ridden day just because intervals dropped the event
                        skipped += 1
                        continue
                    }
                    val t = now()
                    val tombstoned = mergeJson(
                        local,
                        buildJsonObject {
                            put("deleted", true)
                            put("intervalsEventId", JsonNull)
                            put("intervalsSyncedAt", t)
                            put("dirty", false)
                            put("updatedAt", t)
                        },
                    )
                    store.put(DaftStore.STORE_PLAN, tombstoned)
                    deleted += 1
                }
                continue
            }

            if (localDeleted || origin == "intervals" || !inWindow(day)) continue
            val zwoText = ensureZwo(local)
            if (zwoText == null) {
                skipped += 1
                continue
            }
            val workout = decodeWorkout(local)
            val name = workout?.meta?.name ?: IntervalsMappers.str(local["name"]) ?: "Workout"
            val extId = IntervalsMappers.str(local["externalId"]) ?: IntervalsMappers.localPlanExternalId(localId)
            val body = IntervalsMappers.buildEventBody(
                entryId = localId,
                day = day!!,
                workout = workout,
                name = name,
                externalId = extId,
                zwo = zwoText,
                pairedActivityId = localRideId?.removePrefix("icu-")?.takeIf { localRideId.startsWith("icu-") },
            )
            val out = requestJson("POST", "$athletePath/events?upsertOnUid=true", body = body) as? JsonObject
            val newEvId = IntervalsMappers.str(out?.get("id"))
                ?: throw IntervalsConnectorError("intervals.icu did not return an event ID for the created workout.")
            val syncedAt = now()
            val saved = mergeJson(
                local,
                buildJsonObject {
                    put("origin", origin ?: "daftfit")
                    put("zwo", zwoText)
                    put("externalId", IntervalsMappers.str(out?.get("external_id")) ?: extId)
                    put("intervalsEventId", newEvId)
                    IntervalsMappers.str(out?.get("updated"))?.let { put("intervalsUpdated", it) }
                    put("intervalsSyncedAt", syncedAt)
                    put("dirty", false)
                    put("updatedAt", syncedAt)
                },
            )
            store.put(DaftStore.STORE_PLAN, saved)
            pushed += 1
        }

        return IntervalsPlanSyncResult(pulled, pushed, deleted, skipped, conflicts)
    }

    /**
     * Downloads one activity's file: the original upload when it is a .fit (gzipped or not), else the
     * .fit intervals.icu makes of it (Capacitor: downloadIntervalsFile).
     */
    private suspend fun downloadFit(rideId: String): ActivityFiles.Download {
        val rawId = rideId.removePrefix("icu-")
        var failed: String? = null
        for (path in listOf("/activity/$rawId/file", "/activity/$rawId/fit-file")) {
            val payload = try {
                requestBytes(path)
            } catch (e: IntervalsConnectorError) {
                if (e.rateLimited) {
                    if (e.retryAfterMs > 0L) vault.updateMeta(SERVICE, buildJsonObject { put("rateLimitedUntil", now() + e.retryAfterMs) })
                    return ActivityFiles.Download(null, "intervals.icu asks to wait a while (rate limit)", stop = true)
                }
                // no such file there (404, 422), against a request that went wrong
                if (e.status !in NO_FILE_STATUSES) failed = failed ?: e.message
                null
            } ?: continue
            val unpacked = runCatching { ZipExtractor.extractFitPayload(ZipExtractor.gunzipIfNeeded(payload)) }.getOrNull() ?: continue
            if (FitCrc.checkIntegrity(unpacked)) return ActivityFiles.Download(unpacked)
        }
        return ActivityFiles.Download(null, failed ?: "intervals.icu has no .fit for this activity", none = failed == null)
    }

    private fun profile(ftp: Double, weight: Double): (String) -> FileSummary.Profile =
        profileOn ?: { FileSummary.Profile(ftp, weight) }

    /**
     * The file of one intervals.icu activity the rider opened, when it was imported without it
     * (Capacitor: ensureIntervalsFile). First: stored or not; second: why not.
     */
    suspend fun fetchActivityFile(rideId: String, ftp: Double = 200.0, weight: Double = 75.0): Pair<Boolean, String?> {
        if (!rideId.startsWith("icu-")) return false to null
        if (!status().connected) return false to "intervals.icu is not connected"
        val existing = files.row(rideId) ?: return false to null
        val got = downloadFit(rideId)
        val problem = if (got.bytes == null) got.problem else files.keep(existing, got.bytes, profile(ftp, weight))
        return (got.bytes != null && problem == null) to problem
    }

    /** The files still missing, also of activities imported earlier. */
    suspend fun downloadMissingFiles(
        max: Int = Int.MAX_VALUE,
        ftp: Double = 200.0,
        weight: Double = 75.0,
        onBatch: suspend () -> Unit = {},
    ): FilesResult = files.downloadMissing(SERVICE, max, profile(ftp, weight), sleep ?: { delay(it) }, onBatch) { downloadFit(it.id) }

    /** The first time a year of activities and 90 days of health, then from the newest ones here with a small overlap. */
    suspend fun syncFrom(today: String): SyncFrom {
        val m = vault.getMeta(SERVICE)
        val backfilled = (m?.get("activitiesBackfilled") as? JsonPrimitive)?.contentOrNull == "true"
        return syncFrom(store, SERVICE, today, backfilled)
    }

    /** Records that the first year is here, so the next sync asks only for what is new. */
    fun noteBackfilled() {
        vault.updateMeta(SERVICE, buildJsonObject { put("activitiesBackfilled", true) })
    }

    suspend fun sync(
        rider: String = "default",
        oldestDay: String,
        newestDay: String,
        syncPlan: Boolean = true,
        ftp: Double = 200.0,
        weight: Double = 75.0,
        maxFitFiles: Int = Int.MAX_VALUE,
        fetchFitFiles: Boolean = true,
        wellnessOldestDay: String = oldestDay,
    ): IntervalsSyncResult {
        val (_, athletePath) = authContext()
        val ignored = files.ignoredIds()

        var activitiesImported = 0
        var activitiesIgnored = 0
        var stubsSkipped = 0
        var wellnessSaved = 0

        try {
            // 1. Activities
            val rawActs = requestJson("GET", "$athletePath/activities?oldest=$oldestDay&newest=$newestDay")
            for (el in (rawActs as? JsonArray).orEmpty()) {
                val raw = el as? JsonObject ?: continue
                val rawId = IntervalsMappers.str(raw["id"]) ?: continue
                if (IntervalsMappers.isStub(raw)) {
                    stubsSkipped += 1
                    continue
                }
                val candidateId = "icu-$rawId"
                val extId = IntervalsMappers.str(raw["external_id"])
                if (candidateId in ignored || (extId != null && extId in ignored)) {
                    activitiesIgnored += 1
                    continue
                }
                val hasPower = (IntervalsMappers.num(raw["icu_weighted_avg_watts"]) ?: 0.0) > 0.0 ||
                    (IntervalsMappers.num(raw["icu_average_watts"]) ?: 0.0) > 0.0 ||
                    IntervalsMappers.bool(raw["device_watts"]) == true
                val existing = files.row(candidateId)
                var powerCurve: JsonElement? = null
                if (hasPower && IntervalsMappers.str(raw["type"])?.lowercase()?.contains("ride") == true &&
                    existing?.hasFit != true && existing?.best?.containsKey(300) != true
                ) {
                    powerCurve = requestJson("GET", "/activity/$rawId/power-curve", optional = true)
                }
                val summary = IntervalsMappers.activityToSummary(raw, powerCurve = powerCurve) ?: continue
                // intervals.icu gives no file for activities it got from Strava
                val fromStrava = IntervalsMappers.str(raw["source"])?.uppercase() == "STRAVA"
                files.save(
                    if (existing?.hasFit == true) {
                        existing.copy(name = summary.name, notes = existing.notes ?: summary.notes)
                    } else {
                        summary.copy(
                            best = if (powerCurve != null) summary.best else (existing?.best ?: summary.best),
                            notes = existing?.notes ?: summary.notes,
                            workoutId = existing?.workoutId ?: summary.workoutId,
                            fitStatus = if (fromStrava) "none" else existing?.fitStatus,
                        )
                    },
                )
                activitiesImported += 1
            }

            // 2. Wellness (precedence: manual > garmin > intervals)
            val rawWellness = requestJson("GET", "$athletePath/wellness?oldest=$wellnessOldestDay&newest=$newestDay", optional = true)
            val wellnessRows = IntervalsMappers.wellnessFrom(rawWellness, rider = rider)
            wellnessSaved = wellnessStore.upsertBatch(
                rider = rider,
                source = "intervals",
                days = wellnessRows,
                now = now(),
            ).size

            // 3. Two-way plan sync
            val planResult = if (syncPlan) syncPlanTwoWay() else IntervalsPlanSyncResult(0, 0, 0, 0, 0)

            vault.updateMeta(
                SERVICE,
                buildJsonObject {
                    put("lastSyncAt", now())
                    put("lastError", JsonNull)
                    put("rateLimitedUntil", JsonNull)
                    put("revoked", false)
                },
            )
            // 4. The files still missing, also of activities imported earlier
            val got = if (fetchFitFiles) downloadMissingFiles(maxFitFiles, ftp, weight) else FilesResult()
            return IntervalsSyncResult(activitiesImported, activitiesIgnored, stubsSkipped, wellnessSaved, planResult, got.stored, got.missing, got.problem)
        } catch (e: IntervalsConnectorError) {
            vault.updateMeta(
                SERVICE,
                buildJsonObject {
                    put("lastError", e.message ?: "intervals.icu sync failed.")
                    if (e.revoked) put("revoked", true)
                    if (e.rateLimited && e.retryAfterMs > 0L) put("rateLimitedUntil", now() + e.retryAfterMs)
                },
            )
            throw e
        }
    }

    private fun decodeWorkout(local: JsonObject): SimpleWorkout? {
        val el = local["workout"] as? JsonObject ?: return null
        return runCatching { json.decodeFromJsonElement(SimpleWorkout.serializer(), el) }.getOrNull()
    }

    private fun ensureZwo(local: JsonObject): String? {
        IntervalsMappers.str(local["zwo"])?.let { return it }
        val w = decodeWorkout(local) ?: return null
        return IntervalsMappers.writeZwoLite(w)
    }

    private fun buildPlanJsonFromEvent(
        ev: JsonObject,
        existing: JsonObject?,
        evId: String,
        evDay: String,
    ): JsonObject {
        val zwoText = IntervalsMappers.str(ev["workout_file_base64"])?.let {
            runCatching { IntervalsMappers.decodeBase64Utf8(it) }.getOrNull()
        } ?: IntervalsMappers.str(ev["file_contents"]) ?: IntervalsMappers.str(existing?.get("zwo"))
        val existingWorkout = existing?.let { decodeWorkout(it) }
        val name = IntervalsMappers.str(ev["name"]) ?: existingWorkout?.meta?.name ?: IntervalsMappers.str(existing?.get("name")) ?: "Workout"
        val workoutId = existingWorkout?.id ?: "icu-ev-$evId"
        val isRun = IntervalsMappers.str(ev["type"])?.contains("run", ignoreCase = true) == true
        val runDoc = if (isRun) IntervalsMappers.parseRunDoc(ev["workout_doc"] as? JsonObject, id = workoutId, name = name) else null
        // The same steps come back without inclines and cues: then the workout here is the better one.
        val unchanged = runDoc != null && existingWorkout != null && IntervalsMappers.runSteps(runDoc) == IntervalsMappers.runSteps(existingWorkout)
        val workout = ((if (unchanged) existingWorkout else runDoc) ?: zwoText?.let { IntervalsMappers.parseZwoLite(it, id = workoutId, fallbackName = name) } ?: existingWorkout ?: SimpleWorkout(
            id = workoutId,
            meta = SimpleWorkoutMeta(name = name),
        )).let { w -> w.copy(id = workoutId, meta = w.meta.copy(name = name, sport = if (isRun) "run" else w.meta.sport)) }
        val remoteMs = IntervalsMappers.str(ev["updated"])?.let {
            runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull()
        } ?: now()
        val syncedAt = maxOf(now(), remoteMs)
        val rideId = IntervalsMappers.str(ev["paired_activity_id"])?.let { "icu-$it" }
            ?: IntervalsMappers.str(existing?.get("rideId"))
        val entry = PlanEntry(
            id = IntervalsMappers.str(existing?.get("id")) ?: "icu-ev-$evId",
            day = evDay,
            origin = IntervalsMappers.str(existing?.get("origin")) ?: "intervals",
            workout = workout,
            rideId = rideId,
            updatedAt = syncedAt,
            deleted = false,
            dirty = false,
        )
        val base = json.encodeToJsonElement(PlanEntry.serializer(), entry).jsonObject
        val extras = buildJsonObject {
            put("name", name)
            // For a run the file is made from the workout again: theirs has no distances.
            val file = if (isRun) IntervalsMappers.writeZwoLite(workout) ?: zwoText else zwoText
            if (file != null) put("zwo", file)
            put("externalId", IntervalsMappers.str(ev["external_id"]) ?: IntervalsMappers.str(existing?.get("externalId")) ?: IntervalsMappers.localPlanExternalId(entry.id))
            put("intervalsEventId", evId)
            IntervalsMappers.str(ev["updated"])?.let { put("intervalsUpdated", it) }
            put("intervalsSyncedAt", syncedAt)
        }
        return mergeJson(existing ?: base, mergeJson(base, extras))
    }

    private fun mergeJson(a: JsonObject, b: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in a) put(k, v)
        for ((k, v) in b) put(k, v)
    }

    companion object {
        const val SERVICE: String = "intervals"
        private val NO_FILE_STATUSES = setOf(404, 410, 422)
    }
}
