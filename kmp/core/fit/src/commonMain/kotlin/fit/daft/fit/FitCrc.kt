package fit.daft.fit

/**
 * FIT CRC-16 (nibble table) and header/file integrity verification ported from `src/fit/codec.js`
 * and `src/fit/fit.js`.
 */
object FitCrc {
    const val SIZE: Int = 2

    private val CRC_TABLE: IntArray = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    fun crc16(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): Int {
        var crc = 0
        for (i in start until end) {
            val b = bytes[i].toInt() and 0xFF
            var tmp = CRC_TABLE[crc and 0x0F]
            crc = (crc ushr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[b and 0x0F]
            tmp = CRC_TABLE[crc and 0x0F]
            crc = (crc ushr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[(b ushr 4) and 0x0F]
        }
        return crc and 0xFFFF
    }

    fun isFit(bytes: ByteArray, offset: Int = 0): Boolean {
        if (bytes.size - offset < 12) return false
        val size = bytes[offset].toInt() and 0xFF
        if (size != 12 && size != 14) return false
        return bytes[offset + 8] == 0x2E.toByte() && // '.'
            bytes[offset + 9] == 0x46.toByte() &&    // 'F'
            bytes[offset + 10] == 0x49.toByte() &&   // 'I'
            bytes[offset + 11] == 0x54.toByte()      // 'T'
    }

    fun getHeaderCrc(bytes: ByteArray): Int = FitBinary.readUInt16(bytes, 12, little = true)

    fun getFileCrc(bytes: ByteArray): Int = FitBinary.readUInt16(bytes, bytes.size - 2, little = true)

    fun checkIntegrity(bytes: ByteArray): Boolean {
        return try {
            if (!isFit(bytes)) return false
            val size = bytes[0].toInt() and 0xFF
            val dataSize = FitBinary.readUInt32(bytes, 4, little = true)
            if (size == 14) {
                val headerCrc = getHeaderCrc(bytes)
                if (headerCrc != 0 && headerCrc != crc16(bytes, 0, 12)) return false
            }
            val endLong = size.toLong() + dataSize
            if (endLong + 2L > bytes.size.toLong()) return false
            val end = endLong.toInt()
            FitBinary.readUInt16(bytes, end, little = true) == crc16(bytes, 0, end)
        } catch (_: Throwable) {
            false
        }
    }
}
