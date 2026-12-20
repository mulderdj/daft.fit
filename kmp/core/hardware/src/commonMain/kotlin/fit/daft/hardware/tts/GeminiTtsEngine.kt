package fit.daft.hardware.tts

import fit.daft.hardware.audio.AudioOutput
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Pure-Kotlin BYOK Gemini TTS engine ported from `src/voice-coach/gemini-speech.js`.
 * Wraps 24 kHz 16-bit mono PCM into a standard 44-byte RIFF/WAVE buffer, caches
 * repeated cues (LRU, 32 entries), and automatically falls back to [fallback]
 * local TTS whenever offline, unconfigured, timed out, or playback fails.
 */
@OptIn(ExperimentalEncodingApi::class)
object GeminiTts {
    const val MODEL: String = "gemini-2.5-flash-preview-tts"
    const val ENDPOINT_URL: String = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent"
    const val DEFAULT_VOICE: String = "Kore"
    const val DEFAULT_SAMPLE_RATE: Int = 24_000
    const val DEFAULT_TIMEOUT_MS: Long = 5_000L
    const val MAX_CACHE_ENTRIES: Int = 32

    val VOICES: List<TtsVoice> = listOf(
        TtsVoice("Kore", "Kore · Firm", "Gemini"),
        TtsVoice("Puck", "Puck · Upbeat", "Gemini"),
        TtsVoice("Charon", "Charon · Informative", "Gemini"),
        TtsVoice("Fenrir", "Fenrir · Excitable", "Gemini"),
        TtsVoice("Aoede", "Aoede · Breezy", "Gemini"),
        TtsVoice("Zephyr", "Zephyr · Bright", "Gemini"),
        TtsVoice("Orus", "Orus · Crisp", "Gemini"),
        TtsVoice("Leda", "Leda · Youthful", "Gemini"),
    )

    val TONE_DIRECTIONS: Map<Int, String> = mapOf(
        1 to "Speak like an enthusiastic, upbeat cycling cheerleader: ",
        2 to "Speak like a warm, encouraging cycling coach: ",
        3 to "Speak like a calm, clear cycling coach: ",
        4 to "Speak like a direct, no-nonsense cycling coach: ",
        5 to "Speak with dry, playful sarcasm like a tough cycling coach: ",
    )

    private fun writeAscii(buf: ByteArray, offset: Int, text: String) {
        for (i in text.indices) buf[offset + i] = text[i].code.toByte()
    }

    private fun writeU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeU32Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    /**
     * Wrap raw signed 16-bit little-endian mono PCM bytes in a standard 44-byte WAV header.
     */
    fun pcm16ToWav(pcm: ByteArray, sampleRate: Int = DEFAULT_SAMPLE_RATE): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val out = ByteArray(44 + pcm.size)
        writeAscii(out, 0, "RIFF")
        writeU32Le(out, 4, 36 + pcm.size)
        writeAscii(out, 8, "WAVE")
        writeAscii(out, 12, "fmt ")
        writeU32Le(out, 16, 16)
        writeU16Le(out, 20, 1) // PCM
        writeU16Le(out, 22, channels)
        writeU32Le(out, 24, sampleRate)
        writeU32Le(out, 28, byteRate)
        writeU16Le(out, 32, blockAlign)
        writeU16Le(out, 34, bitsPerSample)
        writeAscii(out, 36, "data")
        writeU32Le(out, 40, pcm.size)
        pcm.copyInto(out, 44)
        return out
    }

    fun parseSampleRate(mimeType: String?): Int {
        if (mimeType.isNullOrBlank()) return DEFAULT_SAMPLE_RATE
        val match = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE).find(mimeType) ?: return DEFAULT_SAMPLE_RATE
        val rate = match.groupValues[1].toIntOrNull() ?: return DEFAULT_SAMPLE_RATE
        return if (rate in 8_000..96_000) rate else DEFAULT_SAMPLE_RATE
    }
}

