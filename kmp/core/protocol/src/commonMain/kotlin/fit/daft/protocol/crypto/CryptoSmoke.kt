package fit.daft.protocol.crypto

/** Result of a single runtime smoke verification check. */
data class CryptoSmokeResult(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

/**
 * Verifies platform crypto primitives (`secp256k1-kmp` JNI BIP-340 Schnorr +
 * lightweight BouncyCastle SHA-256 / SCrypt / X25519) without registering a
 * JCA security provider.
 */
expect object CryptoSmokeBackend {
    fun verifySecp256k1Schnorr(): CryptoSmokeResult
    fun verifyBouncyCastleLightweight(): CryptoSmokeResult
}
