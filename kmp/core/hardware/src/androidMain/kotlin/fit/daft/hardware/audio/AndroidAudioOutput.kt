package fit.daft.hardware.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import fit.daft.hardware.ble.BleBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android `AudioTrack` PCM/WAV cue player.
 */
class AndroidAudioOutput : AudioOutput {
    @Volatile
    private var activeTrack: AudioTrack? = null

    override fun isAvailable(): Boolean = true

    override suspend fun playPcm16Mono(pcm: ByteArray, sampleRate: Int, volume: Float): Boolean =
        withContext(Dispatchers.IO) {
            if (pcm.isEmpty()) return@withContext false
            runCatching {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(pcm.size)
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                activeTrack = track
                track.setVolume(volume.coerceIn(0f, 1f))
                track.write(pcm, 0, pcm.size)
                track.play()
                val durationMs = (pcm.size / 2L * 1000L) / sampleRate.coerceAtLeast(1)
                Thread.sleep((durationMs + 40L).coerceAtLeast(50L))
                track.stop()
                track.release()
                if (activeTrack === track) activeTrack = null
                true
            }.getOrDefault(false)
        }

    override suspend fun playWav(wav: ByteArray, volume: Float): Boolean {
        val (rate, pcm) = parseWavPcm16(wav) ?: return false
        return playPcm16Mono(pcm, rate, volume)
    }

    override fun stop() {
        val t = activeTrack
        activeTrack = null
        runCatching {
            t?.stop()
            t?.release()
        }
    }

    companion object {
        fun parseWavPcm16(wav: ByteArray): Pair<Int, ByteArray>? {
            if (wav.size < 44) return null
            if (wav.copyOfRange(0, 4).decodeToString() != "RIFF") return null
            if (wav.copyOfRange(8, 12).decodeToString() != "WAVE") return null
            val sampleRate = BleBytes.u32Le(wav, 24).toInt()
            if (sampleRate !in 8_000..96_000) return null
            val dataOffset = 44
            return sampleRate to wav.copyOfRange(dataOffset, wav.size)
        }
    }
}

actual object PlatformAudioOutputs {
    actual fun create(): AudioOutput = AndroidAudioOutput()
}
