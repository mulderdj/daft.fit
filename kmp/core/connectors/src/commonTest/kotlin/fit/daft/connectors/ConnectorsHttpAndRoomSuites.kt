package fit.daft.connectors

import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitCrc
import fit.daft.fit.FitLapInput
import fit.daft.fit.LocalActivity
import fit.daft.storage.db.DaftDatabase
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.PlatformSealer
import fit.daft.training.fit.FileSummary
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.training.model.WellnessDay
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalAPI::class, ExperimentalEncodingApi::class)
object ConnectorsHttpAndRoomSuites {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    internal class FakeSealer : PlatformSealer {
        override val kind: String = "test-sealer"
        override suspend fun isAvailable(): Boolean = true
        override suspend fun seal(data: String): String {
            val xor = data.encodeToByteArray().map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            return Base64.encode(xor)
        }
        override suspend fun open(ciphertext: String): String {
            val raw = Base64.decode(ciphertext)
            return raw.map { (it.toInt() xor 0x5A).toByte() }.toByteArray().decodeToString()
        }
    }

    internal data class StubReply(
        val status: HttpStatusCode = HttpStatusCode.OK,
        val body: ByteArray = ByteArray(0),
        val contentType: String = ContentType.Application.Json.toString(),
        val extraHeaders: Map<String, String> = emptyMap(),
    )

