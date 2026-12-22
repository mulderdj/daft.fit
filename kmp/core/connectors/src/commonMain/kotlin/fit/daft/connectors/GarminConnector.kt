package fit.daft.connectors

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.fit.FitCrc
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.Summary
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.delay
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.minus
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
import kotlin.math.floor
import kotlin.math.round

class GarminConnectorError(
    message: String,
    val code: String = "garmin-error",
    val status: Int = 0,
    val revoked: Boolean = false,
    val rateLimited: Boolean = false,
    val retryAfterMs: Long = 0L,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class GarminToken(
    val token: String,
    val tokenExp: Long,
)

data class GarminStatus(
    val state: String,
    val connected: Boolean,
    val daysRemaining: Int?,
    val expiresOn: String?,
    val rateLimitedUntil: Long?,
    val lastSyncAt: Long?,
    val lastError: String?,
)

data class GarminHistory(
    val range: String?,
    val from: String?,
    val done: Boolean,
    val activitiesOldest: String,
    val healthOldest: String,
)

data class GarminSyncResult(
    val activitiesImported: Int,
    val activitiesSkipped: Int,
    val fitFilesImported: Int,
    val wellnessDaysSaved: Int,
    /** Activities whose .fit could not be read this sync (no map or charts for them), and why. */
    val fitFilesMissing: Int = 0,
    val fitProblem: String? = null,
)

/**
 * Pure-Kotlin port of `src/connectors/garmin.js` and the Garmin sync/FIT-decode
 * paths of `src/connectors/garmin-files.js` & `src/connectors/index.js`.
 */
@OptIn(ExperimentalEncodingApi::class)
object GarminMappers {
    const val GARMIN_BASE_URL: String = "https://personal.connectapi.garmin.com"
    const val TOKEN_PATH: String = "/personalapitoken-service/personal-api/personal-api-key/token"
    const val WINDOW_DAYS: Int = 28
    const val PAGE_SIZE: Int = 50
    const val DAY_MS: Long = 86_400_000L
    const val EXPIRING_SOON_DAYS: Int = 7
    const val RENEW_BEFORE_S: Long = 3600L
    const val REVOKED_MESSAGE: String =
        "Garmin no longer accepts this Personal API key (expired or revoked). Generate a new key on Garmin Connect Web and reconnect."

    private val ISO_DAY_PREFIX = Regex("""^\d{4}-\d{2}-\d{2}""")
    private val ISO_DAY_EXACT = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val CYCLING_RE = Regex("""(cycling|biking|_ride$|^ride$|virtual_ride|e_bike|bmx|cyclocross)""")
    private val RUN_RE = Regex("""running|_run$|^run$""")
    private val SWIM_RE = Regex("""swimming|swim""")
    private val WALK_RE = Regex("""walking|^walk""")
    private val HIKE_RE = Regex("""hiking""")

    private val SUB_SPORTS: List<Pair<Regex, String>> = listOf(
        Regex("""virtual_ride|zwift""") to "virtual",
        Regex("""indoor_cycling|indoor_hand|spin""") to "indoor",
        Regex("""gravel""") to "gravel",
        Regex("""mountain|downhill|enduro_mtb|bmx""") to "mtb",
        Regex("""cyclocross""") to "cx",
        Regex("""track_cycling""") to "track",
        Regex("""e_bike""") to "ebike",
        Regex("""road_biking""") to "road",
        Regex("""trail_running|ultra_run""") to "trail",
        Regex("""treadmill|indoor_running""") to "treadmill",
        Regex("""track_running""") to "track",
        Regex("""virtual_run""") to "virtual",
        Regex("""street_running|^running$""") to "road",
    )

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

    internal fun dayOf(el: JsonElement?): String? {
        val s = str(el) ?: return null
        return if (ISO_DAY_PREFIX.containsMatchIn(s)) s.substring(0, 10) else null
    }

    internal fun utcMs(el: JsonElement?): Long? {
        val raw = str(el)?.trim() ?: return null
        if (raw.length < 10) return null
        val iso = raw.replace(' ', 'T')
        val normalized = if (Regex("""[zZ]|[+-]\d\d:?\d\d$""").containsMatchIn(iso)) iso else "${iso}Z"
        return runCatching { Instant.parse(normalized).toEpochMilliseconds() }.getOrNull()
    }

    fun isoDay(ms: Long): String =
        Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).date.toString()

    /**
     * Decodes JWT `exp` claim (seconds) without exposing token contents on failure.
     */
    fun parseJwtExp(token: String): Long? = runCatching {
        val part = token.split('.').getOrNull(1) ?: return null
        val norm = part.replace('-', '+').replace('_', '/')
        val pad = norm + "=".repeat((4 - (norm.length % 4)) % 4)
        val decoded = Base64.decode(pad).decodeToString()
        val obj = json.parseToJsonElement(decoded).jsonObject
        num(obj["exp"])?.toLong()
    }.getOrNull()

    fun sportOf(typeKey: String?): String {
        val k = typeKey?.lowercase().orEmpty()
        if (k.isEmpty()) return "other"
        if (CYCLING_RE.containsMatchIn(k)) return "cycling"
        if (RUN_RE.containsMatchIn(k)) return "run"
        if (SWIM_RE.containsMatchIn(k)) return "swim"
        if (WALK_RE.containsMatchIn(k)) return "walk"
        if (HIKE_RE.containsMatchIn(k)) return "hike"
        if (k == "strength_training") return "weighttraining"
        return k
    }

    fun subSportOf(typeKey: String?): String? {
        val k = typeKey?.lowercase().orEmpty()
        return SUB_SPORTS.firstOrNull { (re, _) -> re.containsMatchIn(k) }?.second
    }

    fun buildDateWindows(fromDay: String, toDay: String, windowDays: Int = WINDOW_DAYS): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val from = LocalDate.parse(fromDay)
        val to = LocalDate.parse(toDay)
        var cur = from
        val step = (windowDays - 1).coerceAtLeast(0)
        while (cur <= to) {
            val endMs = (cur.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() + step * DAY_MS)
                .coerceAtMost(to.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds())
            val end = Instant.fromEpochMilliseconds(endMs).toLocalDateTime(TimeZone.UTC).date
            out += cur.toString() to end.toString()
            val nextMs = end.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() + DAY_MS
            cur = Instant.fromEpochMilliseconds(nextMs).toLocalDateTime(TimeZone.UTC).date
        }
        return out
    }

    fun activityToSummary(a: JsonObject): RideSummary? {
        val rawIdEl = a["activityId"] ?: a["activityID"] ?: a["id"] ?: return null
        val rawId = (rawIdEl as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val day = dayOf(a["startTimeLocal"]) ?: dayOf(a["startTimeGMT"]) ?: return null

        val typeKey = str((a["activityType"] as? JsonObject)?.get("typeKey"))
            ?: str((a["activityTypeDTO"] as? JsonObject)?.get("typeKey"))
            ?: str(a["activityType"])
        val sport = sportOf(typeKey)
        val subSport = if (sport == "cycling" || sport == "run") subSportOf(typeKey) else null
        val duration = jsRoundInt(firstNum(a["movingDuration"], a["duration"], a["elapsedDuration"]) ?: 0.0).toDouble()
        val cycling = sport == "cycling"
        val avgPower = if (cycling) firstNum(a["avgPower"], a["averagePower"]) else null
        val npVal = if (cycling) firstNum(a["normPower"], a["normalizedPower"]) else null
        val hasPower = cycling && ((avgPower ?: 0.0) > 0.0 || (npVal ?: 0.0) > 0.0)
        fun p(v: Double?): Double? = if (hasPower) v else null

        val best = LinkedHashMap<Int, Double>()
        for (w in Summary.DURATIONS) {
            val v = p(num(a["maxAvgPower_$w"]))
            if (v != null && v > 0.0) best[w] = v
        }
        val rawZones = (1..7).map { i -> num(a["powerTimeInZone_$i"]) }
        val zoneSeconds = if (hasPower && rawZones.all { it != null }) {
            rawZones.map { jsRoundInt(it!!).toDouble() }
        } else {
            List(7) { 0.0 }
        }
        val start = utcMs(a["startTimeGMT"])
            ?: utcMs(a["startTimeLocal"])
            ?: LocalDate.parse(day).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val name = str(a["activityName"])?.trim() ?: "Activity"
        val notes = str(a["description"])?.trim()
        val kj = if (hasPower && (avgPower ?: 0.0) > 0.0) {
            jsRoundInt((avgPower!! * duration) / 1000.0).toDouble()
        } else {
            null
        }

        return RideSummary(
            id = "garmin-$rawId",
            day = day,
            start = start,
            name = name,
            sport = sport,
            subSport = subSport,
            source = "garmin",
            hasFit = false,
            version = 1,
            duration = duration,
            distance = num(a["distance"]),
            elevationGain = firstNum(a["elevationGain"], a["totalElevationGain"]),
            tss = p(num(a["trainingStressScore"])),
            intensity = p(num(a["intensityFactor"])),
            np = p(npVal),
            avgPower = p(avgPower),
            kj = kj,
            zoneSeconds = zoneSeconds,
            best = best,
            avgHr = firstNum(a["averageHR"], a["averageHr"], a["avgHr"]),
            maxHr = firstNum(a["maxHR"], a["maxHr"]),
            ftp = firstNum(a["functionalThresholdPower"], a["ftp"]),
            notes = notes,
        )
    }

    /** Threshold heart rate per sport from heartRateZones/v2 (the sport's own, else DEFAULT), as the web app. */
    fun thresholdsFrom(zones: JsonElement?): Pair<Int?, Int?> {
        val list = listOf(zones, "data")
        fun of(sport: String) = firstNum(list.firstOrNull { str(it["sport"])?.uppercase() == sport }?.get("lactateThresholdHeartRateUsed"))
            ?.takeIf { it in 80.0..230.0 }?.let { kotlin.math.round(it).toInt() }
        val def = of("DEFAULT")
        return (of("CYCLING") ?: def) to (of("RUNNING") ?: def)
    }

    private fun listOf(res: JsonElement?, vararg keys: String): List<JsonObject> {
        if (res is JsonArray) return res.mapNotNull { it as? JsonObject }
        val obj = res as? JsonObject ?: return emptyList()
        for (k in keys) {
            val arr = obj[k] as? JsonArray
            if (arr != null) return arr.mapNotNull { it as? JsonObject }
        }
        return emptyList()
    }

    fun wellnessFrom(
        rider: String = "default",
        hrv: JsonElement? = null,
        daily: JsonElement? = null,
        sleep: JsonElement? = null,
        bodyBattery: JsonElement? = null,
        stress: JsonElement? = null,
        spo2: JsonElement? = null,
        weight: JsonElement? = null,
        vo2: JsonElement? = null,
    ): Map<String, WellnessDay> {
        val byDay = LinkedHashMap<String, WellnessDay>()
        fun edit(day: String?, fn: (WellnessDay) -> WellnessDay) {
            if (day == null) return
            val cur = byDay[day] ?: WellnessDay(rider = rider, day = day, source = "garmin")
            byDay[day] = fn(cur)
        }

        for (h in listOf(hrv, "hrvSummaries", "data")) {
            val day = dayOf(h["calendarDate"]) ?: dayOf(h["date"])
            val v = firstNum(h["lastNightAvg"], h["lastNight"], h["hrv"])
            if (v != null) edit(day) { it.copy(hrv = v) }
        }
        for (d in listOf(daily, "data", "dailySummaries")) {
            val day = dayOf(d["calendarDate"]) ?: dayOf(d["date"])
            val rhr = firstNum(
                d["restingHeartRate"],
                (d["heartRate"] as? JsonObject)?.get("restingValue"),
                d["restingHeartRateValue"],
            )
            val sp = firstNum(d["averageSpo2"], d["avgSpo2Value"], d["latestSpo2"])
            if (rhr != null || sp != null) {
                edit(day) {
                    it.copy(
                        rhr = rhr ?: it.rhr,
                        restingHR = rhr ?: it.restingHR,
                        spo2 = sp ?: it.spo2,
                    )
                }
            }
        }
        for (raw in listOf(sleep, "dailySleepSummaries", "data")) {
            val s = (raw["dailySleepDTO"] as? JsonObject) ?: raw
            val day = dayOf(s["calendarDate"]) ?: dayOf(s["date"])
            val secs = firstNum(s["sleepTimeSeconds"], s["sleepSeconds"])
            val score = firstNum(
                ((s["sleepScores"] as? JsonObject)?.get("overall") as? JsonObject)?.get("value"),
                s["sleepScore"],
                raw["sleepScore"],
            )
            val sp = firstNum(s["averageSpO2Value"], s["avgSleepSpo2"])
            if (secs != null || score != null || sp != null) {
                edit(day) {
                    it.copy(
                        sleepSeconds = secs ?: it.sleepSeconds,
                        sleep = secs ?: it.sleep,
                        sleepScore = score ?: it.sleepScore,
                        spo2 = sp ?: it.spo2,
                    )
                }
            }
        }
        for (b in listOf(bodyBattery, "data", "bodyBatteryReports")) {
            val day = dayOf(b["calendarDate"]) ?: dayOf(b["date"])
            val arrMax = (b["bodyBatteryValuesArray"] as? JsonArray)
                ?.mapNotNull { el -> (el as? JsonArray)?.getOrNull(1)?.let { num(it) } }
                ?.maxOrNull()
            val bb = firstNum(b["bodyBatteryHighestValue"], b["highest"]) ?: arrMax
            if (bb != null) edit(day) { it.copy(bodyBattery = bb) }
        }
        for (s in listOf(stress, "values", "data")) {
            val day = dayOf(s["calendarDate"]) ?: dayOf(s["date"])
            val st = firstNum(
                (s["values"] as? JsonObject)?.get("overallStressLevel"),
                s["overallStressLevel"],
                s["averageStressLevel"],
            )
            if (st != null) edit(day) { it.copy(stress = st) }
        }
        for (sp in listOf(spo2, "data", "dailySpo2Summaries")) {
            val day = dayOf(sp["calendarDate"]) ?: dayOf(sp["date"])
            val v = firstNum(sp["averageSpO2"], sp["averageSpo2"], sp["avgValue"], sp["spo2"])
            if (v != null) edit(day) { it.copy(spo2 = v) }
        }
        for (w in listOf(weight, "dailyWeightSummaries", "dateWeightList", "data")) {
            val day = dayOf(w["summaryDate"]) ?: dayOf(w["calendarDate"]) ?: dayOf(w["date"])
            val rawW = firstNum((w["latestWeight"] as? JsonObject)?.get("weight"), w["weight"])
            if (rawW != null) {
                val kg = if (rawW > 300.0) jsRoundDecimals(rawW / 1000.0, 2) else jsRoundDecimals(rawW, 2)
                edit(day) { it.copy(weight = kg) }
            }
        }
        for (v in listOf(vo2, "data")) {
            val cyc = v["cycling"] as? JsonObject
            val gen = v["generic"] as? JsonObject
            val day = dayOf(cyc?.get("calendarDate")) ?: dayOf(gen?.get("calendarDate")) ?: dayOf(v["calendarDate"])
            val vo2Val = firstNum(
                cyc?.get("vo2MaxPreciseValue"),
                cyc?.get("vo2MaxValue"),
                gen?.get("vo2MaxPreciseValue"),
                gen?.get("vo2MaxValue"),
                v["vo2MaxValue"],
            )
            if (vo2Val != null) edit(day) { it.copy(vo2max = vo2Val) }
        }
        return byDay
    }

    fun computeStatus(meta: JsonObject?, nowMs: Long): GarminStatus {
        val hasSecret = (meta?.get("hasSecret") as? JsonPrimitive)?.contentOrNull == "true"
        val revoked = (meta?.get("revoked") as? JsonPrimitive)?.contentOrNull == "true"
        val expiresOn = str(meta?.get("expiresOn"))?.takeIf { ISO_DAY_EXACT.matches(it) }
        val rateLimitedUntil = num(meta?.get("rateLimitedUntil"))?.toLong()?.takeIf { it > nowMs }
        val lastSyncAt = num(meta?.get("lastSyncAt"))?.toLong()
        val lastError = str(meta?.get("lastError"))
        val daysRemaining = expiresOn?.let {
            val expMs = LocalDate.parse(it).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
            floor((expMs - nowMs).toDouble() / DAY_MS.toDouble()).toInt()
        }
        return when {
            revoked -> GarminStatus("revoked", false, daysRemaining, expiresOn, null, lastSyncAt, lastError ?: REVOKED_MESSAGE)
            !hasSecret -> GarminStatus("disconnected", false, null, null, null, lastSyncAt, lastError)
            rateLimitedUntil != null -> GarminStatus("rate-limited", true, daysRemaining, expiresOn, rateLimitedUntil, lastSyncAt, lastError)
            daysRemaining != null && daysRemaining <= EXPIRING_SOON_DAYS -> GarminStatus("expiring-soon", true, daysRemaining, expiresOn, null, lastSyncAt, lastError)
            else -> GarminStatus("active", true, daysRemaining, expiresOn, null, lastSyncAt, lastError)
        }
    }
}

