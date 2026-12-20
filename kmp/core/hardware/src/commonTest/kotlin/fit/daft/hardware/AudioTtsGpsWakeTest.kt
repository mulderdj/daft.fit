package fit.daft.hardware

import fit.daft.hardware.audio.AudioCueSynth
import fit.daft.hardware.audio.AudioOutput
import fit.daft.hardware.audio.SoundController
import fit.daft.hardware.ble.BleBytes
import fit.daft.hardware.ble.SensorSources
import fit.daft.hardware.gps.GpsFix
import fit.daft.hardware.gps.GpsProvider
import fit.daft.hardware.gps.GpsTracker
import fit.daft.hardware.tts.GeminiTts
import fit.daft.hardware.tts.GeminiTtsEngine
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.tts.TtsSpeakOptions
import fit.daft.hardware.tts.TtsVoice
import fit.daft.hardware.wake.PlatformWakeLock
import fit.daft.hardware.wake.WakeLockController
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
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeAudioOutput(
    var available: Boolean = true,
    var playWavResult: Boolean = true,
) : AudioOutput {
    val pcmPlayed = ArrayList<ByteArray>()
    val wavPlayed = ArrayList<ByteArray>()
    var stopped = 0

    override fun isAvailable(): Boolean = available
    override suspend fun playPcm16Mono(pcm: ByteArray, sampleRate: Int, volume: Float): Boolean {
        pcmPlayed.add(pcm)
        return available
    }
    override suspend fun playWav(wav: ByteArray, volume: Float): Boolean {
        wavPlayed.add(wav)
        return playWavResult
    }
    override fun stop() {
        stopped++
    }
}

private class FakeFallbackTts(
    private val available: Boolean = true,
    private val sayResult: Boolean = true,
) : TtsEngine {
    val spoken = ArrayList<String>()
    override fun isAvailable(): Boolean = available
    override fun voices(): List<TtsVoice> = emptyList()
    override suspend fun say(text: String, options: TtsSpeakOptions): Boolean {
        spoken.add(text)
        return sayResult
    }
    override fun cancel() {}
}

@OptIn(InternalAPI::class)
private class StubHttpEngine(
    override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    private val responder: suspend (HttpRequestData) -> Pair<HttpStatusCode, String>,
) : HttpClientEngineBase("stub") {
    override val config: HttpClientEngineConfig = HttpClientEngineConfig()
    var callCount: Int = 0

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        callCount++
        val (status, body) = responder(data)
        return HttpResponseData(
            statusCode = status,
            requestTime = GMTDate(),
            headers = Headers.build {
                append(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            },
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(body.encodeToByteArray()),
            callContext = callContext(),
        )
    }
}

private class FakeWakeLock : PlatformWakeLock {
    var acquires = 0
    var releases = 0
    override fun isSupported(): Boolean = true
    override fun acquire() { acquires++ }
    override fun release() { releases++ }
}

private class NoopGpsProvider : GpsProvider {
    override fun isAvailable(): Boolean = true
    override fun fixes(): Flow<GpsFix> = emptyFlow()
}

@OptIn(ExperimentalEncodingApi::class)
class AudioTtsGpsWakeTest {

    @Test
    fun audioCueSynthProducesExpectedLengthsAndSilenceAtZero() = runTest {
        assertEquals(0, AudioCueSynth.synthesizeIntervalPcm16(0).size)
        assertEquals(0, AudioCueSynth.synthesizeLapPcm16(0).size)
        assertEquals(0, AudioCueSynth.synthesizeFuelPcm16(0).size)

        val interval = AudioCueSynth.synthesizeIntervalPcm16(80, sampleRate = 24_000)
        val lap = AudioCueSynth.synthesizeLapPcm16(80, sampleRate = 24_000)
        val fuel = AudioCueSynth.synthesizeFuelPcm16(80, sampleRate = 24_000)

        assertEquals((4.15 * 24_000).toInt() * 2, interval.size)
        assertEquals((0.14 * 24_000).toInt() * 2, lap.size)
        assertEquals((0.44 * 24_000).toInt() * 2, fuel.size)

        fun peak(pcm: ByteArray): Int {
            var maxAbs = 0
            for (i in 0 until pcm.size step 2) {
                val s = abs(BleBytes.s16Le(pcm, i))
                if (s > maxAbs) maxAbs = s
            }
            return maxAbs
        }
        assertTrue(peak(interval) > 10_000)
        assertTrue(peak(lap) > 10_000)
        assertTrue(peak(fuel) > 8_000)

        val audio = FakeAudioOutput()
        val ctrl = SoundController(audio, volume = 0)
        assertFalse(ctrl.lap())
        assertTrue(audio.pcmPlayed.isEmpty())
        ctrl.volume = 60
        assertTrue(ctrl.lap())
        assertTrue(ctrl.fuel())
        assertEquals(2, audio.pcmPlayed.size)
    }

