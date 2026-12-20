package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.ble.BleBytes

/**
 * Pure-Kotlin port of `src/ble/protocols/heart-rate.js` (Heart Rate Service 0x180D / 0x2A37).
 */
object HeartRateCodec {
    const val RR_INTERVAL_RESOLUTION: Double = 1024.0

    data class HeartRateMeasurement(
        val flags: Int,
        val heartRate: Int,
        val contactDetected: Boolean? = null,
        val energyExpended: Int? = null,
        val rrIntervals: List<Double> = emptyList(),
    )

    fun decodeHeartRateMeasurement(raw: ByteArray): HeartRateMeasurement? {
        if (raw.size < 2) return null
        val flags = BleBytes.u8(raw, 0)
        var offset = 1
        val is16Bit = (flags and 0x01) != 0
        if (is16Bit && offset + 2 > raw.size) return null

        val hr = if (is16Bit) BleBytes.u16Le(raw, offset) else BleBytes.u8(raw, offset)
        offset += if (is16Bit) 2 else 1

        val contactSupported = (flags and 0x04) != 0
        val contactDetected = if (contactSupported) (flags and 0x02) != 0 else null

        var energy: Int? = null
        if ((flags and 0x08) != 0) {
            if (offset + 2 <= raw.size) {
                energy = BleBytes.u16Le(raw, offset)
                offset += 2
            } else {
                offset = raw.size
            }
        }

        val rr = ArrayList<Double>()
        if ((flags and 0x10) != 0) {
            while (offset + 2 <= raw.size) {
                val rawRr = BleBytes.u16Le(raw, offset)
                offset += 2
                if (rawRr > 0 && rawRr != 0xFFFF) {
                    rr.add(jsRoundInt((rawRr / RR_INTERVAL_RESOLUTION) * 1000.0) / 1000.0)
                }
            }
        }

        return HeartRateMeasurement(
            flags = flags,
            heartRate = hr,
            contactDetected = contactDetected,
            energyExpended = energy,
            rrIntervals = rr,
        )
    }
}