    internal class StubHttpEngine(
        private val handler: suspend (HttpRequestData, String?) -> StubReply,
    ) : HttpClientEngineBase("stub") {
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            val bodyText = when (val c = data.body) {
                is OutgoingContent.ByteArrayContent -> c.bytes().decodeToString()
                else -> null
            }
            val reply = handler(data, bodyText)
            val hdrs = Headers.build {
                append(HttpHeaders.ContentType, reply.contentType)
                for ((k, v) in reply.extraHeaders) append(k, v)
            }
            return HttpResponseData(
                statusCode = reply.status,
                requestTime = GMTDate(),
                headers = hdrs,
                version = HttpProtocolVersion.HTTP_1_1,
                body = ByteReadChannel(reply.body),
                callContext = callContext(),
            )
        }
    }

    internal fun sampleFitBytes(startMs: Long): ByteArray {
        val records = (0 until 60).map { i ->
            FitActivityItem.Record(
                timestamp = startMs + i * 1000L,
                power = 220.0 + (i % 5),
                heartRate = 145.0,
                cadence = 90.0,
                speed = 9.0,
                distance = i * 9.0,
            )
        }
        return LocalActivity.encode(
            FitActivityInput(
                records = records,
                laps = listOf(FitLapInput(startTime = startMs, timestamp = startMs + 59_000L, lapTrigger = "manual")),
                ftp = 250.0,
                sport = "cycling",
            ),
        )
    }

    private fun makeJwt(expSec: Long): String {
        val hdr = Base64.UrlSafe.encode("""{"alg":"none"}""".encodeToByteArray()).trimEnd('=')
        val pay = Base64.UrlSafe.encode("""{"exp":$expSec}""".encodeToByteArray()).trimEnd('=')
        return "$hdr.$pay.sig"
    }

    fun runGarminSyncAndSecretIsolation(
        openDb: () -> DaftDatabase,
        wrapFitPayload: (ByteArray) -> ByteArray = { it },
    ) = runTest {
        val db = openDb()
        val store = DaftStore(db)
        try {
            val kv = InMemoryVaultKeyValue()
            val vault = ConnectorVault(kv, listOf(FakeSealer()))
            val wellnessStore = WellnessStore(store)
            val nowMs = 1_750_000_000_000L
            val jwt = makeJwt(nowMs / 1000L + 7200L)
            val fitBytes = sampleFitBytes(nowMs - 3600_000L)
            val downloadPayload = wrapFitPayload(fitBytes)
            assertTrue(FitCrc.checkIntegrity(fitBytes))

            val apiKey = "garmin_super_secret_personal_api_key_999"
            // Mark garmin-222 as ignored so it must NOT be re-imported
            store.put(DaftStore.STORE_IGNORED_EXTERNAL_IDS, buildJsonObject { put("id", "garmin-222") })

            var activityCalls = 0
            val sleeps = mutableListOf<Long>()
            val engine = StubHttpEngine { req, _ ->
                val path = req.url.encodedPath
                when {
                    path.endsWith(GarminMappers.TOKEN_PATH) -> {
                        assertEquals("ApiKey $apiKey", req.headers[HttpHeaders.Authorization])
                        StubReply(body = """{"access_token":"$jwt"}""".encodeToByteArray())
                    }
                    path.startsWith("/activitylist-service/") -> {
                        activityCalls += 1
                        if (activityCalls == 1) {
                            // First attempt hits 429 with Retry-After delta-seconds
                            StubReply(
                                status = HttpStatusCode.TooManyRequests,
                                extraHeaders = mapOf(HttpHeaders.RetryAfter to "2"),
                            )
                        } else {
                            StubReply(
                                body = """[
                                  {"activityId":111,"activityName":"Morning Spin","startTimeLocal":"2026-06-10T08:00:00","startTimeGMT":"2026-06-10T06:00:00","activityType":{"typeKey":"road_biking"},"duration":60,"distance":540,"avgPower":220,"normPower":225,"averageHR":145,"trainingStressScore":15},
                                  {"activityId":222,"activityName":"Deleted Ride","startTimeLocal":"2026-06-10T10:00:00","activityType":{"typeKey":"road_biking"},"duration":60}
                                ]""".encodeToByteArray(),
                            )
                        }
                    }
                    path.startsWith("/download-service/files/activity/111") ->
                        StubReply(body = downloadPayload, contentType = "application/octet-stream")
                    path.startsWith("/hrv-service/") ->
                        StubReply(body = """{"hrvSummaries":[{"calendarDate":"2026-06-10","lastNightAvg":68}]}""".encodeToByteArray())
                    path.startsWith("/usersummary-service/v2/") ->
                        StubReply(body = """[{"calendarDate":"2026-06-10","restingHeartRate":49}]""".encodeToByteArray())
                    else -> StubReply(body = "[]".encodeToByteArray())
                }
            }

            val connector = GarminConnector(
                httpClient = HttpClient(engine),
                vault = vault,
                store = store,
                wellnessStore = wellnessStore,
                now = { nowMs },
                sleep = { sleeps += it },
            )

            val st = connector.connect(apiKey, expiresOn = "2026-12-31")
            assertEquals("active", st.state)
            assertTrue(st.connected)

            val res = connector.sync(fromDay = "2026-06-10", toDay = "2026-06-10", ftp = 250.0, weight = 70.0)
            assertEquals(1, res.activitiesImported)
            assertEquals(1, res.activitiesSkipped)
            assertEquals(1, res.fitFilesImported)
            assertEquals(1, res.wellnessDaysSaved)
            assertEquals(listOf(2000L), sleeps)

            // garmin-111 imported & decoded from FIT; garmin-222 suppressed
            assertNotNull(store.get(DaftStore.STORE_EXTERNAL_RIDES, "garmin-111"))
            assertNull(store.get(DaftStore.STORE_EXTERNAL_RIDES, "garmin-222"))
            assertNotNull(store.getActivityFitBlob("garmin-111"))

            // Wellness saved with garmin source
            val w = wellnessStore.getDay("default", "2026-06-10")
            assertNotNull(w)
            assertEquals(68.0, w.hrv)
            assertEquals(49.0, w.rhr)
            assertEquals("garmin", w.fieldSources["hrv"])

            // Zero plaintext credentials leaked into Room kv_store or vault storage
            val kvDump = store.kvAll().entries.joinToString("\n") { "${it.key}=${it.value}" }
            assertFalse(kvDump.contains(apiKey), "Plaintext Garmin apiKey leaked into Room kv_store")
            assertFalse(kvDump.contains(jwt), "Plaintext Garmin JWT leaked into Room kv_store")
            val rawVault = kv.getItem("daftfit:connector:garmin.v1").orEmpty()
            assertFalse(rawVault.contains(apiKey), "Plaintext Garmin apiKey leaked into vault storage")
            assertFalse(rawVault.contains(jwt), "Plaintext Garmin JWT leaked into vault storage")
        } finally {
            store.close()
        }
    }

    /**
     * .fit downloads are paced (250 ms apart), capped per sync, and stop after 3 misses in a row;
     * an activity left without its file gets it when the rider opens it (fetchActivityFile).
     */
    fun runGarminFilePacing(openDb: () -> DaftDatabase) = runTest {
        val store = DaftStore(openDb())
        try {
            val vault = ConnectorVault(InMemoryVaultKeyValue(), listOf(FakeSealer()))
            val nowMs = 1_750_000_000_000L
            val jwt = makeJwt(nowMs / 1000L + 7200L)
            val payload = sampleFitBytes(nowMs - 3600_000L)
            var serve = false
            val downloads = mutableListOf<String>()
            val sleeps = mutableListOf<Long>()
            val list = (1..5).joinToString(",", "[", "]") {
                """{"activityId":$it,"activityName":"Ride $it","startTimeLocal":"2026-06-1${it}T08:00:00","activityType":{"typeKey":"road_biking"},"duration":60}"""
            }
            val engine = StubHttpEngine { req, _ ->
                val path = req.url.encodedPath
                when {
                    path.endsWith(GarminMappers.TOKEN_PATH) -> StubReply(body = """{"access_token":"$jwt"}""".encodeToByteArray())
                    path.startsWith("/activitylist-service/") -> StubReply(body = list.encodeToByteArray())
                    path.startsWith("/download-service/files/activity/") -> {
                        downloads += path.substringAfterLast('/')
                        if (serve) StubReply(body = payload, contentType = "application/octet-stream") else StubReply(status = HttpStatusCode.InternalServerError)
                    }
                    else -> StubReply(body = "[]".encodeToByteArray())
                }
            }
            val connector = GarminConnector(HttpClient(engine), vault, store, WellnessStore(store), now = { nowMs }, sleep = { sleeps += it })
            connector.connect("garmin_personal_api_key_123", expiresOn = null)

            val missed = connector.sync(fromDay = "2026-06-11", toDay = "2026-06-15", includeWellness = false)
            assertEquals(5, missed.activitiesImported)
            assertEquals(3, downloads.size, "3 misses in a row stop the .fit downloads")
            assertEquals(listOf(250L, 250L), sleeps)
            assertEquals(3, missed.fitFilesMissing)
            assertEquals("Garmin sent no file (HTTP 500)", missed.fitProblem)

            downloads.clear()
            serve = true
            val capped = connector.sync(fromDay = "2026-06-11", toDay = "2026-06-15", includeWellness = false, maxFitFiles = 2)
            assertEquals(2, downloads.size)
            assertEquals(2, capped.fitFilesImported)

            // Opened later: the file comes then, and the summary now says it has one.
            val left = (1..5).map { "garmin-$it" }.first { store.getActivityFitBlob(it) == null }
            val (stored, problem) = connector.fetchActivityFile(left)
            assertTrue(stored, problem.toString())
            assertNotNull(store.getActivityFitBlob(left))
            assertTrue(store.get(DaftStore.STORE_EXTERNAL_RIDES, left).toString().contains("\"hasFit\":true"))
        } finally {
            store.close()
        }
    }

    /** Files come for every activity that misses one, however old; one Garmin has no file for is asked for once. */
    fun runGarminFilesForOldActivities(openDb: () -> DaftDatabase) = runTest {
        val store = DaftStore(openDb())
        try {
            val vault = ConnectorVault(InMemoryVaultKeyValue(), listOf(FakeSealer()))
            val nowMs = 1_750_000_000_000L
            val jwt = makeJwt(nowMs / 1000L + 7200L)
            val start = nowMs - 400L * 86_400_000L
            val payload = sampleFitBytes(start)
            val downloads = mutableListOf<String>()
            val engine = StubHttpEngine { req, _ ->
                val path = req.url.encodedPath
                when {
                    path.endsWith(GarminMappers.TOKEN_PATH) -> StubReply(body = """{"access_token":"$jwt"}""".encodeToByteArray())
                    path.startsWith("/download-service/files/activity/") -> {
                        downloads += path.substringAfterLast('/')
                        if (path.endsWith("/71")) StubReply(body = payload, contentType = "application/octet-stream") else StubReply(status = HttpStatusCode.NotFound)
                    }
                    else -> StubReply(body = "[]".encodeToByteArray())
                }
            }
            val files = ActivityFiles(store)
            files.save(RideSummary(id = "garmin-71", day = "2024-05-11", start = start, source = "garmin", sport = "cycling", duration = 60.0))
            files.save(RideSummary(id = "garmin-72", day = "2024-05-09", start = start - 2 * 86_400_000L, source = "garmin", sport = "cycling", duration = 60.0))
            val connector = GarminConnector(HttpClient(engine), vault, store, WellnessStore(store), now = { nowMs }, sleep = { })
            connector.connect("garmin_personal_api_key_123", expiresOn = null)

            val got = connector.downloadMissingFiles(max = Int.MAX_VALUE, ftp = 250.0, weight = 72.0)
            assertEquals(listOf("71", "72"), downloads)
            assertEquals(1, got.stored)
            val row = assertNotNull(files.row("garmin-71"))
            assertTrue(row.best.isNotEmpty() && row.zoneSeconds.sum() > 0.0 && row.hasFit == true)
            assertEquals("none", files.row("garmin-72")?.fitStatus)

            connector.downloadMissingFiles(max = Int.MAX_VALUE, ftp = 250.0, weight = 72.0)
            assertEquals(2, downloads.size, "nothing is asked for twice")

            // another FTP: read again from the file already here
            assertEquals(1, files.recalc({ FileSummary.Profile(ftp = 300.0, weight = 72.0) }, pauseMs = 0L))
            assertEquals(300.0, files.row("garmin-71")?.ftp)
        } finally {
            store.close()
        }
    }

    /** Get history: activities back to the chosen day at once, health a few 28-day windows per sync, pausing between. */
    fun runGarminHistoryBackfill(openDb: () -> DaftDatabase) = runTest {
        val store = DaftStore(openDb())
        try {
            val vault = ConnectorVault(InMemoryVaultKeyValue(), listOf(FakeSealer()))
            val nowMs = 1_750_000_000_000L
            val jwt = makeJwt(nowMs / 1000L + 7200L)
            val activityRanges = mutableListOf<String>()
            val healthRanges = mutableListOf<String>()
            val sleeps = mutableListOf<Long>()
            val engine = StubHttpEngine { req, _ ->
                val path = req.url.encodedPath
                when {
                    path.endsWith(GarminMappers.TOKEN_PATH) -> StubReply(body = """{"access_token":"$jwt"}""".encodeToByteArray())
                    path.startsWith("/activitylist-service/") -> {
                        activityRanges += "${req.url.parameters["startDate"]}..${req.url.parameters["endDate"]}"
                        StubReply(body = "[]".encodeToByteArray())
                    }
                    path.startsWith("/usersummary-service/v2/") -> {
                        healthRanges += "${req.url.parameters["startDate"]}..${req.url.parameters["endDate"]}"
                        StubReply(body = "[]".encodeToByteArray())
                    }
                    else -> StubReply(body = "[]".encodeToByteArray())
                }
            }
            val connector = GarminConnector(HttpClient(engine), vault, store, WellnessStore(store), now = { nowMs }, sleep = { sleeps += it })
            connector.connect("garmin_personal_api_key_123", expiresOn = null)
            connector.noteSyncedFrom("2026-06-01")
            connector.setHistory("3m", today = "2026-06-15")
            assertEquals("2026-03-16", connector.history("2026-06-01").from)

            connector.backfillHistory("default", defaultOldest = "2026-06-01", manual = false)
            assertEquals(listOf("2026-03-16..2026-06-01"), activityRanges)
            assertEquals(listOf("2026-05-04..2026-05-31", "2026-04-06..2026-05-03", "2026-03-16..2026-04-05"), healthRanges)
            assertEquals(listOf(1500L, 1500L), sleeps)
            val h = connector.history("2026-06-01")
            assertTrue(h.done)
            assertEquals("2026-03-16", h.healthOldest)
            assertEquals("2026-03-16", h.activitiesOldest)

            // Done: the next sync asks Garmin for nothing older.
            connector.backfillHistory("default", defaultOldest = "2026-06-01", manual = false)
            assertEquals(1, activityRanges.size)
            assertEquals(3, healthRanges.size)
        } finally {
            store.close()
        }
    }

    /** intervals.icu activity files: the original upload first, else its .fit; none asked for Strava copies. */
    fun runIntervalsActivityFiles(openDb: () -> DaftDatabase) = runTest {
        val db = openDb()
        val store = DaftStore(db)
        try {
            val vault = ConnectorVault(InMemoryVaultKeyValue(), listOf(FakeSealer()))
            val nowMs = 1_750_000_000_000L
            val fit = sampleFitBytes(nowMs - 3600_000L)
            val asked = mutableListOf<String>()
            val engine = StubHttpEngine { req, _ ->
                val path = req.url.encodedPath
                when {
                    path.endsWith("/activities") -> StubReply(
                        body = """[
                          {"id":"a1","type":"Ride","name":"Upload","start_date_local":"2025-06-14T08:00:00","moving_time":60,"icu_average_watts":220},
                          {"id":"a2","type":"Ride","name":"Made","start_date_local":"2025-06-14T10:00:00","moving_time":60,"icu_average_watts":220},
                          {"id":"a3","type":"Ride","name":"Strava","source":"STRAVA","start_date_local":"2025-06-14T12:00:00","moving_time":60,"icu_average_watts":220}
                        ]""".encodeToByteArray(),
                    )
                    path.contains("/activity/") && (path.endsWith("/file") || path.endsWith("/fit-file")) -> {
                        asked += path.substringAfter("/activity/")
                        when (path.substringAfter("/activity/")) {
                            "a1/file" -> StubReply(body = fit)
                            "a2/fit-file" -> StubReply(body = fit)
                            else -> StubReply(status = HttpStatusCode.NotFound)
                        }
                    }
                    else -> StubReply(body = "[]".encodeToByteArray())
                }
            }
            val connector = IntervalsConnector(HttpClient(engine), vault, store, WellnessStore(store), now = { nowMs }, sleep = { })
            connector.connect("icu_secret_key_for_testing_123456", athleteId = "i1")
            val res = connector.sync(oldestDay = "2025-06-10", newestDay = "2025-06-15", syncPlan = false, ftp = 250.0)
            assertEquals(3, res.activitiesImported)
            assertEquals(2, res.fitFilesImported)
            assertEquals(0, res.fitFilesMissing)
            assertEquals(listOf("a2/file", "a2/fit-file", "a1/file"), asked)
            assertTrue(store.getActivityFitBlob("icu-a1")?.isNotEmpty() == true)
            assertTrue(store.getActivityFitBlob("icu-a2")?.isNotEmpty() == true)
            assertNull(store.getActivityFitBlob("icu-a3"))
            assertEquals("true", store.get(DaftStore.STORE_EXTERNAL_RIDES, "icu-a1")?.get("hasFit")?.jsonPrimitive?.contentOrNull)

            // Opened later with no file anywhere: one answer with the reason.
            val (stored, problem) = connector.fetchActivityFile("icu-a3", ftp = 250.0)
            assertFalse(stored)
            assertEquals("intervals.icu has no .fit for this activity", problem)
        } finally {
            store.close()
        }
    }

    fun runIntervalsTwoWayPlanAndRetryAfterHttpDate(openDb: () -> DaftDatabase) = runTest {
        val db = openDb()
        val store = DaftStore(db)
        try {
            val kv = InMemoryVaultKeyValue()
            val vault = ConnectorVault(kv, listOf(FakeSealer()))
            val wellnessStore = WellnessStore(store)
            val nowMs = RetryAfterBackoff.parseHttpDateMs("Sun, 15 Jun 2025 12:26:40 GMT")!!
            val apiKey = "icu_secret_key_for_testing_123456"

            // Local plan entries:
            // 1. A local workout to push up
            val localNew = PlanEntry(
                id = "loc-1",
                day = "2025-06-18",
                origin = "daftfit",
                workout = SimpleWorkout(
                    id = "w1",
                    meta = SimpleWorkoutMeta(name = "Sweet Spot"),
                    intervals = listOf(SimpleWorkoutInterval(duration = 600.0, steps = listOf(SimpleWorkoutStep(duration = 600.0, power = 0.88)))),
                ),
                updatedAt = nowMs - 1000L,
            )
            store.put(DaftStore.STORE_PLAN, json.encodeToJsonElement(PlanEntry.serializer(), localNew).jsonObject)

            // 2. A ridden workout that intervals.icu tries to change — must NOT be overwritten
            val ridden = buildJsonObject {
                put("id", "loc-ridden")
                put("day", "2025-06-16")
                put("origin", "daftfit")
                put("rideId", "ride-99")
                put("intervalsEventId", "500")
                put("intervalsUpdated", "2025-06-14T10:00:00Z")
                put("intervalsSyncedAt", nowMs - 5000L)
                put("updatedAt", nowMs - 5000L)
                put("deleted", false)
                put("dirty", false)
            }
            store.put(DaftStore.STORE_PLAN, ridden)

            // 3. A season goal event — stays strictly local
            val goal = buildJsonObject {
                put("id", "goal-1")
                put("day", "2025-06-25")
                put("kind", "event")
                put("origin", "daftfit")
                put("event", buildJsonObject { put("name", "A Race"); put("priority", "A") })
            }
            store.put(DaftStore.STORE_PLAN, goal)

            store.put(DaftStore.STORE_IGNORED_EXTERNAL_IDS, buildJsonObject { put("id", "icu-ignore1") })

            var actAttempts = 0
            val sleeps = mutableListOf<Long>()
            val pushedBodies = mutableListOf<String>()

            // HTTP-date 4 seconds ahead of nowMs
            val retryDate = "Sun, 15 Jun 2025 12:26:44 GMT"
            val expectedWait = RetryAfterBackoff.parseRetryAfterMs(retryDate, nowMs)
            assertEquals(4000L, expectedWait)

            val engine = StubHttpEngine { req, bodyText ->
                val path = req.url.encodedPath
                assertTrue(req.headers[HttpHeaders.Authorization]?.startsWith("Basic ") == true)
                when {
                    req.method.value == "GET" && path.endsWith("/activities") -> {
                        actAttempts += 1
                        if (actAttempts == 1) {
                            StubReply(
                                status = HttpStatusCode.ServiceUnavailable,
                                extraHeaders = mapOf(HttpHeaders.RetryAfter to retryDate),
                            )
                        } else {
                            StubReply(
                                body = """[
                                  {"id":"ok1","type":"Ride","name":"Tempo","start_date_local":"2025-06-14T08:00:00","start_date":"2025-06-14T06:00:00Z","moving_time":3600,"icu_training_load":65,"icu_average_watts":210,"icu_weighted_avg_watts":220},
                                  {"id":"ignore1","type":"Ride","name":"Ignored","start_date_local":"2025-06-14T10:00:00","moving_time":1800},
                                  {"id":"stub1","type":"Ride","name":"Stub","start_date_local":"2025-06-14T12:00:00"}
                                ]""".encodeToByteArray(),
                            )
                        }
                    }
                    path.endsWith("/power-curve") ->
                        StubReply(body = """{"secs":[5,300],"watts":[850,310]}""".encodeToByteArray())
                    req.method.value == "GET" && path.endsWith("/wellness") ->
                        StubReply(body = """[{"id":"2025-06-14","hrv":55,"restingHR":52,"sleepSecs":25200}]""".encodeToByteArray())
                    req.method.value == "GET" && path.endsWith("/events") ->
                        StubReply(
                            body = """[
                              {"id":500,"name":"Remote Change","start_date_local":"2025-06-16T00:00:00","updated":"2025-06-15T12:00:00Z"},
                              {"id":600,"name":"Coach Threshold","start_date_local":"2025-06-19T00:00:00","updated":"2025-06-15T10:00:00Z","file_contents":"<workout_file><name>Coach Threshold</name><workout><SteadyState Duration=\"300\" Power=\"1.0\"/></workout></workout_file>"}
                            ]""".encodeToByteArray(),
                        )
                    req.method.value == "POST" && path.endsWith("/events") -> {
                        bodyText?.let { pushedBodies += it }
                        StubReply(body = """{"id":777,"external_id":"daftfit:loc-1","updated":"2025-06-15T12:26:40Z"}""".encodeToByteArray())
                    }
                    else -> StubReply(body = "[]".encodeToByteArray())
                }
            }

            val connector = IntervalsConnector(
                httpClient = HttpClient(engine),
                vault = vault,
                store = store,
                wellnessStore = wellnessStore,
                now = { nowMs },
                sleep = { sleeps += it },
            )
            connector.connect(apiKey, athleteId = "i12345")

            val res = connector.sync(oldestDay = "2025-06-10", newestDay = "2025-06-15", syncPlan = true)
            assertEquals(1, res.activitiesImported)
            assertEquals(1, res.activitiesIgnored)
            assertEquals(1, res.stubsSkipped)
            assertEquals(1, res.wellnessDaysSaved)
            assertEquals(1, res.plan.pulled)
            assertEquals(1, res.plan.pushed)
            assertEquals(1, res.plan.conflicts) // ridden day protected!
            assertEquals(listOf(4000L), sleeps)

            // Ridden entry preserved untouched
            val riddenAfter = store.get(DaftStore.STORE_PLAN, "loc-ridden")!!
            assertEquals("ride-99", riddenAfter["rideId"]?.jsonPrimitive?.contentOrNull)
            // Goal event never pushed
            assertEquals(1, pushedBodies.size)
            assertTrue(pushedBodies.first().contains("daftfit:loc-1"))
            assertFalse(pushedBodies.first().contains("goal-1"))
            // Pulled remote workout exists
            assertNotNull(store.get(DaftStore.STORE_PLAN, "icu-ev-600"))
            // Zero plaintext secret leaks
            assertFalse(kv.getItem("daftfit:connector:intervals.v1").orEmpty().contains(apiKey))
            assertFalse(store.kvAll().values.any { it.contains(apiKey) })
        } finally {
            store.close()
        }
    }

    fun runWellnessPrecedenceInRoom(openDb: () -> DaftDatabase) = runTest {
        val db = openDb()
        val store = DaftStore(db)
        try {
            val wellness = WellnessStore(store)
            val day = "2026-07-01"

            // 1. intervals (rank 1) sets HRV + RHR + sleep
            wellness.upsertDay(
                day = day,
                source = "intervals",
                metrics = WellnessDay(day = day, hrv = 50.0, rhr = 54.0, sleepSeconds = 25000.0),
                now = 100L,
            )
            // 2. garmin (rank 2) overrides HRV + RHR, adds bodyBattery, keeps sleep? (sleep missing in garmin)
            wellness.upsertDay(
                day = day,
                source = "garmin",
                metrics = WellnessDay(day = day, hrv = 62.0, rhr = 50.0, bodyBattery = 88.0),
                now = 200L,
            )
            // 3. manual (rank 3) overrides HRV only
            wellness.upsertDay(
                day = day,
                source = "manual",
                metrics = WellnessDay(day = day, hrv = 70.0),
                now = 300L,
            )
            // 4. Lower-rank garmin/intervals must NOT clobber manual HRV or garmin RHR,
            //    but intervals MAY fill previously missing weight.
            wellness.upsertDay(
                day = day,
                source = "garmin",
                metrics = WellnessDay(day = day, hrv = 40.0, rhr = 48.0),
                now = 400L,
            )
            wellness.upsertDay(
                day = day,
                source = "intervals",
                metrics = WellnessDay(day = day, hrv = 30.0, rhr = 60.0, weight = 71.5),
                now = 500L,
            )

            val final = wellness.getDay("default", day)!!
            assertEquals(70.0, final.hrv)
            assertEquals("manual", final.fieldSources["hrv"])
            assertEquals(48.0, final.rhr)
            assertEquals("garmin", final.fieldSources["rhr"])
            assertEquals(25000.0, final.sleepSeconds)
            assertEquals("intervals", final.fieldSources["sleepSeconds"])
            assertEquals(88.0, final.bodyBattery)
            assertEquals("garmin", final.fieldSources["bodyBattery"])
            assertEquals(71.5, final.weight)
            assertEquals("intervals", final.fieldSources["weight"])
        } finally {
            store.close()
        }
    }
}
