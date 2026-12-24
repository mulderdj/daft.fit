package fit.daft.protocol.crypto

/**
 * Pure-Kotlin NIP-44 v2 encryption & decryption over [CryptoPrimitives]:
 * - Raw secp256k1 ECDH x-coordinate (via `pubKeyTweakMul`)
 * - HKDF-Extract(salt="nip44-v2", ikm=sharedX)
 * - HKDF-Expand(prk=conversationKey, info=nonce32, len=76)
 * - ChaCha20 IETF (12-byte nonce) + HMAC-SHA256(hmacKey, nonce32 || ct)
 */
object Nip44 {
    private const val VERSION: Byte = 2
    private const val MIN_PLAINTEXT_SIZE = 1
    private const val MAX_PLAINTEXT_SIZE = 65535
    private const val MIN_B64_LEN = 132
    private const val MAX_B64_LEN = 87472
    private const val MIN_DECODED_LEN = 99
    private const val MAX_DECODED_LEN = 65603
    private val SALT = "nip44-v2".encodeToByteArray()

    fun getConversationKey(privKey32: ByteArray, peerPubkeyHex: String): ByteArray {
        val peerXOnly = ByteEncoding.hexToBytes(peerPubkeyHex.lowercase())
        val sharedX = CryptoPrimitives.secp256k1EcdhX(privKey32, peerXOnly)
        return try {
            CryptoPrimitives.hkdfExtractSha256(SALT, sharedX)
        } finally {
            sharedX.fill(0)
        }
    }

    fun calcPaddedLen(unpaddedLen: Int): Int {
        require(unpaddedLen in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) { "Invalid plaintext length: $unpaddedLen" }
        if (unpaddedLen <= 32) return 32
        val nextPower = 1 shl (32 - (unpaddedLen - 1).countLeadingZeroBits())
        val chunk = if (nextPower <= 256) 32 else nextPower / 8
        return chunk * (((unpaddedLen - 1) / chunk) + 1)
    }

    fun pad(plaintext: String): ByteArray {
        val unpadded = plaintext.encodeToByteArray()
        require(unpadded.size in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) { "Invalid plaintext length: ${unpadded.size}" }
        val paddedLen = calcPaddedLen(unpadded.size)
        val out = ByteArray(2 + paddedLen)
        out[0] = ((unpadded.size ushr 8) and 0xFF).toByte()
        out[1] = (unpadded.size and 0xFF).toByte()
        unpadded.copyInto(out, destinationOffset = 2)
        return out
    }

    fun unpad(padded: ByteArray): String {
        require(padded.size >= 34) { "Invalid padded payload length: ${padded.size}" }
        val unpaddedLen = ((padded[0].toInt() and 0xFF) shl 8) or (padded[1].toInt() and 0xFF)
        require(unpaddedLen in MIN_PLAINTEXT_SIZE..MAX_PLAINTEXT_SIZE) { "Invalid unpadded length: $unpaddedLen" }
        require(padded.size == 2 + calcPaddedLen(unpaddedLen)) { "Invalid padding length" }
        for (i in (2 + unpaddedLen) until padded.size) {
            require(padded[i].toInt() == 0) { "Non-zero padding byte" }
        }
        return padded.decodeToString(startIndex = 2, endIndex = 2 + unpaddedLen)
    }

    private data class MessageKeys(val chachaKey: ByteArray, val chachaNonce: ByteArray, val hmacKey: ByteArray) {
        fun zero() {
            chachaKey.fill(0)
            chachaNonce.fill(0)
            hmacKey.fill(0)
        }
    }

    private fun getMessageKeys(conversationKey32: ByteArray, nonce32: ByteArray): MessageKeys {
        require(conversationKey32.size == 32) { "Invalid conversation key length" }
        require(nonce32.size == 32) { "Invalid nonce length" }
        val expanded = CryptoPrimitives.hkdfExpandSha256(conversationKey32, nonce32, 76)
        return try {
            MessageKeys(
                chachaKey = expanded.copyOfRange(0, 32),
                chachaNonce = expanded.copyOfRange(32, 44),
                hmacKey = expanded.copyOfRange(44, 76),
            )
        } finally {
            expanded.fill(0)
        }
    }

    fun encrypt(
        plaintext: String,
        conversationKey32: ByteArray,
        nonce32: ByteArray = CryptoPrimitives.randomBytes(32),
    ): String {
        val keys = getMessageKeys(conversationKey32, nonce32)
        val padded = pad(plaintext)
        return try {
            val ct = CryptoPrimitives.chacha20IetfXor(padded, keys.chachaKey, keys.chachaNonce)
            val macInput = ByteEncoding.concatBytes(nonce32, ct)
            val mac = CryptoPrimitives.hmacSha256(keys.hmacKey, macInput)
            val out = ByteArray(1 + 32 + ct.size + 32)
            out[0] = VERSION
            nonce32.copyInto(out, 1)
            ct.copyInto(out, 33)
            mac.copyInto(out, 33 + ct.size)
            ByteEncoding.bytesToBase64(out)
        } finally {
            keys.zero()
            padded.fill(0)
        }
    }

    fun decrypt(payload: String, conversationKey32: ByteArray): String {
        if (payload.isEmpty() || payload[0] == '#') {
            throw IllegalArgumentException("Unsupported NIP-44 payload version")
        }
        require(payload.length in MIN_B64_LEN..MAX_B64_LEN) { "Invalid NIP-44 payload length" }
        val data = ByteEncoding.base64ToBytes(payload)
        require(data.size in MIN_DECODED_LEN..MAX_DECODED_LEN) { "Invalid decoded NIP-44 length" }
        require(data[0] == VERSION) { "Unsupported NIP-44 version: ${data[0]}" }

        val nonce32 = data.copyOfRange(1, 33)
        val ct = data.copyOfRange(33, data.size - 32)
        val mac = data.copyOfRange(data.size - 32, data.size)

        val keys = getMessageKeys(conversationKey32, nonce32)
        var padded: ByteArray? = null
        return try {
            val expectedMac = CryptoPrimitives.hmacSha256(keys.hmacKey, ByteEncoding.concatBytes(nonce32, ct))
            if (!ByteEncoding.constantTimeEquals(expectedMac, mac)) {
                throw IllegalArgumentException("Invalid NIP-44 MAC")
            }
            padded = CryptoPrimitives.chacha20IetfXor(ct, keys.chachaKey, keys.chachaNonce)
            unpad(padded)
        } finally {
            keys.zero()
            padded?.fill(0)
        }
    }
}
