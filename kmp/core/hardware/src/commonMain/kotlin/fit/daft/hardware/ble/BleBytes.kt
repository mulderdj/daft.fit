package fit.daft.hardware.ble

/**
 * Pure little-endian binary helpers shared across all 10 BLE GATT codecs.
 */
object BleBytes {
    const val UINT32_MOD: Long = 0x100000000L
    const val UINT16_MOD: Long = 0x10000L

    fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    fun s8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt()

    fun u16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    fun s16Le(bytes: ByteArray, offset: Int): Int {
        val raw = u16Le(bytes, offset)
        return if ((raw and 0x8000) != 0) raw - 0x10000 else raw
    }

    fun u24Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    fun u32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    fun writeU16Le(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun writeS16Le(target: ByteArray, offset: Int, value: Int) {
        writeU16Le(target, offset, value and 0xFFFF)
    }

    /**
     * Rollover-safe unsigned modular difference `(current - previous) mod modulo`.
     */
    fun unsignedDelta(current: Long, previous: Long, modulo: Long): Long {
        val diff = current - previous
        return if (diff >= 0L) diff else diff + modulo
    }

    fun toHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return chars.concatToString()
    }

    fun fromHex(hex: String): ByteArray {
        val clean = buildString(hex.length) {
            for (c in hex) {
                if (c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F') append(c)
            }
        }
        val out = ByteArray(clean.length ushr 1)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
