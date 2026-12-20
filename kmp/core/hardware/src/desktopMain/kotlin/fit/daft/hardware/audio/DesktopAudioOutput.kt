package fit.daft.hardware.audio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.FloatControl
import javax.sound.sampled.SourceDataLine
import kotlin.math.log10

/**
 * Desktop JVM audio output via `javax.sound.sampled.SourceDataLine`.
 * Degrades cleanly (`isAvailable() == false`) in headless environments with no sound card.
 */
class DesktopAudioOutput : AudioOutput {
    @Volatile
    private var activeLine: SourceDataLine? = null

    override fun isAvailable(): Boolean = runCatching {
        val format = AudioFormat(AudioCueSynth.DEFAULT_SAMPLE_RATE.toFloat(), 16, 1, true, false)
        val info = DataLine.Info(SourceDataLine::class.java, format)
        AudioSystem.isLineSupported(info)
    }.getOrDefault(false)

    override suspend fun playPcm16Mono(pcm: ByteArray, sampleRate: Int, volume: Float): Boolean =
        withContext(Dispatchers.IO) {
            if (pcm.isEmpty()) return@withContext false
            runCatching {
                val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
                val info = DataLine.Info(SourceDataLine::class.java, format)
                if (!AudioSystem.isLineSupported(info)) return@runCatching false
                val line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                    open(format)
                    applyGain(this, volume)
                    start()
                }
                activeLine = line
                try {
                    line.write(pcm, 0, pcm.size)
                    line.drain()
                } finally {
                    line.stop()
                    line.close()
                    if (activeLine === line) activeLine = null
                }
                true
            }.getOrDefault(false)
        }

    override suspend fun playWav(wav: ByteArray, volume: Float): Boolean =
        withContext(Dispatchers.IO) {
            if (wav.size < 44) return@withContext false
            runCatching {
                AudioSystem.getAudioInputStream(ByteArrayInputStream(wav)).use { stream ->
                    val format = stream.format
                    val info = DataLine.Info(SourceDataLine::class.java, format)
                    if (!AudioSystem.isLineSupported(info)) return@runCatching false
                    val line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                        open(format)
                        applyGain(this, volume)
                        start()
                    }
                    activeLine = line
                    try {
                        val buf = ByteArray(4096)
                        while (true) {
                            val n = stream.read(buf)
                            if (n <= 0) break
                            line.write(buf, 0, n)
                        }
                        line.drain()
                    } finally {
                        line.stop()
                        line.close()
                        if (activeLine === line) activeLine = null
                    }
                    true
                }
            }.getOrDefault(false)
        }

    private fun applyGain(line: SourceDataLine, volume: Float) {
        if (!line.isControlSupported(FloatControl.Type.MASTER_GAIN)) return
        val ctrl = line.getControl(FloatControl.Type.MASTER_GAIN) as FloatControl
        val v = volume.coerceIn(0.0001f, 1f)
        val db = (20.0 * log10(v.toDouble())).toFloat().coerceIn(ctrl.minimum, ctrl.maximum)
        ctrl.value = db
    }

    override fun stop() {
        val line = activeLine
        activeLine = null
        runCatching {
            line?.stop()
            line?.close()
        }
    }
}

actual object PlatformAudioOutputs {
    actual fun create(): AudioOutput = DesktopAudioOutput()
}