class GeminiTtsEngine(
    private val httpClient: HttpClient,
    private val audioOutput: AudioOutput,
    private val fallback: TtsEngine? = null,
    initialApiKey: String = "",
    private val timeoutMs: Long = GeminiTts.DEFAULT_TIMEOUT_MS,
    private val isOnline: () -> Boolean = { true },
    private val json: Json = Json { ignoreUnknownKeys = true },
) : TtsEngine {
    private var apiKey: String = initialApiKey.trim()
    private val cache = LinkedHashMap<String, ByteArray>()
    private var busy = false

    fun setApiKey(next: String) {
        apiKey = next.trim()
    }

    override fun isAvailable(): Boolean =
        (apiKey.isNotEmpty() && audioOutput.isAvailable()) || (fallback?.isAvailable() == true)

    override fun voices(): List<TtsVoice> = GeminiTts.VOICES

    private fun cacheGet(key: String): ByteArray? {
        val v = cache.remove(key) ?: return null
        cache[key] = v // move to MRU tail
        return v
    }

    private fun cachePut(key: String, wav: ByteArray) {
        cache.remove(key)
        cache[key] = wav
        while (cache.size > GeminiTts.MAX_CACHE_ENTRIES) {
            val oldest = cache.keys.firstOrNull() ?: break
            cache.remove(oldest)
        }
    }

    internal suspend fun synthesizeWav(text: String, voiceName: String, tone: Int): ByteArray {
        val prefix = GeminiTts.TONE_DIRECTIONS[tone] ?: GeminiTts.TONE_DIRECTIONS.getValue(3)
        val body = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", "$prefix$text") })
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("responseModalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("AUDIO")) })
                    put(
                        "speechConfig",
                        buildJsonObject {
                            put(
                                "voiceConfig",
                                buildJsonObject {
                                    put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", voiceName) })
                                },
                            )
                        },
                    )
                },
            )
        }
        val response = httpClient.post(GeminiTts.ENDPOINT_URL) {
            header("x-goog-api-key", apiKey)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), body))
        }
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Gemini TTS HTTP ${response.status.value}")
        }
        val root = json.parseToJsonElement(response.bodyAsText()).jsonObject
        val inline = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("inlineData")?.jsonObject
            ?: throw IllegalStateException("Gemini TTS returned no audio")
        val dataB64 = inline["data"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Gemini TTS returned empty audio")
        val mime = inline["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/L16;codec=pcm;rate=24000"
        val raw = Base64.Default.decode(dataB64)
        return if (mime.contains("pcm", ignoreCase = true) || mime.contains("L16", ignoreCase = true)) {
            GeminiTts.pcm16ToWav(raw, GeminiTts.parseSampleRate(mime))
        } else {
            raw
        }
    }

    override suspend fun say(text: String, options: TtsSpeakOptions): Boolean {
        if (text.isBlank()) return false
        if (apiKey.isEmpty() || !isOnline() || !audioOutput.isAvailable()) {
            return fallback?.say(text, options) ?: false
        }
        if (options.priority == TtsPriority.LOW && busy) return false
        if (options.priority == TtsPriority.HIGH && busy) cancel()

        val voiceName = if (GeminiTts.VOICES.any { it.id == options.voice }) options.voice else GeminiTts.DEFAULT_VOICE
        val cacheKey = "$voiceName|${options.tone}|$text"
        val volume = options.volume.coerceIn(0f, 1f)

        busy = true
        return try {
            val wav = cacheGet(cacheKey) ?: withTimeoutOrNull(timeoutMs) {
                synthesizeWav(text, voiceName, options.tone)
            }?.also { cachePut(cacheKey, it) }
                ?: return fallback?.say(text, options) ?: false
            val played = audioOutput.playWav(wav, volume)
            if (played) true else (fallback?.say(text, options) ?: false)
        } catch (_: Throwable) {
            fallback?.say(text, options) ?: false
        } finally {
            busy = false
        }
    }

    override fun cancel() {
        audioOutput.stop()
        busy = false
        fallback?.cancel()
    }
}
