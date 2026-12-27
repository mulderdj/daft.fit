package fit.daft.connectors

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.connectors.ConnectorsHttpAndRoomSuites.FakeSealer
import fit.daft.connectors.ConnectorsHttpAndRoomSuites.StubHttpEngine
import fit.daft.connectors.ConnectorsHttpAndRoomSuites.StubReply
import fit.daft.connectors.ConnectorsHttpAndRoomSuites.sampleFitBytes
import fit.daft.storage.db.DaftDatabase
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The brands signed in to in the browser: a real loopback sign-in, against stubbed brand servers. */
class BrandConnectorsTest {
    private data class Asked(val method: String, val url: String, val auth: String?, val body: String)

    private val rideStart = Instant.parse("2026-11-10T09:00:00Z").toEpochMilli()
    private val today = "2026-11-12"
    private var clock = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()

    private val db: DaftDatabase = Room.databaseBuilder<DaftDatabase>(name = Files.createTempDirectory("daft-brand-").resolve("s.db").toString())
        .setDriver(BundledSQLiteDriver()).build()
    private val store = DaftStore(db)
    private val slots = InMemoryVaultKeyValue()
    private val vault = ConnectorVault(slots, listOf(FakeSealer()))
    private val wellness = WellnessStore(store)
    private val asked = CopyOnWriteArrayList<Asked>()
    private var opened = ""

    @AfterTest
    fun close() = db.close()

    private fun client(reply: (Asked) -> StubReply?) = HttpClient(
        StubHttpEngine { req, body ->
            val a = Asked(req.method.value, req.url.toString(), req.headers[HttpHeaders.Authorization], body.orEmpty())
            asked += a
            reply(a) ?: StubReply(HttpStatusCode.NotFound)
        },
    ) { followRedirects = false }

    private fun ok(text: String, headers: Map<String, String> = emptyMap()) = StubReply(body = text.encodeToByteArray(), extraHeaders = headers)
    private fun file(bytes: ByteArray) = StubReply(body = bytes, contentType = "application/octet-stream")

