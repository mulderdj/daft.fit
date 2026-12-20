package fit.daft.fit

import kotlin.math.floor

/**
 * Pure-Kotlin binary reading/writing primitives and JS-compatible numeric/string helpers
 * backing `:core:fit` with zero `java.io` or `java.nio` imports.
 */
internal object FitBinary {
    private val SNAKE_R1 = Regex("""([A-Z]+)([A-Z][a-z])""")
    private val SNAKE_R2 = Regex("""([a-z])([A-Z0-9])""")
    private val SNAKE_R3 = Regex("""([0-9])([A-Z])""")
    private val CAMEL_R = Regex("""_([a-z0-9])""")

    fun jsRound(x: Double): Long = floor(x + 0.5).toLong()
    fun jsRoundInt(x: Double): Int = jsRound(x).toInt()

    fun snake(s: String): String = s
        .replace(SNAKE_R1, "$1_$2")
        .replace(SNAKE_R2, "$1_$2")
        .replace(SNAKE_R3, "$1_$2")
        .lowercase()

    fun snakeToCamel(s: String): String =
        CAMEL_R.replace(s) { m -> m.groupValues[1].uppercase() }

    fun readInt8(b: ByteArray, at: Int): Int = b[at].toInt()
    fun readUInt8(b: ByteArray, at: Int): Int = b[at].toInt() and 0xFF

    fun readInt16(b: ByteArray, at: Int, little: Boolean): Int = readUInt16(b, at, little).toShort().toInt()

    fun readUInt16(b: ByteArray, at: Int, little: Boolean): Int {
        val b0 = b[at].toInt() and 0xFF
        val b1 = b[at + 1].toInt() and 0xFF
        return if (little) b0 or (b1 shl 8) else (b0 shl 8) or b1
    }

    fun readInt32(b: ByteArray, at: Int, little: Boolean): Int {
        val b0 = b[at].toInt() and 0xFF
        val b1 = b[at + 1].toInt() and 0xFF
        val b2 = b[at + 2].toInt() and 0xFF
        val b3 = b[at + 3].toInt() and 0xFF
        return if (little) {
            b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        } else {
            (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
    }

    fun readUInt32(b: ByteArray, at: Int, little: Boolean): Long =
        readInt32(b, at, little).toLong() and 0xFFFF_FFFFL

    fun readInt64(b: ByteArray, at: Int, little: Boolean): Long {
        var acc = 0L
        if (little) {
            for (i in 0 until 8) acc = acc or ((b[at + i].toLong() and 0xFFL) shl (i * 8))
        } else {
            for (i in 0 until 8) acc = (acc shl 8) or (b[at + i].toLong() and 0xFFL)
        }
        return acc
    }

    fun readUInt64(b: ByteArray, at: Int, little: Boolean): ULong = readInt64(b, at, little).toULong()

    fun readFloat32(b: ByteArray, at: Int, little: Boolean): Float = Float.fromBits(readInt32(b, at, little))
    fun readFloat64(b: ByteArray, at: Int, little: Boolean): Double = Double.fromBits(readInt64(b, at, little))

    fun writeInt8(b: ByteArray, at: Int, value: Int) {
        b[at] = value.toByte()
    }

    fun writeUInt8(b: ByteArray, at: Int, value: Int) {
        b[at] = (value and 0xFF).toByte()
    }

    fun writeInt16LE(b: ByteArray, at: Int, value: Int) = writeUInt16LE(b, at, value)

    fun writeUInt16LE(b: ByteArray, at: Int, value: Int) {
        b[at] = (value and 0xFF).toByte()
        b[at + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun writeUInt16BE(b: ByteArray, at: Int, value: Int) {
        b[at] = ((value ushr 8) and 0xFF).toByte()
        b[at + 1] = (value and 0xFF).toByte()
    }

    fun writeInt32LE(b: ByteArray, at: Int, value: Int) {
        b[at] = (value and 0xFF).toByte()
        b[at + 1] = ((value ushr 8) and 0xFF).toByte()
        b[at + 2] = ((value ushr 16) and 0xFF).toByte()
        b[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun writeUInt32LE(b: ByteArray, at: Int, value: Long) = writeInt32LE(b, at, value.toInt())

    fun writeUInt32BE(b: ByteArray, at: Int, value: Long) {
        val v = value.toInt()
        b[at] = ((v ushr 24) and 0xFF).toByte()
        b[at + 1] = ((v ushr 16) and 0xFF).toByte()
        b[at + 2] = ((v ushr 8) and 0xFF).toByte()
        b[at + 3] = (v and 0xFF).toByte()
    }

    fun writeInt64LE(b: ByteArray, at: Int, value: Long) {
        for (i in 0 until 8) b[at + i] = ((value ushr (i * 8)) and 0xFFL).toByte()
    }

    fun writeUInt64LE(b: ByteArray, at: Int, value: ULong) = writeInt64LE(b, at, value.toLong())
    fun writeFloat32LE(b: ByteArray, at: Int, value: Float) = writeInt32LE(b, at, value.toRawBits())
    fun writeFloat64LE(b: ByteArray, at: Int, value: Double) = writeInt64LE(b, at, value.toRawBits())
}
