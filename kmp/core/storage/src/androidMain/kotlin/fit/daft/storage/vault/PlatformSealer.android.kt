package fit.daft.storage.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Direct Kotlin port of `android/app/src/main/java/fit/daft/app/KeyVaultPlugin.java`.
 *
 * Uses Android Keystore AES-256-GCM alias `daftfit.identity.wrap.v1` and exact
 * `base64(iv12 || ct || tag16)` envelope format (`Base64.NO_WRAP`).
 */
class AndroidKeystoreSealer : PlatformSealer {
    override val kind: String = "keystore"

    private fun resolveKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
        ks.load(null)
        if (ks.containsAlias(KEY_ALIAS)) {
            val entry = ks.getEntry(KEY_ALIAS, null)
            if (entry is KeyStore.SecretKeyEntry) {
                return entry.secretKey
            }
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override suspend fun isAvailable(): Boolean = runCatching {
        KeyStore.getInstance(KEYSTORE_PROVIDER).load(null)
        true
    }.getOrDefault(false)

    override suspend fun seal(plaintext: String): String {
        val packed = sealBytes(plaintext.toByteArray(StandardCharsets.UTF_8), resolveKey())
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    override suspend fun open(data: String): String {
        val packed = Base64.decode(data, Base64.NO_WRAP)
        val plain = openBytes(packed, resolveKey())
        return String(plain, StandardCharsets.UTF_8)
    }

    companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "daftfit.identity.wrap.v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        fun sealBytes(plaintext: ByteArray, key: SecretKey): ByteArray {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            require(iv != null && iv.size == IV_BYTES) { "Unexpected IV length" }
            val ct = cipher.doFinal(plaintext)
            return ByteBuffer.allocate(iv.size + ct.size).put(iv).put(ct).array()
        }

        fun openBytes(packed: ByteArray, key: SecretKey): ByteArray {
            require(packed.size > IV_BYTES + (TAG_BITS / 8)) { "Sealed key is too short" }
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES))
            return cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES)
        }
    }
}

actual object PlatformSealers {
    actual suspend fun available(): List<PlatformSealer> {
        val ks = AndroidKeystoreSealer()
        return if (ks.isAvailable()) listOf(ks) else emptyList()
    }
}