    private fun params(s: String): Map<String, String> = s.split('&').filter { '=' in it }.associate {
        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private fun visit(url: String): Int =
        (URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection).run { connectTimeout = 2_000; responseCode.also { disconnect() } }

    /** The rider's browser: another site's guess is refused first, then the sign-in comes back. */
    private fun browser(answer: String = "code=the-code"): (String) -> Unit = { url ->
        opened = url
        val p = params(url.substringAfter('?'))
        thread {
            val back = p.getValue("redirect_uri").replace("localhost", "127.0.0.1")
            assertEquals(404, visit("$back?code=forged&state=wrong"))
            assertEquals(200, visit("$back?$answer&state=${p["state"]}"))
        }
    }

    private suspend fun ride(id: String) = assertNotNull(ActivityFiles(store).row(id), id)

    private val polarExercise = """{"id":"2AC312F","start_time":"2026-11-10T10:00:00","start_time_utc_offset":60,"duration":"PT1M0S",
        "distance":531.0,"heart_rate":{"average":145,"maximum":150},"sport":"CYCLING","detailed_sport_info":"ROAD_BIKING"}"""

    @Test
    fun polarSignsInAndBringsActivitiesFilesAndHealth() = runBlocking {
        val c = PolarConnector(client { a ->
            when {
                a.url == "https://polarremote.com/v2/oauth2/token" -> ok("""{"access_token":"polar-token-1","token_type":"bearer","expires_in":31535999,"x_user_id":1}""")
                a.url.endsWith("/v3/users") -> StubReply(HttpStatusCode.Conflict)
                a.url.endsWith("/v3/exercises") -> ok("[$polarExercise]")
                a.url.endsWith("/exercises/2AC312F/fit") -> file(sampleFitBytes(rideStart))
                a.url.endsWith("/users/sleep") -> ok("""{"nights":[{"date":"2026-11-11","light_sleep":14400,"deep_sleep":3600,"rem_sleep":5400,"unrecognized_sleep_stage":0,"sleep_score":81}]}""")
                a.url.endsWith("/users/nightly-recharge") -> ok("""{"recharges":[{"date":"2026-11-11","heart_rate_variability_avg":44,"breathing_rate_avg":14.1}]}""")
                a.url.endsWith("/users/physical-info") -> StubReply(HttpStatusCode.Forbidden)
                else -> null
            }
        }, vault, store, wellness, { clock }, sleep = {})
        assertEquals("disconnected", c.status().state)
        c.connect(" polar-client-id ", "polar-client-secret", browser())
        assertTrue(opened.startsWith("https://flow.polar.com/oauth2/authorization?"))
        val exchange = asked.first { "oauth2/token" in it.url }
        assertEquals("Basic " + Base64.getEncoder().encodeToString("polar-client-id:polar-client-secret".toByteArray()), exchange.auth)
        assertEquals("the-code", params(exchange.body)["code"])

        val r = c.sync("default", today)
        assertEquals(1, r.activities)
        assertEquals(1, r.healthDays)
        assertEquals(1, c.downloadMissingFiles(10).stored)
        val row = ride("polar-2AC312F")
        assertEquals(true, row.hasFit)
        assertEquals("polar", row.source)
        assertEquals("cycling" to "road", row.sport to row.subSport)
        val day = assertNotNull(wellness.getDay(day = "2026-11-11"))
        assertEquals(23400.0, day.sleepSeconds)
        assertEquals(44.0, day.hrv)
        assertEquals("active", c.status().state)
        // nothing of the sign-in is readable in what is stored
        val kept = slots.getItem("daftfit:connector:polar.v1").orEmpty()
        assertTrue(kept.isNotEmpty())
        for (secret in listOf("polar-token-1", "polar-client-secret", "polar-client-id")) assertFalse(secret in kept, secret)
    }

    @Test
    fun wahooRenewsItsTokenAndSendsNoneToTheFileStore() = runBlocking {
        var tokens = 0
        val c = WahooConnector(client { a ->
            when {
                a.url.endsWith("/oauth/token") -> { tokens += 1; ok("""{"access_token":"wahoo-token-$tokens","refresh_token":"wahoo-refresh-$tokens","expires_in":7200}""") }
                "/v1/workouts?" in a.url -> ok(
                    """{"total":3,"workouts":[
                    {"id":7,"starts":"2026-11-20T09:00:00.000Z","name":"Planned","workout_type_id":0,"workout_summary":null},
                    {"id":5,"starts":"2026-11-10T09:00:00.000Z","name":"Lunch ride","workout_type_id":15,"workout_summary":{"id":9,"distance_accum":"531.0","duration_active_accum":"59.0","heart_rate_avg":"145.0","power_avg":"0.0","time_zone":"Europe/Paris","file":{"url":"https://cdn.example.net/f/5.fit"}}},
                    {"id":4,"starts":"2024-01-01T09:00:00.000Z","name":"Old","workout_type_id":1,"workout_summary":{"id":8}}]}""",
                )
                a.url == "https://cdn.example.net/f/5.fit" -> StubReply(HttpStatusCode.Found, extraHeaders = mapOf(HttpHeaders.Location to "/g/5.fit"))
                a.url == "https://cdn.example.net/g/5.fit" -> file(sampleFitBytes(rideStart))
                else -> null
            }
        }, vault, store, wellness, { clock }, sleep = {})
        c.connect("wahoo-client-id", "", browser())
        val sent = params(opened.substringAfter('?'))
        val verifier = params(asked.single().body).getValue("code_verifier")
        assertEquals("S256", sent["code_challenge_method"])
        assertEquals(Pkce.challenge(verifier), sent["code_challenge"])
        clock += 3 * 3_600_000L
        assertEquals(1, c.sync("default", today).activities)
        val renewal = params(asked[1].body)
        assertEquals("refresh_token" to "wahoo-refresh-1", renewal["grant_type"] to renewal["refresh_token"])
        assertEquals(verifier, renewal["code_verifier"])
        assertEquals("Bearer wahoo-token-2", asked[2].auth)
        assertEquals(1, c.downloadMissingFiles(10).stored)
        assertTrue(asked.filter { "cdn.example.net" in it.url }.let { l -> l.size == 2 && l.all { it.auth == null } })
        assertEquals("Lunch ride", ride("wahoo-5").name)
        assertNull(ride("wahoo-5").avgPower?.takeIf { it == 0.0 })
        assertNull(ActivityFiles(store).row("wahoo-7"), "a planned workout is no activity")
    }

    @Test
    fun hammerheadStartsARideBeforeItsEndAndAsksToSignInAgainWhenRefused() = runBlocking {
        var refuse = false
        val c = HammerheadConnector(client { a ->
            when {
                a.url.endsWith("/oauth/token") -> if (refuse) StubReply(HttpStatusCode.BadRequest, """{"error":"invalid_grant"}""".encodeToByteArray())
                else ok("""{"access_token":"hh-token-1","refresh_token":"hh-refresh-1","expires_in":3600}""")
                "/activities?" in a.url -> ok("""{"totalPages":1,"currentPage":1,"data":[{"id":"1000.activity.ab","name":"Hills","createdAt":"2026-11-10T09:01:00Z","duration":60000,"distance":531}]}""")
                a.url.endsWith("/activities/1000.activity.ab/file") -> file(sampleFitBytes(rideStart))
                else -> null
            }
        }, vault, store, wellness, { clock }, sleep = {})
        c.connect("hh-client-id", "hh-client-secret", browser())
        c.sync("default", today)
        assertEquals(rideStart, ride("hammerhead-1000.activity.ab").start)
        assertEquals(true to null, c.fetchActivityFile("hammerhead-1000.activity.ab"))
        refuse = true
        clock += 2 * 3_600_000L
        val e = assertFailsWith<BrandError> { c.sync("default", today) }
        assertTrue(e.revoked)
        assertEquals("revoked", c.status().state)
        // the rider signs in again
        refuse = false
        c.connect("hh-client-id", "hh-client-secret", browser())
        assertEquals("active", c.status().state)
    }

    private val corosList = """Sport Records

1. Trail Run — 2026-10-06
   Location: Madison Run
   Start Coordinates: 41.318001, 2.094000
   Time Window: startTimestamp=1791273600 | endTimestamp=1791277461
   Duration: 1:04:21 | Distance: 11.01 km
   Average Pace: 5:10 /km | Avg HR: 151 bpm | Calories: 618 kcal
   LabelId: 480352098744041473 | SportType: 102

2. Road Bike — 2026-11-10
   Time Window: startTimestamp=${rideStart / 1000} | endTimestamp=${rideStart / 1000 + 59}
   Duration: 0:59 | Distance: 531 m
   Avg HR: 145 bpm
   LabelId: 480352098744041999 | SportType: 200
"""

    private fun mcp(id: Int, text: String, error: Boolean = false): String {
        val quoted = kotlinx.serialization.json.JsonPrimitive(text).toString()
        return """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":$quoted}],"isError":$error}}"""
    }

    @Test
    fun corosRegistersSignsInAndReadsReports() = runBlocking {
        var lostSession = true
        var limit = false
        val eu = "https://mcpeu.coros.com"
        val c = CorosConnector(client { a ->
            when {
                a.url == "https://mcp.coros.com/.well-known/oauth-protected-resource/mcp" -> ok("""{"resource":"$eu/mcp","authorization_servers":["$eu"]}""")
                a.url == "$eu/.well-known/oauth-authorization-server" ->
                    ok("""{"authorization_endpoint":"$eu/oauth2/authorize","token_endpoint":"$eu/oauth2/token","registration_endpoint":"$eu/connect/register"}""")
                a.url == "$eu/connect/register" -> StubReply(HttpStatusCode.Created, """{"client_id":"coros-client-1"}""".encodeToByteArray())
                a.url == "$eu/oauth2/token" -> ok("""{"access_token":"coros-token-1","refresh_token":"coros-refresh-1","expires_in":2592000}""")
                a.url != "$eu/mcp" -> if (a.url == "https://files.example.net/a.fit") file(sampleFitBytes(rideStart)) else null
                "\"initialize\"" in a.body -> ok("""{"jsonrpc":"2.0","id":1,"result":{}}""", mapOf("Mcp-Session-Id" to "s1"))
                "notifications/initialized" in a.body -> StubReply(HttpStatusCode.Accepted)
                "querySportRecords" in a.body && lostSession -> { lostSession = false; null }
                "querySportRecords" in a.body && "20261112" in a.body ->
                    StubReply(body = "event: message\ndata: ${mcp(3, corosList)}\n\n".encodeToByteArray(), contentType = "text/event-stream")
                "querySportRecords" in a.body -> ok(mcp(3, "No sport records found for this period."))
                "queryDailyHealthData" in a.body -> ok(mcp(4, "Daily Health Data — Last 28 days | Resting HR: 44 bpm\n\n--- 20261110 ---\nSteps: 5,266 | Calories: 300 kcal\nResting Heart Rate: 48 bpm\nMain Sleep (asleep): 8h 34min\nSleep Score: 81\n"))
                "querySleepHrv" in a.body -> ok(mcp(5, "2026-11-10:\n  HRV Avg: 62 ms — Normal\n  Normal Range: 38 - 50 ms\n  Baseline: 45 ms\n\nSleep HRV Time Series\n2026-11-10:\n  HRV Avg: 99 ms\n"))
                "queryActivityFitFileDownloadUrls" in a.body ->
                    if (limit) ok(mcp(6, "Daily download limit reached (50 per 24 h)", error = true)) else ok(mcp(6, "FIT file: https://files.example.net/a.fit (valid 10 min)"))
                else -> null
            }
        }, vault, store, wellness, { clock }, pause = {})
        c.connect("", "", browser())
        assertTrue(opened.startsWith("$eu/oauth2/authorize?"))
        assertEquals("$eu/mcp", params(opened.substringAfter('?'))["resource"])
        val r = c.sync("default", today)
        assertEquals(2, r.activities)
        val run = ride("coros-480352098744041473-102")
        assertEquals(listOf("Madison Run", "run", "trail", 3861.0, 11010.0), listOf(run.name, run.sport, run.subSport, run.duration, run.distance))
        val day = assertNotNull(wellness.getDay(day = "2026-11-10"))
        assertEquals(listOf(62.0, 38.0, 50.0, 48.0, 30840.0, 81.0, 5266.0), listOf(day.hrv, day.hrvBaselineLow, day.hrvBaselineHigh, day.rhr, day.sleepSeconds, day.sleepScore, day.steps))
        assertEquals(true to null, c.fetchActivityFile("coros-480352098744041999-200"))
        // the day's files are used up: it stops at once and waits
        limit = true
        val before = asked.size
        assertEquals(1, c.downloadMissingFiles(10).missing)
        assertEquals(before + 1, asked.size)
        assertEquals("rate-limited", c.status().state)
        assertTrue(asked.none { it.auth != null && "coros.com" !in it.url })
    }

    @Test
    fun corosReportsThatChangedAreNotNoActivities() {
        assertNull(CorosReports.activities("Your workouts: run on Monday"))
        assertEquals(emptyList(), CorosReports.activities("No sport records found in this period"))
        assertFalse(CorosReports.isLimit(corosList))
        assertTrue(CorosReports.isLimit("You have exceeded the daily quota."))
    }

    @Test
    fun aRefusedOrCancelledSignInConnectsNothing() = runBlocking {
        val c = WahooConnector(client { null }, vault, store, wellness, { clock }, sleep = {})
        val e = assertFailsWith<BrandError> { c.connect("wahoo-client-id", "", browser("error=access_denied")) }
        assertEquals("The sign-in was not allowed.", e.message)
        assertEquals("disconnected", c.status().state)
        assertTrue(asked.isEmpty())
        // the address is free again
        LoopbackSignIn().close()
    }

    @Test
    fun healthReadingsBecomeDaysWithoutMixingApps() {
        val h = 3_600_000L
        val d = Instant.parse("2026-11-10T00:00:00Z").toEpochMilli()
        val days = HealthReadings(
            nights = listOf(
                HealthReadings.Night(d - 2 * h, d + 6 * h, 27_000.0, "a", deep = 5_400.0, rem = 7_200.0, light = 14_400.0),
                HealthReadings.Night(d - 1 * h, d + 5 * h, 21_000.0, "b"),
                HealthReadings.Night(d + 13 * h, d + 14 * h, 3_600.0, "a"),
            ),
            hrv = listOf(
                HealthReadings.Reading(d + 1 * h, 40.0, "a"), HealthReadings.Reading(d + 2 * h, 50.0, "a"),
                HealthReadings.Reading(d + 3 * h, 90.0, "b"), HealthReadings.Reading(d + 12 * h, 10.0, "a"),
            ),
            weight = listOf(HealthReadings.Reading(d + 7 * h, 70.5), HealthReadings.Reading(d + 20 * h, 71.0)),
            bodyFat = listOf(HealthReadings.Reading(d - 5 * h, 18.5)),
            skinTemp = listOf(HealthReadings.Reading(d + 6 * h, -0.2)),
        ).days { Instant.ofEpochMilli(it).toString().take(10) }
        assertEquals(listOf("2026-11-09", "2026-11-10"), days.map { it.day })
        assertEquals(18.5, days[0].bodyFat)
        assertEquals(listOf(5_400.0, 7_200.0, 14_400.0, -0.2), days[1].let { listOf(it.sleepDeep, it.sleepRem, it.sleepLight, it.skinTempDelta) })
        assertEquals(listOf(27_000.0, 45.0, 71.0), days[1].let { listOf(it.sleepSeconds, it.hrv, it.weight) })
    }

    @Test
    fun healthConnectIsASwitchThatSyncs() = runBlocking {
        var given = setOf("READ_SLEEP")
        val asked = mutableListOf<String>()
        val source = object : HealthSource {
            var allowed = false
            override suspend fun access() = if (allowed) HealthAccess.ALLOWED else HealthAccess.NOT_ALLOWED
            override suspend fun ask(): Boolean = allowed
            override suspend fun allowed() = given
            override suspend fun read(fromDay: String, toDay: String, bodyFromDay: String): HealthReadings {
                asked += bodyFromDay
                val old = Instant.parse("2026-03-01T07:00:00Z").toEpochMilli()
                return HealthReadings(
                    nights = listOf(HealthReadings.Night(old - 3_600_000, old, 3_600.0)),
                    weight = if ("READ_WEIGHT" !in given) emptyList() else listOf(HealthReadings.Reading(old, 72.0), HealthReadings.Reading(rideStart, 70.0)),
                )
            }
            override suspend fun workouts(fromDay: String, toDay: String) =
                if ("2026-11-10" !in fromDay..toDay) emptyList()
                else listOf(HealthReadings.Workout("w1", rideStart, rideStart + 1_800_000, "RUNNING_TREADMILL", avgHr = 140.0, distance = 5_000.0))
        }
        val c = HealthConnector(source, vault, store, wellness, { clock })
        assertFailsWith<BrandError> { c.connect() }
        assertFalse(c.status().connected)
        source.allowed = true
        c.connect()
        assertEquals(1 to WeightRead(null, "2025-11-12", false), c.sync("default", today).let { it.activities to it.weight })
        c.sync("default", today)
        // weight allowed later: its whole year comes, but not a night of a day that wasn't read in full
        given = setOf("READ_SLEEP", "READ_WEIGHT")
        assertEquals(WeightRead(70.0, "2025-11-12", true), c.sync("default", today).weight)
        assertEquals(72.0 to null, wellness.getDay(day = "2026-03-01").let { it?.weight to it?.sleepSeconds })
        c.sync("default", today)
        assertEquals(listOf("2025-11-12", "2026-08-14", "2025-11-12", "2026-10-13"), asked)
        val run = ride("healthconnect-w1")
        assertEquals(listOf("run", "treadmill", 1800.0, 140.0, "none"), listOf(run.sport, run.subSport, run.duration, run.avgHr, run.fitStatus))
        assertTrue(c.status().connected)
        assertEquals(70.0, wellness.getDay(day = "2026-11-10")?.weight)
        c.disconnect()
        assertFalse(c.status().connected)
        // a day the watch itself measured wins
        wellness.upsertDay(day = today, source = "garmin", metrics = fit.daft.training.model.WellnessDay(day = today, spo2 = 97.0), now = 1L)
        wellness.upsertDay(day = today, source = "healthconnect", metrics = fit.daft.training.model.WellnessDay(day = today, spo2 = 90.0), now = 2L)
        assertEquals(97.0, wellness.getDay(day = today)?.spo2)
    }
}
