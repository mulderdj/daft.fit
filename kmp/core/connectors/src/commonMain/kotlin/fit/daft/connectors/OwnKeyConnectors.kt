package fit.daft.connectors

import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The sport of a brand's activity name (`BIKING_INDOOR`, `Trail Run`), as Garmin's are read. */
internal object BrandSports {
    fun sport(name: String?): String {
        val k = name.orEmpty().trim().lowercase().replace(' ', '_').replace('-', '_')
        return when {
            "bik" in k || "cycl" in k || k == "ride" || k.endsWith("_ride") -> "cycling"
            "run" in k || k == "treadmill" -> "run"
            "swim" in k || k == "open_water" -> "swim"
            "walk" in k -> "walk"
            "hik" in k -> "hike"
            "strength" in k -> "weighttraining"
            else -> k.ifEmpty { "other" }
        }
    }

    fun subSport(name: String?): String? {
        val k = name.orEmpty().lowercase()
        val run = sport(name) == "run"
        if (!run && sport(name) != "cycling") return null
        return when {
            "treadmill" in k || (run && "indoor" in k) -> "treadmill"
            "virtual" in k -> "virtual"
            "trail" in k -> "trail"
            "track" in k -> "track"
            "indoor" in k -> "indoor"
            "gravel" in k -> "gravel"
            "mountain" in k || "mtb" in k -> "mtb"
            "cyclecross" in k || "cyclocross" in k -> "cx"
            "ebik" in k || "e-bike" in k -> "ebike"
            "road" in k -> "road"
            else -> null
        }
    }
}

internal fun localDay(ms: Long, zone: TimeZone): String = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone).date.toString()

/**
 * Polar AccessLink v3 (https://www.polar.com/accesslink-api). The rider makes their own client at
 * admin.polaraccesslink.com. Polar only gives activities uploaded after the rider connected, for 30 days.
 */
