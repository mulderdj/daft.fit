package fit.daft.hardware.audio

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.ble.BleBytes
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Pure-Kotlin PCM waveform/envelope cue synthesizer ported from `src/sound.js`:
 * - `interval`: 4-beep countdown (3 × C5 + 1 × A5, triangle wave)
 * - `lap`: short single chirp (A5, ~140 ms, triangle wave)
 * - `fuel`: rising two-note chime (C5 -> E5, ~440 ms, sine wave)
 */
object AudioCueSynth {
    const val DEFAULT_SAMPLE_RATE: Int = 24_000
    const val NOTE_C5: Double = 523.25
    const val NOTE_E5: Double = 659.25
    const val NOTE_A5: Double = 880.00

    private data class GainTarget(val value: Double, val startTime: Double, val timeConstant: Double)

    private fun sampleWave(phase: Double, sine: Boolean): Double {
        if (sine) return sin(2.0 * PI * phase)
        val frac = phase - kotlin.math.floor(phase)
        return when {
            frac < 0.25 -> 4.0 * frac
            frac < 0.75 -> 2.0 - 4.0 * frac
            else -> 4.0 * frac - 4.0
        }
    }

    private fun renderCue(
        durationSec: Double,
        volume: Int,
        scale: Double,
        sine: Boolean,
        targets: List<GainTarget>,
        freqAt: (Double) -> Double,
        sampleRate: Int,
    ): ByteArray {
        val totalSamples = (durationSec * sampleRate).toInt().coerceAtLeast(1)
        val pcm = ByteArray(totalSamples * 2)
        val peak = ((volume.coerceIn(0, 100) / 100.0) * scale).coerceIn(0.0, 1.0)
        val dt = 1.0 / sampleRate
        var phase = 0.0
        var gain = 0.0
        var targetIdx = 0

        for (i in 0 until totalSamples) {
            val t = i * dt
            while (targetIdx + 1 < targets.size && t >= targets[targetIdx + 1].startTime) {
                targetIdx++
            }
            val tgt = targets[targetIdx]
            if (t >= tgt.startTime) {
                val alpha = 1.0 - exp(-dt / tgt.timeConstant.coerceAtLeast(1e-5))
                gain += (tgt.value * peak - gain) * alpha
            }
            val freq = freqAt(t)
            phase += freq * dt
            val sample = (sampleWave(phase, sine) * gain * 32767.0).coerceIn(-32768.0, 32767.0)
            BleBytes.writeS16Le(pcm, i * 2, jsRoundInt(sample))
        }
        return pcm
    }

    fun synthesizeIntervalPcm16(volume: Int, sampleRate: Int = DEFAULT_SAMPLE_RATE): ByteArray {
        if (volume <= 0) return ByteArray(0)
        val targets = listOf(
            GainTarget(0.0, 0.0, 0.001),
            GainTarget(1.0, 0.84, 0.001),
            GainTarget(0.0, 1.00, 0.001),
            GainTarget(1.0, 1.84, 0.001),
            GainTarget(0.0, 2.00, 0.001),
            GainTarget(1.0, 2.84, 0.001),
            GainTarget(0.0, 3.00, 0.001),
            GainTarget(1.0, 3.84, 0.001),
            GainTarget(0.0, 4.00, 0.001),
        )
        return renderCue(
            durationSec = 4.15,
            volume = volume,
            scale = 1.0,
            sine = false,
            targets = targets,
            freqAt = { t -> if (t >= 3.74) NOTE_A5 else NOTE_C5 },
            sampleRate = sampleRate,
        )
    }

    fun synthesizeLapPcm16(volume: Int, sampleRate: Int = DEFAULT_SAMPLE_RATE): ByteArray {
        if (volume <= 0) return ByteArray(0)
        val targets = listOf(
            GainTarget(0.0, 0.0, 0.001),
            GainTarget(1.0, 0.005, 0.004),
            GainTarget(0.0, 0.095, 0.008),
        )
        return renderCue(
            durationSec = 0.14,
            volume = volume,
            scale = 0.85,
            sine = false,
            targets = targets,
            freqAt = { NOTE_A5 },
            sampleRate = sampleRate,
        )
    }

    fun synthesizeFuelPcm16(volume: Int, sampleRate: Int = DEFAULT_SAMPLE_RATE): ByteArray {
        if (volume <= 0) return ByteArray(0)
        val targets = listOf(
            GainTarget(0.0, 0.0, 0.001),
            GainTarget(1.0, 0.01, 0.01),
            GainTarget(0.0, 0.13, 0.012),
            GainTarget(1.0, 0.18, 0.01),
            GainTarget(0.0, 0.34, 0.02),
        )
        return renderCue(
            durationSec = 0.44,
            volume = volume,
            scale = 0.6,
            sine = true,
            targets = targets,
            freqAt = { t -> if (t >= 0.17) NOTE_E5 else NOTE_C5 },
            sampleRate = sampleRate,
        )
    }
}

interface AudioOutput {
    fun isAvailable(): Boolean
    suspend fun playPcm16Mono(pcm: ByteArray, sampleRate: Int = AudioCueSynth.DEFAULT_SAMPLE_RATE, volume: Float = 1f): Boolean
    suspend fun playWav(wav: ByteArray, volume: Float = 1f): Boolean
    fun stop()
}

expect object PlatformAudioOutputs {
    fun create(): AudioOutput
}

class SoundController(
    private val output: AudioOutput,
    var volume: Int = 0,
    private val sampleRate: Int = AudioCueSynth.DEFAULT_SAMPLE_RATE,
) {
    suspend fun interval(): Boolean {
        if (volume <= 0 || !output.isAvailable()) return false
        return output.playPcm16Mono(AudioCueSynth.synthesizeIntervalPcm16(volume, sampleRate), sampleRate)
    }

    suspend fun lap(): Boolean {
        if (volume <= 0 || !output.isAvailable()) return false
        return output.playPcm16Mono(AudioCueSynth.synthesizeLapPcm16(volume, sampleRate), sampleRate)
    }

    suspend fun fuel(): Boolean {
        if (volume <= 0 || !output.isAvailable()) return false
        return output.playPcm16Mono(AudioCueSynth.synthesizeFuelPcm16(volume, sampleRate), sampleRate)
    }

    fun stop() = output.stop()
}
