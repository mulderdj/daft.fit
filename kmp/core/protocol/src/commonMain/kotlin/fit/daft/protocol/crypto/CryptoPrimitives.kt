package fit.daft.protocol.crypto

/**
 * Minimal platform-backed cryptographic primitives for `:core:protocol`.
 * Implementations must NOT register `BouncyCastleProvider` via `Security.addProvider(...)`
 * and must zero sensitive intermediate buffers in `finally` blocks.
 */
expect object CryptoPrimitives {
    fun randomBytes(size: Int): ByteArray
    fun currentEpochSeconds(): Long

    fun sha256(data: ByteArray): ByteArray
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray
    fun hkdfExtractSha256(salt: ByteArray, ikm: ByteArray): ByteArray
    fun hkdfExpandSha256(prk: ByteArray, info: ByteArray, length: Int): ByteArray
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray

    fun secp256k1SecKeyVerify(secretKey: ByteArray): Boolean
    fun secp256k1PubkeyXOnly(secretKey: ByteArray): ByteArray
    fun secp256k1SignSchnorr(msg32: ByteArray, secretKey32: ByteArray, auxRand32: ByteArray? = null): ByteArray
    fun secp256k1VerifySchnorr(sig64: ByteArray, msg32: ByteArray, pubkeyXOnly32: ByteArray): Boolean

    /**
     * Raw secp256k1 ECDH x-coordinate for NIP-44 v2.
     * MUST use `pubKeyTweakMul(0x02 || peerPubkeyXOnly, secretKey)[1..32]`, NOT hashed `Secp256k1.ecdh()`.
     */
    fun secp256k1EcdhX(secretKey32: ByteArray, peerPubkeyXOnly32: ByteArray): ByteArray

    fun x25519GeneratePrivateKey(): ByteArray
    fun x25519PublicKey(privateKey32: ByteArray): ByteArray
    fun x25519SharedSecret(privateKey32: ByteArray, peerPublicKey32: ByteArray): ByteArray

    fun aes256GcmEncrypt(plaintext: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray? = null): ByteArray
    fun aes256GcmDecrypt(ciphertextWithTag: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray? = null): ByteArray

    fun chacha20IetfXor(input: ByteArray, key32: ByteArray, nonce12: ByteArray): ByteArray
    fun chacha20Poly1305Encrypt(plaintext: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray? = null): ByteArray
    fun chacha20Poly1305Decrypt(ciphertextWithTag: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray? = null): ByteArray

    fun scrypt(passwordUtf8: ByteArray, salt: ByteArray, n: Int, r: Int, p: Int, dkLen: Int): ByteArray
    fun normalizeNfkc(input: String): String

    fun gzipCompress(data: ByteArray): ByteArray
    fun gzipDecompress(data: ByteArray): ByteArray
}
