package fit.daft.hardware.tts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Non-blocking Desktop OS speech wrapper (`spd-say` / `espeak-ng` / `espeak` on Linux;
 * PowerShell SAPI on Windows). Degrades cleanly when unavailable or headless.
 */
class DesktopTtsEngine : TtsEngine {
    @Volatile
    private var activeProcess: Process? = null

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase().contains("win")

    private fun findLinuxBinary(): String? {
        val path = System.getenv("PATH").orEmpty()
        val candidates = listOf("spd-say", "espeak-ng", "espeak")
        for (bin in candidates) {
            for (dir in path.split(File.pathSeparatorChar)) {
                if (dir.isBlank()) continue
                val f = File(dir, bin)
                if (f.isFile && f.canExecute()) return f.absolutePath
            }
        }
        return null
    }

    override fun isAvailable(): Boolean = if (isWindows()) {
        runCatching { true }.getOrDefault(false)
    } else {
        findLinuxBinary() != null
    }

    override fun voices(): List<TtsVoice> = emptyList()

    override suspend fun say(text: String, options: TtsSpeakOptions): Boolean = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext false
        if (options.priority == TtsPriority.HIGH) cancel()
        if (options.priority == TtsPriority.LOW && activeProcess?.isAlive == true) return@withContext false

        val cmd: List<String> = if (isWindows()) {
            val safe = text.replace("'", "''")
            val vol = (options.volume.coerceIn(0f, 1f) * 100f).toInt()
            listOf(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                "Add-Type -AssemblyName System.Speech; \$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; \$s.Volume = $vol; \$s.Speak('$safe')",
            )
        } else {
            val bin = findLinuxBinary() ?: return@withContext false
            when (File(bin).name) {
                "spd-say" -> listOf(bin, "-w", text)
                else -> listOf(bin, text)
            }
        }

        runCatching {
            val proc = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()
            activeProcess = proc
            val exit = proc.waitFor()
            if (activeProcess === proc) activeProcess = null
            exit == 0
        }.getOrDefault(false)
    }

    override fun cancel() {
        val p = activeProcess
        activeProcess = null
        runCatching { p?.destroyForcibly() }
    }
}

actual object PlatformTtsEngines {
    actual fun create(): TtsEngine = DesktopTtsEngine()
}
