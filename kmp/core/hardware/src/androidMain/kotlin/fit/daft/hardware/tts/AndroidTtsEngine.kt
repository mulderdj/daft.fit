package fit.daft.hardware.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID

/**
 * Direct Kotlin port of `android/app/src/main/java/fit/daft/app/TtsPlugin.java`:
 * offline Android `TextToSpeech` with transient audio ducking (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`).
 */
class AndroidTtsEngine(
    context: Context? = null,
) : TtsEngine, TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false
    private val audioManager: AudioManager? =
        context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private val listeners = ArrayList<() -> Unit>()

    init {
        if (context != null) {
            runCatching {
                tts = TextToSpeech(context.applicationContext, this)
            }
        }
    }

    override fun onInit(status: Int) {
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            ready = false
            return
        }
        ready = true
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                requestDuckFocus()
            }

            override fun onDone(utteranceId: String?) {
                abandonDuckFocus()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                abandonDuckFocus()
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                abandonDuckFocus()
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (!interrupted) abandonDuckFocus()
            }
        })
        listeners.forEach { runCatching { it() } }
    }

    override fun isAvailable(): Boolean = ready && tts != null

    override fun voices(): List<TtsVoice> {
        val engine = tts ?: return emptyList()
        if (!ready) return emptyList()
        return runCatching {
            val raw = engine.voices ?: return@runCatching emptyList()
            val defName = engine.defaultVoice?.name.orEmpty()
            raw.filter { it != null && it.locale != null && !it.isNetworkConnectionRequired }
                .sortedWith(
                    compareBy<Voice> { !it.locale.language.equals("en", ignoreCase = true) }
                        .thenBy { it.locale.toLanguageTag() }
                        .thenBy { it.name },
                )
                .map { v ->
                    TtsVoice(
                        id = v.name,
                        name = formatVoiceLabel(v),
                        lang = v.locale.toLanguageTag(),
                        isDefault = v.name == defName,
                    )
                }
        }.getOrDefault(emptyList())
    }

    override suspend fun say(text: String, options: TtsSpeakOptions): Boolean {
        val engine = tts ?: return false
        if (!ready || text.isBlank()) return false
        if (options.priority == TtsPriority.LOW && engine.isSpeaking) return false
        applyVoice(engine, options.voice, options.lang)
        val queueMode = if (options.priority == TtsPriority.HIGH) {
            TextToSpeech.QUEUE_FLUSH
        } else {
            TextToSpeech.QUEUE_ADD
        }
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, options.volume.coerceIn(0f, 1f))
        }
        val res = engine.speak(text, queueMode, params, UUID.randomUUID().toString())
        return res == TextToSpeech.SUCCESS
    }

    override fun cancel() {
        runCatching { tts?.stop() }
        abandonDuckFocus()
    }

    override fun onVoicesChanged(listener: () -> Unit) {
        listeners.add(listener)
    }

    override fun shutdown() {
        abandonDuckFocus()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ready = false
    }

    private fun applyVoice(engine: TextToSpeech, voiceId: String, lang: String) {
        val want = Locale.forLanguageTag(lang.ifBlank { "en-GB" })
        if (voiceId.isNotBlank()) {
            val found = runCatching { engine.voices?.firstOrNull { it.name == voiceId } }.getOrNull()
            if (found != null) {
                engine.voice = found
                return
            }
        }
        runCatching {
            val def = engine.defaultVoice
            if (def != null && def.locale.language.equals(want.language, ignoreCase = true)) {
                engine.voice = def
                return
            }
            val voices = engine.voices.orEmpty()
                .filter { !it.isNetworkConnectionRequired && it.locale.language.equals(want.language, ignoreCase = true) }
            val pick = voices.firstOrNull { it.locale == want } ?: voices.firstOrNull()
            if (pick != null) {
                engine.voice = pick
                return
            }
        }
        engine.language = want
    }

    private fun formatVoiceLabel(v: Voice): String {
        val display = v.locale?.getDisplayName(Locale.ENGLISH).orEmpty()
        return if (display.isNotEmpty() && '-' in v.name) {
            "$display · ${v.name.substringAfterLast('-')}"
        } else {
            v.name
        }
    }

    private fun requestDuckFocus() {
        val am = audioManager ?: return
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .build()
            .also { focusRequest = it }
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonDuckFocus() {
        val am = audioManager ?: return
        focusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
    }
}

actual object PlatformTtsEngines {
    @Volatile
    var appContext: Context? = null

    actual fun create(): TtsEngine = AndroidTtsEngine(appContext)
}
