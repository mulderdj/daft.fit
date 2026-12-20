package fit.daft.sync.phonelink

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/**
 * Direct Kotlin port of `KeystoreIdentity.java`.
 * Preserves exact Keystore alias `daftfit.phonelink.tls.v1` and EC P-256 self-signed
 * certificate semantics (key never leaves AndroidKeyStore).
 */
class KeystoreIdentity private constructor(
    val key: PrivateKey,
    val certificate: X509Certificate,
) {
    val fingerprint: ByteArray = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)

    fun fingerprintBase64Url(): String =
        Base64.encodeToString(fingerprint, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun serverContext(): SSLContext {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(arrayOf<KeyManager>(KeystoreKeyManager(key, certificate)), null, null)
        return ctx
    }

    private class KeystoreKeyManager(
        private val key: PrivateKey,
        private val cert: X509Certificate,
    ) : X509ExtendedKeyManager() {
        override fun chooseEngineServerAlias(t: String?, i: Array<Principal>?, e: SSLEngine?): String = ALIAS
        override fun chooseServerAlias(t: String?, i: Array<Principal>?, s: Socket?): String = ALIAS
        override fun getServerAliases(t: String?, i: Array<Principal>?): Array<String> = arrayOf(ALIAS)
        override fun chooseClientAlias(t: Array<String>?, i: Array<Principal>?, s: Socket?): String? = null
        override fun getClientAliases(t: String?, i: Array<Principal>?): Array<String>? = null
        override fun getCertificateChain(a: String?): Array<X509Certificate> = arrayOf(cert)
        override fun getPrivateKey(a: String?): PrivateKey = key
    }

    companion object {
        const val KEYSTORE: String = "AndroidKeyStore"
        const val ALIAS: String = "daftfit.phonelink.tls.v1"
        private const val DAY_MS: Long = 24L * 3600L * 1000L

        @Synchronized
        fun load(): KeystoreIdentity {
            val ks = KeyStore.getInstance(KEYSTORE)
            ks.load(null)
            if (ks.containsAlias(ALIAS)) {
                val cert = ks.getCertificate(ALIAS) as? X509Certificate
                val key = ks.getKey(ALIAS, null) as? PrivateKey
                if (cert != null && key != null && cert.notAfter.time > System.currentTimeMillis() + 30L * DAY_MS) {
                    return KeystoreIdentity(key, cert)
                }
                ks.deleteEntry(ALIAS)
            }
            val now = System.currentTimeMillis()
            val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
            gen.initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(
                        KeyProperties.DIGEST_NONE,
                        KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384,
                        KeyProperties.DIGEST_SHA512,
                    )
                    .setCertificateSubject(X500Principal("CN=daftfit-phone"))
                    .setCertificateSerialNumber(BigInteger.valueOf(now))
                    .setCertificateNotBefore(Date(now - DAY_MS))
                    .setCertificateNotAfter(Date(now + 5L * 365L * DAY_MS))
                    .build(),
            )
            gen.generateKeyPair()
            return KeystoreIdentity(
                key = ks.getKey(ALIAS, null) as PrivateKey,
                certificate = ks.getCertificate(ALIAS) as X509Certificate,
            )
        }
    }
}