class PolarConnector(
    http: HttpClient,
    vault: ConnectorVault,
    store: DaftStore,
    wellness: WellnessStore,
    now: () -> Long,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) : BrandConnector(Brand.POLAR, http, vault, store, wellness, now, sleep) {

    override suspend fun signIn(clientId: String, clientSecret: String, openBrowser: (String) -> Unit): BrandCredentials {
        val code = browserCode(
            "https://flow.polar.com/oauth2/authorization",
            mapOf("client_id" to clientId, "redirect_uri" to LoopbackSignIn.REDIRECT, "scope" to "accesslink.read_all"),
            openBrowser,
        )
        val answer = postToken(
            "https://polarremote.com/v2/oauth2/token",
            mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to LoopbackSignIn.REDIRECT),
            basic(clientId, clientSecret),
        )
        val c = withTokens(BrandCredentials(clientId, clientSecret, accessToken = ""), answer)
        // Polar wants the rider registered with the client first; 409: they already are.
        val r = send(
            "$API/users", HttpMethod.Post,
            mapOf(HttpHeaders.Authorization to "Bearer ${c.accessToken}", HttpHeaders.Accept to "application/json"),
            buildJsonObject { put("member-id", Pkce.random(12)) }.toString(),
        )
        if (r.status == 403) throw BrandError("Polar needs your consents first: accept them in your Polar Flow account settings.", status = 403)
        if (r.status !in 200..299 && r.status != 409) throw failure(r)
        return c
    }

    /** Polar's tokens last until they are revoked, and there is nothing to renew them with. */
    override suspend fun renew(c: BrandCredentials): BrandCredentials = throw signInAgain()

    override suspend fun activities(fromDay: String, toDay: String): List<RideSummary> =
        list(getJson("$API/exercises")).mapNotNull(::summary).filter { it.day in fromDay..toDay }

    internal fun summary(e: kotlinx.serialization.json.JsonObject): RideSummary? {
        val id = str(e["id"]) ?: return null
        val local = str(e["start_time"])?.let { runCatching { LocalDateTime.parse(it.removeSuffix("Z")) }.getOrNull() } ?: return null
        val offsetMin = num(e["start_time_utc_offset"]) ?: 0.0
        val hr = obj(e["heart_rate"])
        val detail = str(e["detailed_sport_info"]) ?: str(e["sport"])
        return RideSummary(
            id = "polar-$id",
            day = local.date.toString(),
            start = local.toInstant(TimeZone.UTC).toEpochMilliseconds() - (offsetMin * 60_000).toLong(),
            name = detail?.lowercase()?.replace('_', ' ')?.replaceFirstChar { it.uppercase() } ?: "Polar",
            sport = BrandSports.sport(detail),
            subSport = BrandSports.subSport(detail),
            source = "polar",
            hasFit = false,
            version = 1,
            duration = str(e["duration"])?.let { kotlin.time.Duration.parseIsoStringOrNull(it) }?.inWholeSeconds?.toDouble() ?: 0.0,
            distance = num(e["distance"]),
            avgHr = num(hr?.get("average")),
            maxHr = num(hr?.get("maximum")),
        )
    }

    override suspend fun file(row: RideSummary): ActivityFiles.Download {
        val r = authorised("$API/exercises/${row.id.removePrefix("polar-")}/fit", headers = mapOf(HttpHeaders.Accept to "*/*"))
        if (r.status != 200) throw if (r.status == 204) BrandError("Polar has no file for this activity", status = 204) else failure(r)
        return ActivityFiles.Download(r.bytes)
    }

    override suspend fun health(fromDay: String, toDay: String): List<WellnessDay> {
        val days = LinkedHashMap<String, WellnessDay>()
        fun day(d: String) = days[d] ?: WellnessDay(id = "", rider = "", day = d, source = "polar", updatedAt = 0L)
        for (n in list(obj(optional("$API/users/sleep"))?.get("nights"))) {
            val d = str(n["date"]) ?: continue
            val asleep = listOf("light_sleep", "deep_sleep", "rem_sleep", "unrecognized_sleep_stage").sumOf { num(n[it]) ?: 0.0 }
            days[d] = day(d).copy(
                sleepSeconds = asleep.takeIf { it > 0 }, sleep = asleep.takeIf { it > 0 }, sleepScore = num(n["sleep_score"]),
                sleepDeep = num(n["deep_sleep"]), sleepRem = num(n["rem_sleep"]), sleepLight = num(n["light_sleep"]),
            )
        }
        for (n in list(obj(optional("$API/users/nightly-recharge"))?.get("recharges"))) {
            val d = str(n["date"]) ?: continue
            days[d] = day(d).copy(hrv = num(n["heart_rate_variability_avg"]), respiration = num(n["breathing_rate_avg"]))
        }
        // The weight counts on the day it was last changed in Polar Flow.
        obj(optional("$API/users/physical-info"))?.let { p ->
            val d = (str(p["modified"]) ?: str(p["created"]))?.take(10) ?: return@let
            days[d] = day(d).copy(weight = num(p["weight"]), vo2max = num(p["vo2_max"]))
        }
        return days.values.filter { it.day in fromDay..toDay }
    }

    /** Health data the rider didn't allow, or has none of, doesn't stop their activities. */
    private suspend fun optional(url: String): JsonElement? = try {
        getJson(url)
    } catch (e: BrandError) {
        if (e.status in setOf(403, 404)) null else throw e
    }

    private companion object {
        const val API = "https://www.polaraccesslink.com/v3"
    }
}

/**
 * Wahoo Cloud API (https://cloud-api.wahooligan.com). The rider registers their own app at
 * developers.wahooligan.com with "Confidential?" set to No, so there is no secret (PKCE).
 */
