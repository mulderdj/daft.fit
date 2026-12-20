package fit.daft.storage.vault

import com.sun.jna.platform.win32.Crypt32Util
import fit.daft.protocol.crypto.CryptoPrimitives
import org.freedesktop.secret.simple.SimpleCollection
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.util.Base64

private const val IV_BYTES = 12
private const val KEY_BYTES = 32
private const val SERVICE_ATTR = "service"
private const val SERVICE_NAME = "daft.fit"
private const val ACCOUNT_ATTR = "account"
private const val ACCOUNT_NAME = "identity-wrap.v1"

private fun isWindows(): Boolean =
    System.getProperty("os.name").orEmpty().lowercase().contains("win")

private fun isLinux(): Boolean =
    System.getProperty("os.name").orEmpty().lowercase().let { it.contains("linux") || it.contains("nix") }

/**
 * Desktop Linux Secret Service (D-Bus) sealer wrapping a 256-bit AES-GCM master key.
 *
 * Strictly refuses plaintext/unlocked fallback: in headless/CI environments with no
 * `DBUS_SESSION_BUS_ADDRESS` or keyring daemon, [isAvailable] returns `false` cleanly.
 */
class LinuxSecretServiceSealer : PlatformSealer {
    override val kind: String = "secret-service"

    private fun hasSessionBus(): Boolean =
        isLinux() && !System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()

    override suspend fun isAvailable(): Boolean {
        if (!hasSessionBus()) return false
        return runCatching {
            if (!SimpleCollection.isAvailable()) return@runCatching false
            SimpleCollection().use { collection ->
                !collection.isLocked || runCatching { collection.unlockWithUserPermission(); !collection.isLocked }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }

    private fun getOrCreateMasterKey(): ByteArray {
        val attrs = mapOf(SERVICE_ATTR to SERVICE_NAME, ACCOUNT_ATTR to ACCOUNT_NAME)
        return SimpleCollection().use { collection ->
            val items = collection.getItems(attrs)
            if (!items.isNullOrEmpty()) {
                val secret = collection.getSecret(items.first())
                if (secret != null && secret.isNotEmpty()) {
                    val decoded = Base64.getDecoder().decode(String(secret))
                    secret.fill('\u0000')
                    if (decoded.size == KEY_BYTES) return decoded
                    decoded.fill(0)
                }
            }
            val fresh = CryptoPrimitives.randomBytes(KEY_BYTES)
            val chars = Base64.getEncoder().encodeToString(fresh).toCharArray()
            try {
                collection.createItem("DAFT.fit Key Vault Master Key", CharBuffer.wrap(chars), attrs)
                fresh
            } finally {
                chars.fill('\u0000')
            }
        }
    }

    override suspend fun seal(plaintext: String): String {
        val key = getOrCreateMasterKey()
        val iv = CryptoPrimitives.randomBytes(IV_BYTES)
        try {
            val ct = CryptoPrimitives.aes256GcmEncrypt(
                plaintext = plaintext.toByteArray(StandardCharsets.UTF_8),
                key32 = key,
                nonce12 = iv,
            )
            val packed = ByteArray(iv.size + ct.size)
            iv.copyInto(packed, 0)
            ct.copyInto(packed, iv.size)
            return Base64.getEncoder().encodeToString(packed)
        } finally {
            key.fill(0)
            iv.fill(0)
        }
    }

    override suspend fun open(data: String): String {
        val packed = Base64.getDecoder().decode(data)
        require(packed.size > IV_BYTES + 16) { "Sealed data is too short" }
        val key = getOrCreateMasterKey()
        val iv = packed.copyOfRange(0, IV_BYTES)
        val ct = packed.copyOfRange(IV_BYTES, packed.size)
        try {
            val pt = CryptoPrimitives.aes256GcmDecrypt(
                ciphertextWithTag = ct,
                key32 = key,
                nonce12 = iv,
            )
            return String(pt, StandardCharsets.UTF_8)
        } finally {
            key.fill(0)
            iv.fill(0)
        }
    }
}

/**
 * Desktop Windows DPAPI sealer using JNA `Crypt32Util`.
 * Returns `isAvailable() == false` cleanly on non-Windows hosts.
 */
class WindowsDpapiSealer : PlatformSealer {
    override val kind: String = "dpapi"

    override suspend fun isAvailable(): Boolean {
        if (!isWindows()) return false
        return runCatching {
            val probe = "daft-probe".toByteArray(StandardCharsets.UTF_8)
            val enc = Crypt32Util.cryptProtectData(probe)
            val dec = Crypt32Util.cryptUnprotectData(enc)
            dec.contentEquals(probe)
        }.getOrDefault(false)
    }

    override suspend fun seal(plaintext: String): String {
        if (!isWindows()) throw KeyVaultError("no-sealer", "Windows DPAPI is unavailable on this OS")
        val enc = Crypt32Util.cryptProtectData(plaintext.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(enc)
    }

    override suspend fun open(data: String): String {
        if (!isWindows()) throw KeyVaultError("no-sealer", "Windows DPAPI is unavailable on this OS")
        val enc = Base64.getDecoder().decode(data)
        val dec = Crypt32Util.cryptUnprotectData(enc)
        return String(dec, StandardCharsets.UTF_8)
    }
}

actual object PlatformSealers {
    actual suspend fun available(): List<PlatformSealer> {
        val candidates = when {
            isWindows() -> listOf(WindowsDpapiSealer())
            isLinux() -> listOf(LinuxSecretServiceSealer())
            else -> emptyList()
        }
        return candidates.filter { it.isAvailable() }
    }
}
