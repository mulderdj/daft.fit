package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.hardware.ble.BleBytes
import kotlin.math.pow

/**
 * Pure-Kotlin port of `src/ble/protocols/core-temp.js` (CORE Body Temp & IEEE-11073 0x2A1C).
 */
object CoreTempCodec {
    const val CORE_TEMP_INVALID = 0x7FFF

    data class CoreTempMeasurement(
        val flags: Int,
        val coreBodyTemperature: Double? = null,
        val skinTemperature: Double? = null,
        val quality: Int? = null,
        val heartRate: Int? = null,
    )

    private fun fahrenheitToCelsius(f: Double): Double = ((f - 32.0) * 5.0) / 9.0

    fun decodeIeee11073Float(raw: ByteArray, offset: Int = 0): Double? {
        if (offset + 4 > raw.size) return null
        val b0 = BleBytes.u8(raw, offset)
        val b1 = BleBytes.u8(raw, offset + 1)
        val b2 = BleBytes.u8(raw, offset + 2)
        val exponent = BleBytes.s8(raw, offset + 3)

        var mantissa = b0 or (b1 shl 8) or (b2 shl 16)
        if (mantissa == 0x007FFFFF || mantissa == 0x00800000 || mantissa == 0x007FFFFE || mantissa == 0x00800002) {
            return null
        }
        if ((mantissa and 0x00800000) != 0) {
            mantissa = mantissa or 0x00FFFFFF.inv()
        }
        return mantissa * 10.0.pow(exponent)
    }

    fun decodeCoreTemperature(raw: ByteArray): CoreTempMeasurement? {
        if (raw.size < 3) return null
        val flags = BleBytes.u8(raw, 0)
        val hasSkinTemp = (flags and 0x01) != 0
        val hasCoreReserved = (flags and 0x02) != 0
        val hasQualityAndState = (flags and 0x04) != 0
        val isFahrenheit = (flags and 0x08) != 0
        val hasHeartRate = (flags and 0x10) != 0

        var offset = 1
        val rawCore = BleBytes.s16Le(raw, offset)
        offset += 2

        val coreTemp = if (rawCore != CORE_TEMP_INVALID && rawCore != -32768) {
            val t = rawCore * 0.01
            jsRoundDecimals(if (isFahrenheit) fahrenheitToCelsius(t) else t, 2)
        } else null

        var skinTemp: Double? = null
        if (hasSkinTemp && offset + 2 <= raw.size) {
            val rawSkin = BleBytes.s16Le(raw, offset)
            offset += 2
            if (rawSkin != CORE_TEMP_INVALID && rawSkin != -32768) {
                val s = rawSkin * 0.01
                skinTemp = jsRoundDecimals(if (isFahrenheit) fahrenheitToCelsius(s) else s, 2)
            }
        }

        if (hasCoreReserved && offset + 2 <= raw.size) {
            offset += 2
        }

        var quality: Int? = null
        if (hasQualityAndState && offset + 1 <= raw.size) {
            quality = BleBytes.u8(raw, offset) and 0x07
            offset += 1
        }

        var heartRate: Int? = null
        if (hasHeartRate && offset + 1 <= raw.size) {
            val hr = BleBytes.u8(raw, offset)
            if (hr in 1..254) heartRate = hr
        }

        return CoreTempMeasurement(
            flags = flags,
            coreBodyTemperature = coreTemp,
            skinTemperature = skinTemp,
            quality = quality,
            heartRate = heartRate,
        )
    }

    fun decodeHealthThermometer(raw: ByteArray): CoreTempMeasurement? {
        if (raw.size < 5) return null
        val flags = BleBytes.u8(raw, 0)
        val isFahrenheit = (flags and 0x01) != 0
        val value = decodeIeee11073Float(raw, 1) ?: return null
        return CoreTempMeasurement(
            flags = flags,
            coreBodyTemperature = jsRoundDecimals(if (isFahrenheit) fahrenheitToCelsius(value) else value, 2),
        )
    }
}
