package fit.daft.protocol.crypto

import fr.acinq.secp256k1.Secp256k1
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.SCrypt
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import java.security.Security

actual object CryptoSmokeBackend {
    private val testSecretKey = ByteArray(32) { (it + 1).toByte() }
    private val testMessage = ByteArray(32) { (0xA0 + it).toByte() }
    private val testAuxRand = ByteArray(32) { 0x42.toByte() }

    actual fun verifySecp256k1Schnorr(): CryptoSmokeResult = runCatching {
        val secp = Secp256k1.get()
        val pubkeyCompressed = secp.pubkeyCreate(testSecretKey)
        val xOnly = pubkeyCompressed.copyOfRange(1, 33)
        val sig = secp.signSchnorr(testMessage, testSecretKey, testAuxRand)
        val valid = secp.verifySchnorr(sig, testMessage, xOnly)
        val tamperedMsg = testMessage.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val rejectedTampered = !secp.verifySchnorr(sig, tamperedMsg, xOnly)
        require(valid) { "BIP-340 Schnorr signature failed verification" }
        require(rejectedTampered) { "Tampered message unexpectedly verified" }
        val hexPrefix = xOnly.take(6).joinToString("") { "%02x".format(it) }
        CryptoSmokeResult(
            name = "secp256k1-kmp JNI (BIP-340 Schnorr)",
            passed = true,
            detail = "xOnly=$hexPrefix... sig=${sig.size}B verified",
        )
    }.getOrElse { err ->
        CryptoSmokeResult(
            name = "secp256k1-kmp JNI (BIP-340 Schnorr)",
            passed = false,
            detail = "${err::class.simpleName}: ${err.message}",
        )
    }

    actual fun verifyBouncyCastleLightweight(): CryptoSmokeResult = runCatching {
        val isRobolectric = android.os.Build.FINGERPRINT == "robolectric"
        val providersBefore = Security.getProviders().map { it.name to it.javaClass.name }
        val bcProvider = Security.getProvider("BC")
        if (!isRobolectric) {
            require(bcProvider?.javaClass?.name != "org.bouncycastle.jce.provider.BouncyCastleProvider") {
                "External org.bouncycastle.jce.provider.BouncyCastleProvider must NOT be registered"
            }
        }

        // SHA-256 via lightweight digest API
        val sha = SHA256Digest()
        val input = "daft.fit-kmp-smoke".encodeToByteArray()
        sha.update(input, 0, input.size)
        val hash = ByteArray(sha.digestSize)
        sha.doFinal(hash, 0)
        require(hash.size == 32) { "Unexpected SHA-256 size ${hash.size}" }

        // SCrypt via lightweight generator API (small smoke N=16384 for fast check)
        val derived = SCrypt.generate("passphrase".encodeToByteArray(), ByteArray(16) { 7 }, 16384, 8, 1, 32)
        require(derived.size == 32) { "Unexpected SCrypt output size ${derived.size}" }
        derived.fill(0)

        // X25519 key agreement via lightweight params API
        val alice = X25519PrivateKeyParameters(ByteArray(32) { (it + 11).toByte() })
        val bob = X25519PrivateKeyParameters(ByteArray(32) { (it + 33).toByte() })
        val sharedA = ByteArray(32)
        val sharedB = ByteArray(32)
        alice.generateSecret(bob.generatePublicKey(), sharedA, 0)
        bob.generateSecret(alice.generatePublicKey(), sharedB, 0)
        require(sharedA.contentEquals(sharedB)) { "X25519 shared secret mismatch" }
        sharedA.fill(0)
        sharedB.fill(0)

        val providersAfter = Security.getProviders().map { it.name to it.javaClass.name }
        require(providersAfter == providersBefore) {
            "Lightweight BouncyCastle usage must not register JCA providers"
        }

        val hashPrefix = hash.take(6).joinToString("") { "%02x".format(it) }
        val envTag = if (isRobolectric) "robolectric" else "android"
        CryptoSmokeResult(
            name = "BouncyCastle lightweight (no external JCA provider)",
            passed = true,
            detail = "env=$envTag providersUnchanged=${providersAfter.size} sha256=$hashPrefix... scrypt+x25519 ok",
        )
    }.getOrElse { err ->
        CryptoSmokeResult(
            name = "BouncyCastle lightweight (no external JCA provider)",
            passed = false,
            detail = "${err::class.simpleName}: ${err.message}",
        )
    }
}
