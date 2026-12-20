package fit.daft.protocol.grading

/**
 * Zero-dependency QR Code Version 1..15 Byte-Mode (ECC Level L) matrix & SVG encoder.
 * Ported from `src/daft-backend/qr-code.js`.
 */
object QrCode {
    private data class EcSpec(val total: Int, val data: Int, val ecPerBlock: Int, val blocks: Int)

    private val EC_L_CODEWORDS = arrayOf(
        EcSpec(0, 0, 0, 0),
        EcSpec(26, 19, 7, 1),
        EcSpec(44, 34, 10, 1),
        EcSpec(70, 55, 15, 1),
        EcSpec(100, 80, 20, 1),
        EcSpec(134, 108, 26, 1),
        EcSpec(172, 136, 18, 2),
        EcSpec(196, 156, 20, 2),
        EcSpec(242, 194, 24, 2),
        EcSpec(292, 232, 30, 2),
        EcSpec(346, 274, 18, 4),
        EcSpec(404, 324, 20, 4),
        EcSpec(466, 370, 24, 4),
        EcSpec(532, 428, 26, 4),
        EcSpec(581, 461, 30, 4),
        EcSpec(655, 523, 22, 6),
    )
    private const val MAX_VERSION = 15

    private val ALIGNMENT_POSITIONS = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50),
        intArrayOf(6, 30, 54),
        intArrayOf(6, 32, 58),
        intArrayOf(6, 34, 62),
        intArrayOf(6, 26, 46, 66),
        intArrayOf(6, 26, 48, 70),
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11d
        }
        for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val factor = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], factor)
            }
            poly = next
        }
        return poly
    }

    private fun rsComputeEcc(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGeneratorPoly(ecLen)
        val rem = IntArray(ecLen)
        for (d in data) {
            val factor = d xor rem[0]
            for (j in 0 until ecLen - 1) rem[j] = rem[j + 1]
            rem[ecLen - 1] = 0
            for (j in 0 until ecLen) {
                rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
            }
        }
        return rem
    }

    fun chooseVersion(byteLen: Int): Int {
        for (v in 1..MAX_VERSION) {
            val countBits = if (v <= 9) 8 else 16
            val neededBits = 4 + countBits + byteLen * 8
            if (neededBits <= EC_L_CODEWORDS[v].data * 8) return v
        }
        throw IllegalArgumentException("Too long for a QR code")
    }

    private fun buildCodewords(bytes: ByteArray, version: Int): IntArray {
        val spec = EC_L_CODEWORDS[version]
        val bits = ArrayList<Int>(spec.data * 8)
        fun pushBits(valInt: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((valInt ushr i) and 1)
        }
        pushBits(0b0100, 4)
        pushBits(bytes.size, if (version <= 9) 8 else 16)
        for (b in bytes) pushBits(b.toInt() and 0xFF, 8)
        val capBits = spec.data * 8
        pushBits(0, minOf(4, capBits - bits.size))
        while (bits.size % 8 != 0) bits.add(0)

        val dataBytes = ArrayList<Int>(spec.data)
        var i = 0
        while (i < bits.size) {
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[i + b]
            dataBytes.add(v)
            i += 8
        }
        val pads = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (dataBytes.size < spec.data) dataBytes.add(pads[padIdx++ % 2])

        val blockSize = spec.data / spec.blocks
        val extraBlocks = spec.data % spec.blocks
        val dataBlocks = ArrayList<IntArray>(spec.blocks)
        val ecBlocks = ArrayList<IntArray>(spec.blocks)
        var offset = 0
        for (b in 0 until spec.blocks) {
            val len = blockSize + if (b >= spec.blocks - extraBlocks) 1 else 0
            val slice = IntArray(len) { dataBytes[offset + it] }
            offset += len
            dataBlocks.add(slice)
            ecBlocks.add(rsComputeEcc(slice, spec.ecPerBlock))
        }
        val out = ArrayList<Int>(spec.total)
        val maxDataLen = dataBlocks.maxOf { it.size }
        for (idx in 0 until maxDataLen) {
            for (blk in dataBlocks) if (idx < blk.size) out.add(blk[idx])
        }
        for (idx in 0 until spec.ecPerBlock) {
            for (blk in ecBlocks) out.add(blk[idx])
        }
        return out.toIntArray()
    }

    private fun drawFormatInfo(size: Int, modules: Array<ByteArray>, mask: Int) {
        val data = (0b01 shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537) }
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) modules[i][8] = ((bits ushr i) and 1).toByte()
        modules[7][8] = ((bits ushr 6) and 1).toByte()
        modules[8][8] = ((bits ushr 7) and 1).toByte()
        modules[8][7] = ((bits ushr 8) and 1).toByte()
        for (i in 9 until 15) modules[8][14 - i] = ((bits ushr i) and 1).toByte()

        for (i in 0 until 8) modules[8][size - 1 - i] = ((bits ushr i) and 1).toByte()
        for (i in 8 until 15) modules[size - 15 + i][8] = ((bits ushr i) and 1).toByte()
    }

    /** Returns a square matrix of `0`/`1` modules (1 = dark) for QR versions 1..15. */
    fun qrMatrix(text: String): Array<ByteArray> {
        val bytes = text.encodeToByteArray()
        val version = chooseVersion(bytes.size)
        val codewords = buildCodewords(bytes, version)
        val size = version * 4 + 17
        val modules = Array(size) { ByteArray(size) }
        val isFunc = Array(size) { BooleanArray(size) }

        fun setFunc(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                modules[r][c] = if (dark) 1 else 0
                isFunc[r][c] = true
            }
        }
        fun drawFinder(top: Int, left: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val dark = dr in 0..6 && dc in 0..6 &&
                        (dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4))
                    setFunc(top + dr, left + dc, dark)
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        for (i in 8 until size - 8) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        val align = ALIGNMENT_POSITIONS[version]
        val last = align.size - 1
        for (i in align.indices) {
            for (j in align.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == last) || (i == last && j == 0)) continue
                val r = align[i]; val c = align[j]
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        setFunc(r + dr, c + dc, kotlin.math.abs(dr) == 2 || kotlin.math.abs(dc) == 2 || (dr == 0 && dc == 0))
                    }
                }
            }
        }

        for (i in 0 until 9) {
            if (i != 6) { isFunc[8][i] = true; isFunc[i][8] = true }
        }
        for (i in 0 until 8) {
            isFunc[8][size - 1 - i] = true
            isFunc[size - 1 - i][8] = true
        }
        setFunc(size - 8, 8, true)

        if (version >= 7) {
            var rem = version
            repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
            val bits = (version shl 12) or rem
            for (i in 0 until 18) {
                val dark = ((bits ushr i) and 1) == 1
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(b, a, dark)
                setFunc(a, b, dark)
            }
        }

        var bitIdx = 0
        val totalBits = codewords.size * 8
        var upward = true
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                val r = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val c = right - j
                    if (isFunc[r][c]) continue
                    var bit = 0
                    if (bitIdx < totalBits) {
                        bit = (codewords[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1
                        bitIdx++
                    }
                    if ((r + c) % 2 == 0) bit = bit xor 1
                    modules[r][c] = bit.toByte()
                }
            }
            upward = !upward
            right -= 2
        }
        drawFormatInfo(size, modules, 0)
        return modules
    }

    fun renderQrSvg(
        text: String,
        moduleSize: Int = 5,
        margin: Int = 3,
        label: String = "daft.fit QR Login Code",
    ): String {
        val modules = qrMatrix(text)
        val size = modules.size
        val dim = (size + margin * 2) * moduleSize
        val safeLabel = label.replace(Regex("""[<>&"]"""), "")
        val path = buildString {
            for (r in 0 until size) {
                for (c in 0 until size) {
                    if (modules[r][c].toInt() != 0) {
                        append('M').append((c + margin) * moduleSize).append(',').append((r + margin) * moduleSize)
                            .append('h').append(moduleSize).append('v').append(moduleSize)
                            .append("h-").append(moduleSize).append('z')
                    }
                }
            }
        }
        return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $dim $dim" width="$dim" height="$dim" shape-rendering="crispEdges" role="img" aria-label="$safeLabel"><rect width="100%" height="100%" fill="#ffffff"/><path d="$path" fill="#111111"/></svg>"""
    }
}
