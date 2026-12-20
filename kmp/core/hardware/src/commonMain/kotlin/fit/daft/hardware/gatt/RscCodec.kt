package fit.daft.hardware.gatt

import fit.daft.hardware.ble.BleBytes

/**
 * Pure-Kotlin port of `src/ble/protocols/rsc.js` (Running Speed & Cadence 0x1814 / 0x2A53).
 */
object RscCodec {
    data class RscMeasurement(
        val speed: Double,
        val cadence: Int,
        val running: Boolean,
        val strideLength: Double? = null,
        val distance: Double? = null,
    )

    fun decodeRscMeasurement(raw: ByteArray): RscMeasurement? {
        if (raw.size < 4) return null
        val flags = BleBytes.u8(raw, 0)
        val speed = BleBytes.u16Le(raw, 1) / 256.0
        val cadence = BleBytes.u8(raw, 3)
        val running = (flags and 0b100) != 0
        var offset = 4
        var strideLength: Double? = null
        var distance: Double? = null
        if ((flags and 0b001) != 0) {
            if (offset + 2 > raw.size) return RscMeasurement(speed, cadence, running)
            strideLength = BleBytes.u16Le(raw, offset) * 0.01
            offset += 2
        }
        if ((flags and 0b010) != 0) {
            if (offset + 4 > raw.size) return RscMeasurement(speed, cadence, running, strideLength)
            distance = BleBytes.u32Le(raw, offset) * 0.1
        }
        return RscMeasurement(speed, cadence, running, strideLength, distance)
    }
}