/**
 * Garmin Personal API client backed strictly by [ConnectorVault], [DaftStore],
 * [WellnessStore], and [ZipExtractor]. Never logs or leaks plaintext API keys or bearer tokens.
 */
class GarminConnector(
    private val httpClient: HttpClient,
    private val vault: ConnectorVault,
    private val store: DaftStore,
    private val wellnessStore: WellnessStore,
    private val baseUrl: String = GarminMappers.GARMIN_BASE_URL,
    private val retryPolicy: RetryAfterBackoff.RetryPolicy = RetryAfterBackoff.RetryPolicy(),
    private val maxFitBytes: Int = DEFAULT_MAX_FIT_BYTES,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val sleep: (suspend (Long) -> Unit)? = null,
    private val json: Json = GarminMappers.json,
) {
    private val base = baseUrl.trimEnd('/')
    /** Why the last [downloadAndDecodeFit] returned null, for the sync result line. */
    private var lastFitProblem: String? = null
    private var lastOptionalStatus: Int = 0

    suspend fun connect(apiKey: String, expiresOn: String? = null): GarminStatus {
        val trimmed = apiKey.trim()
        if (trimmed.length < 8) {
            throw GarminConnectorError("Enter a valid Garmin Personal API key.", code = "invalid-key", status = 400)
        }
        val tok = exchangeToken(trimmed)
        val secrets = buildJsonObject {
            put("apiKey", trimmed)
            put("token", tok.token)
            put("tokenExp", tok.tokenExp)
        }
        val meta = buildJsonObject {
            if (expiresOn != null) put("expiresOn", expiresOn)
            put("revoked", false)
            put("lastError", JsonNull)
            put("rateLimitedUntil", JsonNull)
        }
        vault.saveCredentials(SERVICE, secrets, meta)
        return status()
    }

    fun disconnect(): GarminStatus {
        vault.wipeCredentials(SERVICE)
        return status()
    }

    fun status(): GarminStatus = GarminMappers.computeStatus(vault.getMeta(SERVICE), now())

    suspend fun exchangeToken(apiKey: String): GarminToken {
        val trimmed = apiKey.trim()
        if (trimmed.length < 8) {
            throw GarminConnectorError("Enter a valid Garmin Personal API key.", code = "invalid-key", status = 400)
        }
        val response = RetryAfterBackoff.executeWithRetry(
            policy = retryPolicy,
            now = now,
            sleep = sleep,
            onExhausted = { status, retryAfterMs ->
                throw GarminConnectorError(
                    "Garmin Personal API rate limit reached.",
                    code = "rate-limited",
                    status = status,
                    rateLimited = true,
                    retryAfterMs = retryAfterMs,
                )
            },
        ) {
            httpClient.post("$base${GarminMappers.TOKEN_PATH}") {
                header(HttpHeaders.Accept, "*/*")
                header(HttpHeaders.Authorization, "ApiKey $trimmed")
            }
        }
        val code = response.status.value
        if (code == 401 || code == 403) {
            throw GarminConnectorError(GarminMappers.REVOKED_MESSAGE, code = "revoked", status = code, revoked = true)
        }
        val text = runCatching { response.bodyAsText().trim() }.getOrDefault("")
        if (code !in 200..299 || text.isEmpty()) {
            throw GarminConnectorError("Garmin token request failed ($code).", status = code)
        }
        var token = text
        if (text.startsWith('{')) {
            runCatching {
                val obj = json.parseToJsonElement(text).jsonObject
                token = (GarminMappers.str(obj["access_token"]) ?: GarminMappers.str(obj["token"]) ?: text).trim()
            }
        }
        val exp = GarminMappers.parseJwtExp(token) ?: (now() / 1000L + 23L * 3600L)
        return GarminToken(token = token, tokenExp = exp)
    }

    private suspend fun getBearer(force: Boolean): String {
        val creds = vault.openCredentials(SERVICE)
            ?: throw GarminConnectorError("Garmin is not connected.", code = "not-connected")
        val apiKey = GarminMappers.str(creds["apiKey"])
            ?: throw GarminConnectorError("Garmin credentials are incomplete.", code = "not-connected")
        val curToken = GarminMappers.str(creds["token"])
        val curExp = GarminMappers.num(creds["tokenExp"])?.toLong()
        val nowSec = now() / 1000L
        if (!force && curToken != null && curExp != null && (curExp - nowSec) > GarminMappers.RENEW_BEFORE_S) {
            return curToken
        }
        val next = exchangeToken(apiKey)
        val updated = buildJsonObject {
            put("apiKey", apiKey)
            put("token", next.token)
            put("tokenExp", next.tokenExp)
        }
        vault.saveCredentials(SERVICE, updated, ifKey = apiKey)
        return next.token
    }

    suspend fun getJson(path: String, optional: Boolean = false): JsonElement? {
        val res = getRawResponse(path, accept = "application/json", optional = optional) ?: return null
        val text = res.bodyAsText()
        return if (text.isBlank()) null else json.parseToJsonElement(text)
    }

    suspend fun getBytes(path: String, optional: Boolean = false): ByteArray? {
        val res = getRawResponse(path, accept = "*/*", optional = optional) ?: return null
        return res.bodyAsBytes()
    }

    private suspend fun getRawResponse(
        path: String,
        accept: String,
        optional: Boolean,
    ): io.ktor.client.statement.HttpResponse? {
        var renewedOnce = false
        while (true) {
            val response = RetryAfterBackoff.executeWithRetry(
                policy = retryPolicy,
                now = now,
                sleep = sleep,
                onExhausted = { status, retryAfterMs ->
                    throw GarminConnectorError(
                        "Garmin Personal API rate limit reached.",
                        code = "rate-limited",
                        status = status,
                        rateLimited = true,
                        retryAfterMs = retryAfterMs,
                    )
                },
            ) {
                val bearer = getBearer(force = false)
                httpClient.get("$base$path") {
                    header(HttpHeaders.Accept, accept)
                    header(HttpHeaders.Authorization, "Bearer $bearer")
                }
            }
            val code = response.status.value
            if (code == 401 || code == 403) {
                if (!renewedOnce) {
                    renewedOnce = true
                    getBearer(force = true)
                    continue
                }
                if (optional) { lastOptionalStatus = code; return null }
                throw GarminConnectorError("Garmin refused request ($code).", status = code)
            }
            if (code !in 200..299) {
                if (optional) { lastOptionalStatus = code; return null }
                throw GarminConnectorError("Garmin answered $code.", status = code)
            }
            return response
        }
    }

    /**
     * Downloads a Garmin activity `.zip` or raw `.fit`, extracts safely via [ZipExtractor],
     * verifies the FIT CRC, decodes samples via [FitRecords], and computes a DAFT.fit [RideSummary].
     */
    suspend fun downloadAndDecodeFit(
        activityId: String,
        baseSummary: RideSummary,
        ftp: Double = 200.0,
        weight: Double = 75.0,
    ): Pair<ByteArray, RideSummary>? {
        lastFitProblem = null
        lastOptionalStatus = 0
        val payload = getBytes("/download-service/files/activity/${encodePathSegment(activityId)}", optional = true)
            ?: return null.also { lastFitProblem = "Garmin sent no file (HTTP $lastOptionalStatus)" }
        val fitBytes = runCatching { ZipExtractor.extractFitPayload(payload, maxBytes = maxFitBytes) }
            .getOrElse { e -> return null.also { lastFitProblem = "could not unpack the file (${e.message})" } }
            ?: return null.also { lastFitProblem = "no .fit inside the download (${payload.size} bytes)" }
        if (!FitCrc.checkIntegrity(fitBytes)) return null.also { lastFitProblem = "the .fit checksum failed" }
        val samplesOut = runCatching { FitRecords.fitToSamples(fitBytes) }
            .getOrElse { e -> return null.also { lastFitProblem = "could not read the .fit (${e.message})" } }
        if (samplesOut.samples.isEmpty()) return null.also { lastFitProblem = "the .fit has no data points" }
        val summary = Summary.rideSummary(
            samples = samplesOut.samples,
            id = baseSummary.id,
            start = samplesOut.start ?: baseSummary.start,
            name = baseSummary.name,
            workoutId = baseSummary.workoutId,
            ftp = ftp.takeIf { it > 0.0 } ?: samplesOut.ftp ?: baseSummary.ftp ?: 200.0,
            weight = weight.takeIf { it > 0.0 } ?: baseSummary.weight ?: 75.0,
            distance = samplesOut.distance ?: baseSummary.distance,
            sport = baseSummary.sport,
            subSport = baseSummary.subSport,
        ).copy(
            source = "garmin",
            hasFit = true,
            day = baseSummary.day,
            notes = baseSummary.notes,
        )
        return fitBytes to summary
    }

    private suspend fun fetchAndStoreFit(rawId: String, base: RideSummary, ftp: Double, weight: Double): RideSummary? {
        val (fitBytes, enriched) = downloadAndDecodeFit(rawId, base, ftp = ftp, weight = weight) ?: return null
        val activityRecord = buildJsonObject {
            put("id", enriched.id)
            put("start", enriched.start)
            put("day", enriched.day)
            put("source", "garmin")
        }
        store.put(DaftStore.STORE_ACTIVITY, activityRecord, fitBlob = fitBytes)
        return enriched
    }

    /**
     * The .fit of one Garmin activity the rider opened, when it was imported without it
     * (the Capacitor app's ensureGarminFile). First: stored or not; second: why not.
     */
    suspend fun fetchActivityFile(rideId: String, ftp: Double = 200.0, weight: Double = 75.0): Pair<Boolean, String?> {
        if (!rideId.startsWith("garmin-")) return false to null
        if (!status().connected) return false to "Garmin is not connected"
        val existing = store.get(DaftStore.STORE_EXTERNAL_RIDES, rideId)
            ?.let { runCatching { json.decodeFromJsonElement(RideSummary.serializer(), it) }.getOrNull() }
            ?: return false to null
        val enriched = try {
            fetchAndStoreFit(rideId.removePrefix("garmin-"), existing, ftp, weight)
        } catch (e: GarminConnectorError) {
            return false to (if (e.rateLimited) "Garmin asks to wait a while (rate limit)" else e.message)
        } ?: return false to lastFitProblem
        store.put(
            DaftStore.STORE_EXTERNAL_RIDES,
            json.encodeToJsonElement(RideSummary.serializer(), enriched.copy(notes = existing.notes ?: enriched.notes, workoutId = existing.workoutId ?: enriched.workoutId)).jsonObject,
        )
        return true to null
    }

    suspend fun sync(
        rider: String = "default",
        fromDay: String,
        toDay: String,
        fetchFitFiles: Boolean = true,
        ftp: Double = 200.0,
        weight: Double = 75.0,
        includeWellness: Boolean = true,
        maxFitFiles: Int = Int.MAX_VALUE,
    ): GarminSyncResult {
        val ignored = store.read(DaftStore.STORE_IGNORED_EXTERNAL_IDS)
            .mapNotNull { GarminMappers.str(it["id"]) }
            .toSet()

        var activitiesImported = 0
        var activitiesSkipped = 0
        var fitFilesImported = 0
        var wellnessSaved = 0
        var fitMissing = 0
        var fitProblem: String? = null
        var fitAsked = 0
        var fitFailures = 0

        try {
            // 0. Threshold heart rate per sport: heart rate zones on rides without a threshold of the rider's own.
            val (lthrCycling, lthrRunning) = GarminMappers.thresholdsFrom(getJson("/biometric-service/heartRateZones/v2", optional = true))
            if (lthrCycling != null || lthrRunning != null) {
                store.kvPut(
                    GARMIN_LTHR_KV_KEY,
                    buildJsonObject {
                        lthrCycling?.let { put("cycling", it) }
                        lthrRunning?.let { put("running", it) }
                    }.toString(),
                )
            }

            // 1. Activities
            var start = 0
            for (page in 0 until 50) {
                val res = getJson(
                    "/activitylist-service/activities/search/activities?start=$start&limit=${GarminMappers.PAGE_SIZE}&startDate=$fromDay&endDate=$toDay",
                )
                val list = when (res) {
                    is JsonArray -> res.mapNotNull { it as? JsonObject }
                    is JsonObject -> (res["activityList"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
                    else -> emptyList()
                }
                for (raw in list) {
                    val baseSummary = GarminMappers.activityToSummary(raw) ?: continue
                    val rawId = baseSummary.id.removePrefix("garmin-")
                    if (baseSummary.id in ignored || rawId in ignored) {
                        activitiesSkipped += 1
                        continue
                    }
                    val existing = store.get(DaftStore.STORE_EXTERNAL_RIDES, baseSummary.id)?.let {
                        runCatching { json.decodeFromJsonElement(RideSummary.serializer(), it) }.getOrNull()
                    }
                    var toStore = if (existing?.hasFit == true) {
                        existing.copy(name = baseSummary.name, notes = existing.notes ?: baseSummary.notes)
                    } else {
                        baseSummary.copy(
                            notes = existing?.notes ?: baseSummary.notes,
                            workoutId = existing?.workoutId ?: baseSummary.workoutId,
                        )
                    }
                    // The .fit files, paced like the Capacitor app: a short pause between files, at most
                    // [maxFitFiles] per sync (the rest come next sync or when the rider opens one), and
                    // none after [FILE_FAILURES] misses in a row.
                    val fileWanted = fetchFitFiles && toStore.hasFit != true &&
                        store.getActivityFitBlob(toStore.id).let { it == null || it.isEmpty() }
                    if (fileWanted && fitAsked < maxFitFiles && fitFailures < FILE_FAILURES) {
                        if (fitAsked > 0) (sleep ?: { ms -> delay(ms) })(FILE_PAUSE_MS)
                        fitAsked += 1
                        val enriched = fetchAndStoreFit(rawId, toStore, ftp, weight)
                        if (enriched != null) {
                            toStore = enriched
                            fitFilesImported += 1
                            fitFailures = 0
                        } else {
                            fitMissing += 1
                            fitFailures += 1
                            fitProblem = fitProblem ?: lastFitProblem
                        }
                    }
                    store.put(
                        DaftStore.STORE_EXTERNAL_RIDES,
                        json.encodeToJsonElement(RideSummary.serializer(), toStore).jsonObject,
                    )
                    activitiesImported += 1
                }
                if (list.size < GarminMappers.PAGE_SIZE) break
                start += GarminMappers.PAGE_SIZE
            }

            // 2. Wellness windows (precedence: manual > garmin > intervals)
            if (includeWellness) {
                for ((a, b) in GarminMappers.buildDateWindows(fromDay, toDay)) wellnessSaved += wellnessWindow(rider, a, b)
            }

            vault.updateMeta(
                SERVICE,
                buildJsonObject {
                    put("lastSyncAt", now())
                    put("lastError", JsonNull)
                    put("rateLimitedUntil", JsonNull)
                    put("revoked", false)
                },
            )
        } catch (e: GarminConnectorError) {
            vault.updateMeta(
                SERVICE,
                buildJsonObject {
                    put("lastError", e.message ?: "Garmin sync failed.")
                    if (e.revoked) put("revoked", true)
                    if (e.rateLimited && e.retryAfterMs > 0L) put("rateLimitedUntil", now() + e.retryAfterMs)
                },
            )
            throw e
        }

        return GarminSyncResult(
            activitiesImported = activitiesImported,
            activitiesSkipped = activitiesSkipped,
            fitFilesImported = fitFilesImported,
            wellnessDaysSaved = wellnessSaved,
            fitFilesMissing = fitMissing,
            fitProblem = fitProblem,
        )
    }

    /** Health data for one date window; returns how many days were saved. */
    private suspend fun wellnessWindow(rider: String, a: String, b: String): Int {
        val q = "startDate=$a&endDate=$b"
        val daysMap = GarminMappers.wellnessFrom(
            rider = rider,
            hrv = getJson("/hrv-service/hrv/daily/$a/$b", optional = true),
            daily = getJson("/usersummary-service/v2/dailysummaries?$q", optional = true),
            sleep = getJson("/sleep-service/sleep/dailySleepSummariesByDate?$q", optional = true),
            bodyBattery = getJson("/wellness-service/wellness/bodyBattery/reports/daily?$q", optional = true),
            stress = getJson("/usersummary-service/stats/stress/daily/$a/$b", optional = true),
            spo2 = getJson("/wellness-service/wellness/dailySpo2/$a/$b", optional = true),
            weight = getJson("/weight-service/weight/range/$a/$b?includeAll=true", optional = true),
            vo2 = getJson("/metrics-service/metrics/maxmet/daily/$a/$b", optional = true),
        )
        val saved = wellnessStore.upsertBatch(
            rider = rider,
            source = "garmin",
            days = daysMap.values,
            now = now(),
        )
        return saved.size
    }

    /** How far back the rider asked Garmin history to go, and how far it got. */
    fun history(defaultOldest: String): GarminHistory {
        val m = vault.getMeta(SERVICE)
        fun str(k: String) = (m?.get(k) as? JsonPrimitive)?.contentOrNull
        return GarminHistory(
            range = str("historyRange"),
            from = str("historyFrom"),
            done = str("historyDone") == "true",
            activitiesOldest = str("actOldest") ?: defaultOldest,
            healthOldest = str("healthOldest") ?: defaultOldest,
        )
    }

    /** Records how far back a regular sync reached, so history knows where to continue from. */
    fun noteSyncedFrom(day: String) {
        val m = vault.getMeta(SERVICE)
        fun str(k: String) = (m?.get(k) as? JsonPrimitive)?.contentOrNull
        vault.updateMeta(
            SERVICE,
            buildJsonObject {
                if (str("actOldest").let { it == null || it > day }) put("actOldest", day)
                if (str("healthOldest").let { it == null || it > day }) put("healthOldest", day)
            },
        )
    }

    /** Starts (or restarts) getting older history: `3m`, `6m`, `1y`, `2y` or `all`. */
    fun setHistory(range: String, today: String) {
        require(range in HISTORY_RANGES) { "Unknown history range" }
        val days = HISTORY_RANGES.getValue(range)
        val from = if (days == null) HISTORY_ALL_FROM else LocalDate.parse(today).minus(days, DateTimeUnit.DAY).toString()
        vault.updateMeta(
            SERVICE,
            buildJsonObject {
                put("historyRange", range)
                put("historyFrom", from)
                put("historyAll", days == null)
                put("historyDone", false)
                put("historyEmpty", 0)
            },
        )
    }

    /**
     * One step of the history the rider asked for: activities back to that day at once, then health
     * data a few 28-day windows at a time going back, with a pause between them so Garmin doesn't
     * rate-limit the app. The rest continues with the next sync.
     */
    suspend fun backfillHistory(
        rider: String,
        defaultOldest: String,
        manual: Boolean,
        ftp: Double = 200.0,
        weight: Double = 75.0,
        maxFitFiles: Int = Int.MAX_VALUE,
    ): GarminSyncResult {
        val m = vault.getMeta(SERVICE) ?: return GarminSyncResult(0, 0, 0, 0)
        fun str(k: String) = (m[k] as? JsonPrimitive)?.contentOrNull
        val from = str("historyFrom") ?: return GarminSyncResult(0, 0, 0, 0)
        if (str("historyDone") == "true") return GarminSyncResult(0, 0, 0, 0)
        val all = str("historyAll") == "true"
        var activities = 0
        var skipped = 0
        var fits = 0
        var olderMissing = 0
        var olderProblem: String? = null
        val actOldest = str("actOldest") ?: defaultOldest
        if (actOldest > from) {
            val r = sync(rider, fromDay = from, toDay = actOldest, ftp = ftp, weight = weight, includeWellness = false, maxFitFiles = maxFitFiles)
            activities = r.activitiesImported
            skipped = r.activitiesSkipped
            fits = r.fitFilesImported
            olderMissing = r.fitFilesMissing
            olderProblem = r.fitProblem
            vault.updateMeta(SERVICE, buildJsonObject { put("actOldest", from) })
        }
        var oldest = str("healthOldest") ?: defaultOldest
        var empty = str("historyEmpty")?.toIntOrNull() ?: 0
        var health = 0
        val max = if (manual) HISTORY_WINDOWS_MANUAL else HISTORY_WINDOWS
        var i = 0
        while (i < max && oldest > from && !(all && empty >= HISTORY_EMPTY_STOP)) {
            if (i > 0) (sleep ?: { ms -> delay(ms) })(HISTORY_PAUSE_MS)
            val end = LocalDate.parse(oldest).minus(1, DateTimeUnit.DAY)
            val start = maxOf(LocalDate.parse(from), end.minus(WINDOW_DAYS_HISTORY - 1, DateTimeUnit.DAY))
            val saved = wellnessWindow(rider, start.toString(), end.toString())
            health += saved
            empty = if (saved > 0) 0 else empty + 1
            oldest = start.toString()
            vault.updateMeta(SERVICE, buildJsonObject { put("healthOldest", oldest); put("historyEmpty", empty) })
            i++
        }
        if (oldest <= from || (all && empty >= HISTORY_EMPTY_STOP)) {
            vault.updateMeta(SERVICE, buildJsonObject { put("historyDone", true) })
        }
        return GarminSyncResult(activities, skipped, fits, health, olderMissing, olderProblem)
    }

    private fun encodePathSegment(raw: String): String =
        buildString(raw.length) {
            for (b in raw.encodeToByteArray()) {
                val c = b.toInt() and 0xFF
                if ((c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
                ) {
                    append(c.toChar())
                } else {
                    append('%')
                    append(HEX[(c ushr 4) and 0xF])
                    append(HEX[c and 0xF])
                }
            }
        }

    companion object {
        const val SERVICE: String = "garmin"
        /** Garmin's threshold heart rate, JSON {"cycling":bpm,"running":bpm}; the rider's own setting wins. */
        const val GARMIN_LTHR_KV_KEY: String = "daft.rider.garminLthr"
        /** Days back per history range (null = everything since [HISTORY_ALL_FROM]); same as the Capacitor app. */
        val HISTORY_RANGES: Map<String, Int?> = linkedMapOf("3m" to 91, "6m" to 182, "1y" to 365, "2y" to 730, "all" to null)
        const val HISTORY_ALL_FROM: String = "2000-01-01"
        /** Pause between two .fit downloads, and misses in a row before a sync stops asking (Capacitor values). */
        private const val FILE_PAUSE_MS = 250L
        private const val FILE_FAILURES = 3
        /** .fit files per sync the rider didn't ask for; Sync now gets them all. */
        const val FILES_BACKGROUND = 25
        private const val HISTORY_WINDOWS = 3
        private const val HISTORY_WINDOWS_MANUAL = 6
        private const val HISTORY_EMPTY_STOP = 4
        private const val HISTORY_PAUSE_MS = 1500L
        private const val WINDOW_DAYS_HISTORY = 28
        private const val HEX = "0123456789ABCDEF"
    }
}
