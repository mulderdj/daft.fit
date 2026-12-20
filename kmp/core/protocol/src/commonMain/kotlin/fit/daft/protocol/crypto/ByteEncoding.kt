package fit.daft.protocol.crypto

/**
 * Pure-Kotlin hex, Base64, canonical Base64URL, Bech32 (>90 chars supported),
 * HChaCha20, constant-time compare, and minimal URL/query utilities for `commonMain`.
 */
object ByteEncoding {
    private const val HEX_CHARS = "0123456789abcdef"
    private const val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val BECH32_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

    private val B64_REGEX = Regex("""^[A-Za-z0-9+/]*={0,2}$""")
    private val B64URL_REGEX = Regex("""^[A-Za-z0-9_-]*$""")
    private val B64_DEC = IntArray(128) { -1 }.apply {
        for (i in B64_CHARS.indices) this[B64_CHARS[i].code] = i
    }
    private val BECH32_REV = IntArray(128) { -1 }.apply {
        for (i in BECH32_CHARSET.indices) this[BECH32_CHARSET[i].code] = i
    }
    private val BECH32_GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return out.concatToString()
    }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Hex string must have even length" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexDigit(hex[i * 2])
            val lo = hexDigit(hex[i * 2 + 1])
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> throw IllegalArgumentException("Invalid hex char: $c")
    }

    fun bytesToBase64(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(B64_CHARS[(triple ushr 18) and 0x3F])
            sb.append(B64_CHARS[(triple ushr 12) and 0x3F])
            sb.append(if (hasB1) B64_CHARS[(triple ushr 6) and 0x3F] else '=')
            sb.append(if (hasB2) B64_CHARS[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun base64ToBytes(b64: String): ByteArray {
        if (b64.isEmpty()) return ByteArray(0)
        if (!B64_REGEX.matches(b64) || b64.length % 4 != 0) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_CIPHERTEXT, "Invalid base64 encoding")
        }
        val pad = when {
            b64.endsWith("==") -> 2
            b64.endsWith("=") -> 1
            else -> 0
        }
        val outLen = (b64.length / 4) * 3 - pad
        val out = ByteArray(outLen)
        var o = 0
        var i = 0
        while (i < b64.length) {
            val c0 = decodeB64Char(b64[i])
            val c1 = decodeB64Char(b64[i + 1])
            val c2 = if (b64[i + 2] == '=') 0 else decodeB64Char(b64[i + 2])
            val c3 = if (b64[i + 3] == '=') 0 else decodeB64Char(b64[i + 3])
            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            if (o < outLen) out[o++] = ((triple ushr 16) and 0xFF).toByte()
            if (o < outLen) out[o++] = ((triple ushr 8) and 0xFF).toByte()
            if (o < outLen) out[o++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out
    }

    private fun decodeB64Char(c: Char): Int {
        val code = c.code
        val v = if (code < 128) B64_DEC[code] else -1
        if (v < 0) throw CryptoEnvelopeException(CryptoErrorCode.INVALID_CIPHERTEXT, "Invalid base64 character")
        return v
    }

    fun toBase64Url(bytes: ByteArray): String =
        bytesToBase64(bytes).replace('+', '-').replace('/', '_').trimEnd('=')

    fun fromBase64Url(text: String, expectedLength: Int? = null): ByteArray {
        if (!B64URL_REGEX.matches(text) || text.length % 4 == 1) {
            throw IllegalArgumentException("Malformed base64url")
        }
        val padCount = (4 - (text.length % 4)) % 4
        val padded = text.replace('-', '+').replace('_', '/') + "=".repeat(padCount)
        val out = base64ToBytes(padded)
        if (toBase64Url(out) != text) {
            throw IllegalArgumentException("Non-canonical base64url")
        }
        if (expectedLength != null && out.size != expectedLength) {
            throw IllegalArgumentException("Expected $expectedLength bytes, got ${out.size}")
        }
        return out
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    fun concatBytes(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (p in parts) {
            p.copyInto(out, destinationOffset = pos)
            pos += p.size
        }
        return out
    }

    fun readUInt32LE(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or
            ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or
            ((b[at + 3].toInt() and 0xFF) shl 24)

    fun writeUInt32LE(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v ushr 8) and 0xFF).toByte()
        b[at + 2] = ((v ushr 16) and 0xFF).toByte()
        b[at + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    fun readUInt32BE(b: ByteArray, at: Int): Long =
        (((b[at].toLong() and 0xFFL) shl 24) or
            ((b[at + 1].toLong() and 0xFFL) shl 16) or
            ((b[at + 2].toLong() and 0xFFL) shl 8) or
            (b[at + 3].toLong() and 0xFFL))

    /** 20-round HChaCha20 subkey derivation (RFC draft-irtf-cfrg-xchacha) for XChaCha20-Poly1305. */
    fun hchacha20(key32: ByteArray, nonce16: ByteArray): ByteArray {
        require(key32.size == 32) { "Expected 32-byte key" }
        require(nonce16.size == 16) { "Expected 16-byte nonce" }
        val s = IntArray(16)
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        for (i in 0 until 8) s[4 + i] = readUInt32LE(key32, i * 4)
        for (i in 0 until 4) s[12 + i] = readUInt32LE(nonce16, i * 4)

        fun qr(a: Int, b: Int, c: Int, d: Int) {
            s[a] += s[b]; s[d] = (s[d] xor s[a]).rotateLeft(16)
            s[c] += s[d]; s[b] = (s[b] xor s[c]).rotateLeft(12)
            s[a] += s[b]; s[d] = (s[d] xor s[a]).rotateLeft(8)
            s[c] += s[d]; s[b] = (s[b] xor s[c]).rotateLeft(7)
        }
        repeat(10) {
            qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15)
            qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14)
        }
        val out = ByteArray(32)
        writeUInt32LE(out, 0, s[0]); writeUInt32LE(out, 4, s[1]); writeUInt32LE(out, 8, s[2]); writeUInt32LE(out, 12, s[3])
        writeUInt32LE(out, 16, s[12]); writeUInt32LE(out, 20, s[13]); writeUInt32LE(out, 24, s[14]); writeUInt32LE(out, 28, s[15])
        s.fill(0)
        return out
    }

    // --- Bech32 (supports payloads >90 chars, e.g. NIP-49 ncryptsec1 and NIP-19 TLV) ---

    private fun bech32Polymod(values: IntArray): Int {
        var chk = 1
        for (v in values) {
            val b = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (i in 0 until 5) {
                if (((b ushr i) and 1) != 0) chk = chk xor BECH32_GEN[i]
            }
        }
        return chk
    }

    private fun bech32HrpExpand(hrp: String): IntArray {
        val out = IntArray(hrp.length * 2 + 1)
        for (i in hrp.indices) {
            out[i] = hrp[i].code ushr 5
            out[hrp.length + 1 + i] = hrp[i].code and 31
        }
        out[hrp.length] = 0
        return out
    }

    fun convertBits(data: ByteArray, fromBits: Int, toBits: Int, pad: Boolean): ByteArray {
        var acc = 0
        var bits = 0
        val maxv = (1 shl toBits) - 1
        val out = ArrayList<Byte>((data.size * fromBits + toBits - 1) / toBits)
        for (raw in data) {
            val v = raw.toInt() and 0xFF
            require((v ushr fromBits) == 0) { "Value out of range for $fromBits-bit word" }
            acc = (acc shl fromBits) or v
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                out.add(((acc ushr bits) and maxv).toByte())
            }
        }
        if (pad) {
            if (bits > 0) out.add(((acc shl (toBits - bits)) and maxv).toByte())
        } else {
            require(bits < fromBits) { "Excess padding bits" }
            require(((acc shl (toBits - bits)) and maxv) == 0) { "Non-zero padding bits" }
        }
        return out.toByteArray()
    }

    fun bech32Encode(hrp: String, data: ByteArray, maxLen: Int = 5000): String {
        val lowerHrp = hrp.lowercase()
        val words = convertBits(data, 8, 5, pad = true)
        val expanded = bech32HrpExpand(lowerHrp)
        val values = IntArray(expanded.size + words.size + 6)
        expanded.copyInto(values, 0)
        for (i in words.indices) values[expanded.size + i] = words[i].toInt() and 0x1F
        val mod = bech32Polymod(values) xor 1
        val sb = StringBuilder(lowerHrp.length + 1 + words.size + 6)
        sb.append(lowerHrp).append('1')
        for (w in words) sb.append(BECH32_CHARSET[w.toInt() and 0x1F])
        for (i in 0 until 6) sb.append(BECH32_CHARSET[(mod ushr (5 * (5 - i))) and 31])
        require(sb.length <= maxLen) { "Bech32 string exceeds maxLen $maxLen" }
        return sb.toString()
    }

    data class Bech32Decoded(val hrp: String, val data: ByteArray)

    fun bech32Decode(str: String, maxLen: Int = 5000): Bech32Decoded {
        require(str.length in 8..maxLen) { "Invalid bech32 length: ${str.length}" }
        var hasLower = false
        var hasUpper = false
        for (c in str) {
            require(c.code in 33..126) { "Invalid bech32 ASCII char" }
            if (c in 'a'..'z') hasLower = true
            if (c in 'A'..'Z') hasUpper = true
        }
        require(!(hasLower && hasUpper)) { "Mixed case bech32 string" }
        val lower = str.lowercase()
        val pos = lower.lastIndexOf('1')
        require(pos >= 1 && pos + 7 <= lower.length) { "Invalid bech32 separator position" }
        val hrp = lower.substring(0, pos)
        val dataPart = lower.substring(pos + 1)
        val words = IntArray(dataPart.length)
        for (i in dataPart.indices) {
            val code = dataPart[i].code
            val v = if (code < 128) BECH32_REV[code] else -1
            require(v >= 0) { "Invalid bech32 character '${dataPart[i]}'" }
            words[i] = v
        }
        val expanded = bech32HrpExpand(hrp)
        val check = IntArray(expanded.size + words.size)
        expanded.copyInto(check, 0)
        words.copyInto(check, expanded.size)
        require(bech32Polymod(check) == 1) { "Invalid bech32 checksum" }
        val payloadWords = ByteArray(words.size - 6) { words[it].toByte() }
        return Bech32Decoded(hrp = hrp, data = convertBits(payloadWords, 5, 8, pad = false))
    }

    // --- Minimal pure-Kotlin URL & query codec (avoids java.net.URL in commonMain) ---

    data class SimpleUrl(
        val scheme: String,
        val username: String,
        val password: String,
        val host: String,
        val hostname: String,
        val port: Int?,
        val path: String,
        val query: String,
        val fragment: String,
    )

    private val URL_REGEX = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$""")

    fun parseUrl(raw: String): SimpleUrl? {
        val m = URL_REGEX.matchEntire(raw.trim()) ?: return null
        val scheme = m.groupValues[1].lowercase()
        val authority = m.groupValues[2]
        if (authority.isEmpty()) return null
        val path = m.groupValues[3]
        val query = m.groupValues[4].removePrefix("?")
        val fragment = m.groupValues[5].removePrefix("#")

        val atIdx = authority.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authority.substring(0, atIdx) else ""
        val hostPort = if (atIdx >= 0) authority.substring(atIdx + 1) else authority
        if (hostPort.isEmpty()) return null

        val username: String
        val password: String
        if (userInfo.isNotEmpty()) {
            val cIdx = userInfo.indexOf(':')
            username = if (cIdx >= 0) userInfo.substring(0, cIdx) else userInfo
            password = if (cIdx >= 0) userInfo.substring(cIdx + 1) else ""
        } else {
            username = ""
            password = ""
        }

        val hostname: String
        val port: Int?
        if (hostPort.startsWith('[')) {
            val close = hostPort.indexOf(']')
            if (close < 0) return null
            hostname = hostPort.substring(0, close + 1).lowercase()
            val rest = hostPort.substring(close + 1)
            port = if (rest.startsWith(':')) rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            else if (rest.isEmpty()) null else return null
        } else {
            val colon = hostPort.lastIndexOf(':')
            if (colon >= 0) {
                hostname = hostPort.substring(0, colon).lowercase()
                val portStr = hostPort.substring(colon + 1)
                port = if (portStr.isEmpty()) null else portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            } else {
                hostname = hostPort.lowercase()
                port = null
            }
        }
        if (hostname.isEmpty() || hostname.any { it <= ' ' }) return null
        val defaultPort = when (scheme) {
            "http", "ws" -> 80
            "https", "wss" -> 443
            else -> null
        }
        val normalizedHost = if (port != null && port != defaultPort) "$hostname:$port" else hostname
        return SimpleUrl(scheme, username, password, normalizedHost, hostname, port, path, query, fragment)
    }

    fun encodeQueryComponent(s: String): String {
        val bytes = s.encodeToByteArray()
        val sb = StringBuilder(bytes.size)
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            when {
                b in 'A'.code..'Z'.code || b in 'a'.code..'z'.code || b in '0'.code..'9'.code ||
                    b == '-'.code || b == '_'.code || b == '.'.code || b == '~'.code -> sb.append(b.toChar())
                b == ' '.code -> sb.append('+')
                else -> {
                    sb.append('%')
                    sb.append(HEX_CHARS[b ushr 4].uppercaseChar())
                    sb.append(HEX_CHARS[b and 0x0F].uppercaseChar())
                }
            }
        }
        return sb.toString()
    }

    fun decodeQueryComponent(s: String): String {
        val out = ArrayList<Byte>(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '+' -> { out.add(' '.code.toByte()); i++ }
                c == '%' && i + 2 < s.length -> {
                    val hi = runCatching { hexDigit(s[i + 1]) }.getOrNull()
                    val lo = runCatching { hexDigit(s[i + 2]) }.getOrNull()
                    if (hi != null && lo != null) {
                        out.add(((hi shl 4) or lo).toByte())
                        i += 3
                    } else {
                        out.add(c.code.toByte()); i++
                    }
                }
                else -> {
                    val chBytes = c.toString().encodeToByteArray()
                    for (b in chBytes) out.add(b)
                    i++
                }
            }
        }
        return out.toByteArray().decodeToString()
    }

    fun parseQueryParams(query: String): List<Pair<String, String>> {
        if (query.isEmpty()) return emptyList()
        return query.split('&').filter { it.isNotEmpty() }.map { pair ->
            val eq = pair.indexOf('=')
            if (eq < 0) decodeQueryComponent(pair) to ""
            else decodeQueryComponent(pair.substring(0, eq)) to decodeQueryComponent(pair.substring(eq + 1))
        }
    }

    fun encodeQueryParams(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) -> "${encodeQueryComponent(k)}=${encodeQueryComponent(v)}" }
}