class WahooConnector(
    http: HttpClient,
    vault: ConnectorVault,
    store: DaftStore,
    wellness: WellnessStore,
    now: () -> Long,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) : BrandConnector(Brand.WAHOO, http, vault, store, wellness, now, sleep) {
    /** File addresses of the last list, so a file costs no request of the 25 per 5 minutes a new app gets. */
    private val addresses = java.util.concurrent.ConcurrentHashMap<String, String>()

    override suspend fun signIn(clientId: String, clientSecret: String, openBrowser: (String) -> Unit): BrandCredentials {
        val verifier = Pkce.random()
        val code = browserCode(
            "$HOST/oauth/authorize",
            mapOf(
                "client_id" to clientId, "redirect_uri" to LoopbackSignIn.REDIRECT, "scope" to "user_read workouts_read offline_data",
                "code_challenge" to Pkce.challenge(verifier), "code_challenge_method" to "S256",
            ),
            openBrowser,
        )
        val answer = postToken(
            "$HOST/oauth/token",
            mapOf(
                "client_id" to clientId, "code" to code, "redirect_uri" to LoopbackSignIn.REDIRECT,
                "grant_type" to "authorization_code", "code_verifier" to verifier,
            ),
        )
        return withTokens(BrandCredentials(clientId, accessToken = "", verifier = verifier), answer)
    }

    override suspend fun renew(c: BrandCredentials): BrandCredentials = withTokens(
        c,
        postToken(
            "$HOST/oauth/token",
            mapOf(
                "client_id" to c.clientId, "grant_type" to "refresh_token",
                "refresh_token" to c.refreshToken.orEmpty(), "code_verifier" to c.verifier.orEmpty(),
            ),
        ),
    )

    override suspend fun activities(fromDay: String, toDay: String): List<RideSummary> {
        val out = ArrayList<RideSummary>()
        var seen = 0
        for (page in 1..MAX_PAGES) {
            val answer = obj(getJson("$HOST/v1/workouts?page=$page&per_page=$PER_PAGE")) ?: break
            val rows = list(answer["workouts"])
            for (w in rows) {
                val row = summary(w) ?: continue
                if (row.day in fromDay..toDay) out += row
            }
            seen += rows.size
            // newest first: the rest is older than what is asked for
            val oldest = rows.lastOrNull()?.let { str(it["starts"]) }?.take(10)
            if (rows.isEmpty() || seen >= (num(answer["total"])?.toInt() ?: 0) || (oldest != null && oldest < fromDay)) break
        }
        return out
    }

    /** A workout that was done; null for one that is only planned, which has no summary yet. */
    internal fun summary(w: kotlinx.serialization.json.JsonObject): RideSummary? {
        val id = str(w["id"]) ?: return null
        val s = obj(w["workout_summary"]) ?: return null
        val start = str(w["starts"])?.let { runCatching { Instant.parse(it) }.getOrNull() }?.toEpochMilliseconds() ?: return null
        val zone = str(s["time_zone"])?.let { runCatching { TimeZone.of(it) }.getOrNull() } ?: TimeZone.currentSystemDefault()
        val type = TYPES[num(w["workout_type_id"])?.toInt()] ?: "other"
        str(obj(s["file"])?.get("url"))?.let { addresses["wahoo-$id"] = it }
        return RideSummary(
            id = "wahoo-$id",
            day = localDay(start, zone),
            start = start,
            name = str(w["name"]) ?: str(s["name"]) ?: "Wahoo",
            sport = BrandSports.sport(type),
            subSport = BrandSports.subSport(type),
            source = "wahoo",
            hasFit = false,
            version = 1,
            duration = num(s["duration_active_accum"]) ?: num(s["duration_total_accum"]) ?: 0.0,
            distance = num(s["distance_accum"]),
            elevationGain = num(s["ascent_accum"]),
            avgPower = num(s["power_avg"])?.takeIf { it > 0 },
            avgHr = num(s["heart_rate_avg"])?.takeIf { it > 0 },
            avgCadence = num(s["cadence_avg"])?.takeIf { it > 0 },
        )
    }

    override suspend fun file(row: RideSummary): ActivityFiles.Download {
        val url = addresses[row.id] ?: run {
            val s = obj(getJson("$HOST/v1/workouts/${row.id.removePrefix("wahoo-")}/workout_summary"))
            str(obj(s?.get("file"))?.get("url"))
        } ?: return ActivityFiles.Download(null, "Wahoo has no file for this activity", none = true)
        return ActivityFiles.Download(download(url))
    }

    private companion object {
        const val HOST = "https://api.wahooligan.com"
        const val PER_PAGE = 100
        const val MAX_PAGES = 20

        /** Wahoo's workout types that matter to the app; the rest is "other". */
        val TYPES: Map<Int, String> = mapOf(
            0 to "BIKING", 11 to "BIKING_CYCLECROSS", 12 to "BIKING_INDOOR", 13 to "BIKING_MOUNTAIN", 14 to "BIKING_RECUMBENT",
            15 to "BIKING_ROAD", 16 to "BIKING_TRACK", 21 to "BIKING_INDOOR", 49 to "BIKING_INDOOR", 61 to "BIKING_INDOOR",
            64 to "EBIKING", 68 to "BIKING_VIRTUAL",
            1 to "RUNNING", 3 to "RUNNING_TRACK", 4 to "RUNNING_TRAIL", 5 to "RUNNING_TREADMILL", 19 to "RUNNING_TREADMILL",
            67 to "RUNNING", 71 to "RUNNING_VIRTUAL",
            6 to "WALKING", 7 to "WALKING", 8 to "WALKING", 56 to "WALKING", 9 to "HIKING", 10 to "HIKING",
            25 to "SWIMMING", 26 to "SWIMMING", 22 to "rowing", 39 to "rowing", 20 to "elliptical", 66 to "yoga",
        )
    }
}