    @Test
    fun geminiTtsWrapsWavCachesLruAndFallsBackOnFailure() = runTest {
        val pcm = byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte(), 0x34, 0x12)
        val b64 = Base64.Default.encode(pcm)
        val okJson = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"$b64"}}]}}]}"""

        var mode = "ok"
        val stub = StubHttpEngine {
            when (mode) {
                "ok" -> HttpStatusCode.OK to okJson
                "http500" -> HttpStatusCode.InternalServerError to """{"error":"boom"}"""
                "timeout" -> {
                    delay(200)
                    HttpStatusCode.OK to okJson
                }
                else -> HttpStatusCode.BadGateway to ""
            }
        }
        val audio = FakeAudioOutput()
        val fallback = FakeFallbackTts()
        var online = true
        val engine = GeminiTtsEngine(
            httpClient = HttpClient(stub),
            audioOutput = audio,
            fallback = fallback,
            initialApiKey = "test-key",
            timeoutMs = 50L,
            isOnline = { online },
        )

        // 1. Success wraps raw PCM into exact 44-byte RIFF/WAVE header
        assertTrue(engine.say("Push now"))
        assertEquals(1, stub.callCount)
        assertEquals(1, audio.wavPlayed.size)
        val expectedWav = GeminiTts.pcm16ToWav(pcm, 24_000)
        assertEquals(BleBytes.toHex(expectedWav), BleBytes.toHex(audio.wavPlayed[0]))

        // 2. Repeated phrase hits LRU cache (no extra HTTP call)
        assertTrue(engine.say("Push now"))
        assertEquals(1, stub.callCount)
        assertEquals(2, audio.wavPlayed.size)

        // 3. Evict LRU past 32 entries
        for (i in 1..32) {
            assertTrue(engine.say("Cue $i"))
        }
        assertEquals(33, stub.callCount)
        assertTrue(engine.say("Push now"))
        assertEquals(34, stub.callCount)

        // 4. HTTP 500 falls back to local TTS
        mode = "http500"
        assertTrue(engine.say("Interval over"))
        assertEquals(listOf("Interval over"), fallback.spoken)

        // 5. Timeout falls back
        mode = "timeout"
        assertTrue(engine.say("Timed out cue"))
        assertTrue("Timed out cue" in fallback.spoken)

        // 6. Offline falls back without calling HTTP
        val callsBeforeOffline = stub.callCount
        online = false
        assertTrue(engine.say("Offline cue"))
        assertEquals(callsBeforeOffline, stub.callCount)
        assertTrue("Offline cue" in fallback.spoken)

        // 7. Audio playback failure falls back
        online = true
        mode = "ok"
        audio.playWavResult = false
        assertTrue(engine.say("Playback fail cue"))
        assertTrue("Playback fail cue" in fallback.spoken)

        // 8. Missing API key falls back without HTTP
        audio.playWavResult = true
        engine.setApiKey("")
        val callsBeforeNoKey = stub.callCount
        assertTrue(engine.say("No key cue"))
        assertEquals(callsBeforeNoKey, stub.callCount)
        assertTrue("No key cue" in fallback.spoken)

        assertEquals(16_000, GeminiTts.parseSampleRate("audio/L16;rate=16000"))
        assertEquals(24_000, GeminiTts.parseSampleRate("audio/L16;rate=999999"))
    }

    @Test
    fun gpsTrackerFiltersKalmanTracksAscentAndSensorSpeedStaleFallback() = runTest {
        val sources = SensorSources(mapOf("speed" to "ble:controllable"))
        val tracker = GpsTracker(
            provider = NoopGpsProvider(),
            scope = backgroundScope,
            sources = sources,
            useKalman = true,
            nowMs = { 10_000L },
        )
        tracker.onSensorSpeedReceived(10_000L)
        assertFalse(tracker.isGpsSpeedActive(12_000L))
        assertTrue(tracker.isGpsSpeedActive(15_001L))

        sources.assign("speed", "gps")
        tracker.setRecording(true)
        tracker.processFix(GpsFix(lat = 48.8566, lon = 2.3522, altitude = 35.0, accuracy = 5.0, speed = 8.0, timestampMs = 1_000L))
        tracker.processFix(GpsFix(lat = 48.8567, lon = 2.3522, altitude = 38.0, accuracy = 5.0, speed = 8.5, timestampMs = 2_000L))
        tracker.processFix(GpsFix(lat = 48.8568, lon = 2.3522, altitude = 41.0, accuracy = 5.0, speed = 8.5, timestampMs = 3_000L))
        val snap = tracker.snapshot.value
        assertTrue(snap.distanceM > 15.0)
        assertTrue(snap.ascentM > 0.0)
        assertTrue((snap.speed ?: 0.0) > 0.0)
    }

    @Test
    fun wakeLockControllerRefCountsReasons() {
        val platform = FakeWakeLock()
        val ctrl = WakeLockController(platform)
        ctrl.hold("ride")
        ctrl.hold("screen")
        assertTrue(ctrl.isHeld())
        assertEquals(1, platform.acquires)
        assertEquals(0, platform.releases)

        ctrl.release("ride")
        assertTrue(ctrl.isHeld())
        assertEquals(0, platform.releases)

        ctrl.onWatchStatus("stopped")
        assertTrue(ctrl.isHeld())
        ctrl.release("screen")
        assertFalse(ctrl.isHeld())
        assertEquals(1, platform.releases)
    }
}
