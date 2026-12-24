package fit.daft.protocol.crypto

enum class Nip49ErrorCode {
    EMPTY_PASSWORD,
    INVALID_SECRET_KEY,
    INVALID_NCRYPTSEC,
    UNSUPPORTED_LOG_N,
    DECRYPT_FAILED,
}

class Nip49Exception(val code: Nip49ErrorCode, message: String) : IllegalArgumentException(message)

data class Nip49Header(val version: Int, val logN: Int)
data class DecryptedIdentity(val secretKey: ByteArray, val pubkey: String)

/**
 * Pure-Kotlin NIP-49 (`ncryptsec1...`) implementation ported from `src/daft-protocol/nip49.ts`:
 * NFKC passphrase normalization + scrypt + XChaCha20-Poly1305 (HChaCha20 + IETF ChaCha20-Poly1305)
 * with 1-byte key security AAD and zeroing of all key/passphrase buffers in `finally`.
 */
object Nip49 {
    const val NCRYPTSEC_PREFIX: String = "ncryptsec1"
    const val DEFAULT_LOG_N: Int = 16
    const val MIN_LOG_N: Int = 16
    const val MOBILE_MAX_LOG_N: Int = 18
    const val MAX_LOG_N: Int = 20
    const val KEY_SECURITY_UNTRACKED: Byte = 0x02
    const val MIN_BACKUP_PASSWORD_LENGTH: Int = 8
    private const val VERSION: Byte = 0x02
    private const val BECH32_MAX_LEN: Int = 5000

    fun normalizePasswordNfkc(password: String): String = CryptoPrimitives.normalizeNfkc(password)

