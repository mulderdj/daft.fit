package fit.daft.hardware.gatt

import fit.daft.hardware.ble.BleBytes

/**
 * Pure-Kotlin port of `src/ble/protocols/battery.js` (Battery Service 0x180F / 0x2A19).
 */
object BatteryCodec {
    fun decodeBatteryLevel(raw: ByteArray): Int? {
        if (raw.isEmpty()) return null
        return BleBytes.u8(raw, 0).coerceIn(0, 100)
    }
}
