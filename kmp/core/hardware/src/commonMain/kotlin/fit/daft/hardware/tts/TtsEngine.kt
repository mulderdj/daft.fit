package fit.daft.hardware.tts

/**
 * Shared TTS contract ported from `src/voice-coach/speech.js`.
 */
data class TtsVoice(
    val id: String,
    val name: String,
    val lang: String,
    val isDefault: Boolean = false,
)

enum class TtsPriority(val wireName: String) {
    HIGH("high"),
    NORMAL("normal"),
    LOW("low"),
}

data class TtsSpeakOptions(
    val priority: TtsPriority = TtsPriority.NORMAL,
    val voice: String = "",
    val lang: String = "en-GB",
    val volume: Float = 1.0f,
    val tone: Int = 3,
)

interface TtsEngine {
    fun isAvailable(): Boolean
    fun voices(): List<TtsVoice>
    suspend fun say(text: String, options: TtsSpeakOptions = TtsSpeakOptions()): Boolean
    fun cancel()
    fun onVoicesChanged(listener: () -> Unit) {}
    fun shutdown() {}
}

expect object PlatformTtsEngines {
    fun create(): TtsEngine
}