    fun inspectNcryptsecHeader(ncryptsec: String): Nip49Header {
        val trimmed = ncryptsec.trim()
        if (!trimmed.startsWith(NCRYPTSEC_PREFIX)) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "Encrypted key must start with \"$NCRYPTSEC_PREFIX\"")
        }
        val decoded = try {
            ByteEncoding.bech32Decode(trimmed, BECH32_MAX_LEN)
        } catch (e: Throwable) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "Invalid NIP-49 backup string: ${e.message}")
        }
        if (decoded.hrp != "ncryptsec") {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "Invalid NIP-49 prefix \"${decoded.hrp}\"")
        }
        if (decoded.data.size < 2) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "NIP-49 payload is too short")
        }
        val version = decoded.data[0].toInt() and 0xFF
        val logN = decoded.data[1].toInt() and 0xFF
        if (version != 2) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "Unsupported NIP-49 version $version")
        }
        return Nip49Header(version = version, logN = logN)
    }

    fun encryptSecretKey(
        secretKey: ByteArray,
        password: String,
        logN: Int = DEFAULT_LOG_N,
        keySecurity: Byte = KEY_SECURITY_UNTRACKED,
        salt16: ByteArray = CryptoPrimitives.randomBytes(16),
        nonce24: ByteArray = CryptoPrimitives.randomBytes(24),
    ): String {
        if (secretKey.size != 32) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_SECRET_KEY, "Secret key must be 32 bytes")
        }
        if (password.isEmpty()) {
            throw Nip49Exception(Nip49ErrorCode.EMPTY_PASSWORD, "Backup password must not be empty")
        }
        if (logN !in MIN_LOG_N..MAX_LOG_N) {
            throw Nip49Exception(Nip49ErrorCode.UNSUPPORTED_LOG_N, "NIP-49 logN must be between $MIN_LOG_N and $MAX_LOG_N")
        }
        require(salt16.size == 16) { "Expected 16-byte salt" }
        require(nonce24.size == 24) { "Expected 24-byte nonce" }

        val pwBytes = normalizePasswordNfkc(password).encodeToByteArray()
        var scryptKey: ByteArray? = null
        var subkey: ByteArray? = null
        return try {
            scryptKey = CryptoPrimitives.scrypt(pwBytes, salt16, 1 shl logN, 8, 1, 32)
            subkey = ByteEncoding.hchacha20(scryptKey, nonce24.copyOfRange(0, 16))
            val ietfNonce = ByteArray(12)
            nonce24.copyInto(ietfNonce, destinationOffset = 4, startIndex = 16, endIndex = 24)
            val aad = byteArrayOf(keySecurity)
            val ctWithTag = CryptoPrimitives.chacha20Poly1305Encrypt(secretKey, subkey, ietfNonce, aad)
            val payload = ByteArray(1 + 1 + 16 + 24 + 1 + ctWithTag.size)
            payload[0] = VERSION
            payload[1] = logN.toByte()
            salt16.copyInto(payload, 2)
            nonce24.copyInto(payload, 18)
            payload[42] = keySecurity
            ctWithTag.copyInto(payload, 43)
            ByteEncoding.bech32Encode("ncryptsec", payload, BECH32_MAX_LEN)
        } finally {
            pwBytes.fill(0)
            scryptKey?.fill(0)
            subkey?.fill(0)
        }
    }

    fun decryptSecretKey(
        ncryptsec: String,
        password: String,
        maxLogN: Int = MAX_LOG_N,
    ): DecryptedIdentity {
        val trimmed = ncryptsec.trim()
        if (!trimmed.startsWith(NCRYPTSEC_PREFIX)) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "Encrypted key must start with \"$NCRYPTSEC_PREFIX\"")
        }
        if (password.isEmpty()) {
            throw Nip49Exception(Nip49ErrorCode.EMPTY_PASSWORD, "Backup password must not be empty")
        }
        val header = inspectNcryptsecHeader(trimmed)
        val cap = minOf(maxLogN, MAX_LOG_N)
        if (header.logN !in MIN_LOG_N..cap) {
            throw Nip49Exception(Nip49ErrorCode.UNSUPPORTED_LOG_N, "NIP-49 logN must be between $MIN_LOG_N and $cap (got ${header.logN})")
        }
        val decoded = ByteEncoding.bech32Decode(trimmed, BECH32_MAX_LEN)
        val data = decoded.data
        if (data.size != 91) {
            throw Nip49Exception(Nip49ErrorCode.INVALID_NCRYPTSEC, "Invalid NIP-49 payload size: ${data.size}")
        }
        val salt16 = data.copyOfRange(2, 18)
        val nonce24 = data.copyOfRange(18, 42)
        val keySecurity = data[42]
        val ctWithTag = data.copyOfRange(43, 91)

        val pwBytes = normalizePasswordNfkc(password).encodeToByteArray()
        var scryptKey: ByteArray? = null
        var subkey: ByteArray? = null
        return try {
            scryptKey = CryptoPrimitives.scrypt(pwBytes, salt16, 1 shl header.logN, 8, 1, 32)
            subkey = ByteEncoding.hchacha20(scryptKey, nonce24.copyOfRange(0, 16))
            val ietfNonce = ByteArray(12)
            nonce24.copyInto(ietfNonce, destinationOffset = 4, startIndex = 16, endIndex = 24)
            val aad = byteArrayOf(keySecurity)
            val rawSecret = try {
                CryptoPrimitives.chacha20Poly1305Decrypt(ctWithTag, subkey, ietfNonce, aad)
            } catch (e: Throwable) {
                throw Nip49Exception(Nip49ErrorCode.DECRYPT_FAILED, "Failed to decrypt NIP-49 backup: ${e.message}")
            }
            if (rawSecret.size != 32) {
                rawSecret.fill(0)
                throw Nip49Exception(Nip49ErrorCode.DECRYPT_FAILED, "Decrypted payload is not 32 bytes")
            }
            val pubkey = Nip01.derivePublicKey(rawSecret)
            DecryptedIdentity(secretKey = rawSecret, pubkey = pubkey)
        } finally {
            pwBytes.fill(0)
            scryptKey?.fill(0)
            subkey?.fill(0)
        }
    }
}
