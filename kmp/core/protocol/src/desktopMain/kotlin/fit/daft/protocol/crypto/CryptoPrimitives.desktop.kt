package fit.daft.protocol.crypto

import fr.acinq.secp256k1.Secp256k1
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.SCrypt
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.text.Normalizer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Desktop JVM actual implementation using `secp256k1-kmp` and lightweight
 * `org.bouncycastle.crypto.*` APIs directly (no JCA provider registration).
 */
actual object CryptoPrimitives {
    private val rng = SecureRandom()

    actual fun randomBytes(size: Int): ByteArray {
        require(size >= 0) { "randomBytes size must be non-negative" }
        return ByteArray(size).also { rng.nextBytes(it) }
    }

    actual fun currentEpochSeconds(): Long = System.currentTimeMillis() / 1000L

    actual fun sha256(data: ByteArray): ByteArray {
        val digest = SHA256Digest()
        digest.update(data, 0, data.size)
        return ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }
    }

    actual fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val hmac = HMac(SHA256Digest())
        val keyParam = KeyParameter(key)
        hmac.init(keyParam)
        hmac.update(data, 0, data.size)
        return ByteArray(hmac.macSize).also { hmac.doFinal(it, 0) }
    }

    actual fun hkdfExtractSha256(salt: ByteArray, ikm: ByteArray): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        return hmacSha256(actualSalt, ikm)
    }

    actual fun hkdfExpandSha256(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters.skipExtractParameters(prk, info))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }

    actual fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, info))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }

    actual fun secp256k1SecKeyVerify(secretKey: ByteArray): Boolean =
        secretKey.size == 32 && Secp256k1.get().secKeyVerify(secretKey)

    actual fun secp256k1PubkeyXOnly(secretKey: ByteArray): ByteArray {
        require(secretKey.size == 32) { "Expected 32-byte secret key" }
        val compressed = Secp256k1.get().pubkeyCreate(secretKey)
        return try {
            compressed.copyOfRange(1, 33)
        } finally {
            compressed.fill(0)
        }
    }

    actual fun secp256k1SignSchnorr(msg32: ByteArray, secretKey32: ByteArray, auxRand32: ByteArray?): ByteArray {
        require(msg32.size == 32) { "Expected 32-byte message hash" }
        require(secretKey32.size == 32) { "Expected 32-byte secret key" }
        val aux = auxRand32 ?: randomBytes(32)
        return try {
            Secp256k1.get().signSchnorr(msg32, secretKey32, aux)
        } finally {
            if (auxRand32 == null) aux.fill(0)
        }
    }

    actual fun secp256k1VerifySchnorr(sig64: ByteArray, msg32: ByteArray, pubkeyXOnly32: ByteArray): Boolean {
        if (sig64.size != 64 || msg32.size != 32 || pubkeyXOnly32.size != 32) return false
        return try {
            Secp256k1.get().verifySchnorr(sig64, msg32, pubkeyXOnly32)
        } catch (_: Throwable) {
            false
        }
    }

    actual fun secp256k1EcdhX(secretKey32: ByteArray, peerPubkeyXOnly32: ByteArray): ByteArray {
        require(secretKey32.size == 32) { "Expected 32-byte secret key" }
        require(peerPubkeyXOnly32.size == 32) { "Expected 32-byte x-only peer pubkey" }
        val compressedPeer = ByteArray(33)
        compressedPeer[0] = 0x02
        peerPubkeyXOnly32.copyInto(compressedPeer, destinationOffset = 1)
        var point: ByteArray? = null
        return try {
            point = Secp256k1.get().pubKeyTweakMul(compressedPeer, secretKey32)
            point.copyOfRange(1, 33)
        } finally {
            compressedPeer.fill(0)
            point?.fill(0)
        }
    }

    actual fun x25519GeneratePrivateKey(): ByteArray = X25519PrivateKeyParameters(rng).encoded

    actual fun x25519PublicKey(privateKey32: ByteArray): ByteArray {
        require(privateKey32.size == 32) { "Expected 32-byte X25519 private key" }
        return X25519PrivateKeyParameters(privateKey32, 0).generatePublicKey().encoded
    }

    actual fun x25519SharedSecret(privateKey32: ByteArray, peerPublicKey32: ByteArray): ByteArray {
        require(privateKey32.size == 32) { "Expected 32-byte X25519 private key" }
        require(peerPublicKey32.size == 32) { "Expected 32-byte X25519 public key" }
        val priv = X25519PrivateKeyParameters(privateKey32, 0)
        val pub = X25519PublicKeyParameters(peerPublicKey32, 0)
        val secret = ByteArray(32)
        priv.generateSecret(pub, secret, 0)
        var orAcc = 0
        for (b in secret) orAcc = orAcc or b.toInt()
        if (orAcc == 0) {
            secret.fill(0)
            throw IllegalArgumentException("X25519 shared secret is all zeros (low-order public key)")
        }
        return secret
    }

    actual fun aes256GcmEncrypt(plaintext: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray?): ByteArray {
        require(key32.size == 32) { "Expected 32-byte AES-256 key" }
        require(nonce12.size == 12) { "Expected 12-byte AES-GCM nonce" }
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        cipher.init(true, AEADParameters(KeyParameter(key32), 128, nonce12, aad ?: ByteArray(0)))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    actual fun aes256GcmDecrypt(ciphertextWithTag: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray?): ByteArray {
        require(key32.size == 32) { "Expected 32-byte AES-256 key" }
        require(nonce12.size == 12) { "Expected 12-byte AES-GCM nonce" }
        require(ciphertextWithTag.size >= 16) { "Ciphertext shorter than 16-byte GCM tag" }
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        cipher.init(false, AEADParameters(KeyParameter(key32), 128, nonce12, aad ?: ByteArray(0)))
        val out = ByteArray(cipher.getOutputSize(ciphertextWithTag.size))
        var len = cipher.processBytes(ciphertextWithTag, 0, ciphertextWithTag.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    actual fun chacha20IetfXor(input: ByteArray, key32: ByteArray, nonce12: ByteArray): ByteArray {
        require(key32.size == 32) { "Expected 32-byte ChaCha20 key" }
        require(nonce12.size == 12) { "Expected 12-byte ChaCha20 nonce" }
        val engine = ChaCha7539Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key32), nonce12))
        return ByteArray(input.size).also { out ->
            engine.processBytes(input, 0, input.size, out, 0)
        }
    }

    actual fun chacha20Poly1305Encrypt(plaintext: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray?): ByteArray {
        require(key32.size == 32) { "Expected 32-byte key" }
        require(nonce12.size == 12) { "Expected 12-byte nonce" }
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key32), 128, nonce12, aad ?: ByteArray(0)))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        var len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    actual fun chacha20Poly1305Decrypt(ciphertextWithTag: ByteArray, key32: ByteArray, nonce12: ByteArray, aad: ByteArray?): ByteArray {
        require(key32.size == 32) { "Expected 32-byte key" }
        require(nonce12.size == 12) { "Expected 12-byte nonce" }
        require(ciphertextWithTag.size >= 16) { "Ciphertext shorter than 16-byte Poly1305 tag" }
        val cipher = ChaCha20Poly1305()
        cipher.init(false, AEADParameters(KeyParameter(key32), 128, nonce12, aad ?: ByteArray(0)))
        val out = ByteArray(cipher.getOutputSize(ciphertextWithTag.size))
        var len = cipher.processBytes(ciphertextWithTag, 0, ciphertextWithTag.size, out, 0)
        len += cipher.doFinal(out, len)
        return if (len == out.size) out else out.copyOf(len)
    }

    actual fun scrypt(passwordUtf8: ByteArray, salt: ByteArray, n: Int, r: Int, p: Int, dkLen: Int): ByteArray =
        SCrypt.generate(passwordUtf8, salt, n, r, p, dkLen)

    actual fun normalizeNfkc(input: String): String =
        Normalizer.normalize(input, Normalizer.Form.NFKC)

    actual fun gzipCompress(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    actual fun gzipDecompress(data: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
}