/**
 * Hammerhead (https://api.hammerhead.io/v1/docs), for the Karoo. The rider makes a developer account
 * on their Hammerhead dashboard. Rides only: that is all a Karoo records.
 */
class HammerheadConnector(
    http: HttpClient,
    vault: ConnectorVault,
    store: DaftStore,
    wellness: WellnessStore,
    now: () -> Long,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) : BrandConnector(Brand.HAMMERHEAD, http, vault, store, wellness, now, sleep) {

    override suspend fun signIn(clientId: String, clientSecret: String, openBrowser: (String) -> Unit): BrandCredentials {
        val code = browserCode(
            "$AUTH/authorize",
            mapOf("client_id" to clientId, "redirect_uri" to LoopbackSignIn.REDIRECT, "scope" to "activity:read"),
            openBrowser,
        )
        val answer = postToken(
            "$AUTH/token",
            mapOf(
                "client_id" to clientId, "client_secret" to clientSecret, "grant_type" to "authorization_code",
                "code" to code, "redirect_uri" to LoopbackSignIn.REDIRECT,
            ),
        )
        return withTokens(BrandCredentials(clientId, clientSecret, accessToken = ""), answer)
    }

    override suspend fun renew(c: BrandCredentials): BrandCredentials = withTokens(
        c,
        postToken(
            "$AUTH/token",
            mapOf(
                "client_id" to c.clientId, "client_secret" to c.clientSecret.orEmpty(),
                "grant_type" to "refresh_token", "refresh_token" to c.refreshToken.orEmpty(),
            ),
        ),
    )

    override suspend fun activities(fromDay: String, toDay: String): List<RideSummary> {
        val out = ArrayList<RideSummary>()
        for (page in 1..MAX_PAGES) {
            val answer = obj(getJson("$API/activities?page=$page&perPage=100&startDate=$fromDay")) ?: break
            out += list(answer["data"]).mapNotNull(::summary)
            if (page >= (num(answer["totalPages"])?.toInt() ?: 1)) break
        }
        return out
    }

    /** The list has the time a ride was finished and its length in ms; the ride's own file corrects both. */
    internal fun summary(a: kotlinx.serialization.json.JsonObject): RideSummary? {
        val id = str(a["id"]) ?: return null
        val end = str(a["createdAt"])?.let { runCatching { Instant.parse(it) }.getOrNull() }?.toEpochMilliseconds() ?: return null
        val length = (num(a["duration"]) ?: 0.0).toLong()
        return RideSummary(
            id = "hammerhead-$id",
            day = localDay(end - length, TimeZone.currentSystemDefault()),
            start = end - length,
            name = str(a["name"]) ?: "Ride",
            sport = "cycling",
            source = "hammerhead",
            hasFit = false,
            version = 1,
            duration = length / 1000.0,
            distance = num(a["distance"]),
        )
    }

    override suspend fun file(row: RideSummary): ActivityFiles.Download {
        val r = authorised("$API/activities/${row.id.removePrefix("hammerhead-")}/file", headers = mapOf(HttpHeaders.Accept to "*/*"))
        if (r.status in 300..399) {
            return ActivityFiles.Download(download(r.response.headers[HttpHeaders.Location] ?: throw failure(r)))
        }
        if (r.status !in 200..299) throw failure(r)
        return ActivityFiles.Download(r.bytes)
    }

    private companion object {
        const val AUTH = "https://api.hammerhead.io/v1/auth/oauth"
        const val API = "https://api.hammerhead.io/v1/api"
        const val MAX_PAGES = 30
    }
}
