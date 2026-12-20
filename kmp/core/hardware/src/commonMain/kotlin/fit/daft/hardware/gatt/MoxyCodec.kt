package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.hardware.ble.BleBytes

/**
 * Pure-Kotlin port of `src/ble/protocols/moxy.js` (Moxy SmO2 BLE sensor).
 */
object MoxyCodec {
    data class MoxyMeasurement(
        val smo2: Double? = null,
        val previousSmo2: Double? = null,
        val thb: Double? = null,
    )

    fun decodeMoxyMeasurement(raw: ByteArray): MoxyMeasurement? {
        if (raw.size < 4) return null
        val rawSmo2: Int
        val rawPrevSmo2: Int?
        val rawThb: Int

        if (raw.size >= 7) {
            rawSmo2 = BleBytes.u16Le(raw, 1)
            rawPrevSmo2 = BleBytes.u16Le(raw, 3)
            rawThb = BleBytes.u16Le(raw, 5)
        } else {
            rawSmo2 = BleBytes.u16Le(raw, 0)
            rawPrevSmo2 = null
            rawThb = BleBytes.u16Le(raw, 2)
        }

        val smo2 = if (rawSmo2 != 0xFFFF && rawSmo2 != 0x3FF && rawSmo2 != 0x3FE) {
            val pct = rawSmo2 * 0.01
            if (pct in 0.0..100.0) jsRoundDecimals(pct, 2) else null
        } else null

        val prevSmo2 = if (rawPrevSmo2 != null && rawPrevSmo2 != 0xFFFF) {
            val pct = rawPrevSmo2 * 0.01
            if (pct in 0.0..100.0) jsRoundDecimals(pct, 2) else null
        } else null

        val thb = if (rawThb != 0xFFFF && rawThb != 0xFFF && rawThb != 0xFFE) {
            val v = rawThb * 0.01
            if (v in 0.0..400.0) jsRoundDecimals(v, 2) else null
        } else null

        return MoxyMeasurement(smo2 = smo2, previousSmo2 = prevSmo2, thb = thb)
    }
}
