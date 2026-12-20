package fit.daft.sync.identity

import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.KeyVaultOpenResult
import fit.daft.storage.vault.PlatformSealer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class IdentityLockedException(
    val code: String, // "locked" | "no-sealer"
    message: String,
) : RuntimeException(message)

enum class VaultStatus {
    UNLOCKING,
    READY,
    LOCKED,
    NO_SEALER,
}

data class DaftIdentity(
    val secretKey: ByteArray,
    val secretKeyHex: String,
    val pubkey: String,
    val createdAt: Long,
) {
    fun wipe() {
        secretKey.fill(0)
    }

    override fun equals(other: Any?): Boolean =
        other is DaftIdentity &&
            secretKey.contentEquals(other.secretKey) &&
            secretKeyHex == other.secretKeyHex &&
            pubkey == other.pubkey &&
            createdAt == other.createdAt

    override fun hashCode(): Int {
        var result = secretKey.contentHashCode()
        result = 31 * result + pubkey.hashCode()
        result = 31 * result + createdAt.hashCode()
        return result
    }
}

/**
 * Manages the rider's Nostr identity sealed at rest via [KeyVault], plus NIP-49
 * backup export and Recover Account import.
 *
 * Fresh identity creation always passes `writePlaintextFirst = true` to [KeyVault.setSecret]
 * so a sealing failure can never lose a newly generated key; replacing an existing identity
 * archives the old one to `<key>.replaced.<ts>`.
 *
 * Ported from `src/daft-backend/backend.js` and `src/daft-backend/index.js`.
 */
class DaftIdentityManager(
    private val vault: KeyVault,
    private val storageKey: () -> String = { STORAGE_KEY_IDENTITY },
    private val maxLogN: () -> Int = { Nip49.MAX_LOG_N },
    private val clockMs: () -> Long = { currentTimeMillisCompat() },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private var unlocked: Boolean = false
    private var creating: Boolean = false
    var vaultStatus: VaultStatus = VaultStatus.UNLOCKING
        private set

    fun isIdentitySecretKey(key: String): Boolean =
        key == STORAGE_KEY_IDENTITY || key.endsWith(":$STORAGE_KEY_IDENTITY")

    fun getIdentity(): DaftIdentity? {
        val raw = vault.getItem(storageKey()) ?: return null
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val hex = obj["secretKeyHex"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: return null
            if (!ProtocolValidation.isSha256Hex(hex)) return null
            val sk = ByteEncoding.hexToBytes(hex)
            val pk = Nip01.derivePublicKey(sk)
            val storedPk = obj["pubkey"]?.jsonPrimitive?.contentOrNull
            if (storedPk != null && storedPk != pk) {
                sk.fill(0)
                return null
            }
            val createdAt = obj["createdAt"]?.jsonPrimitive?.longOrNull ?: clockMs()
            DaftIdentity(secretKey = sk, secretKeyHex = hex, pubkey = pk, createdAt = createdAt)
        }.getOrNull()
    }

    /** Reads only the public key beside the secret without touching secret material. */
    fun publicKey(): String? {
        val raw = vault.getItem(storageKey()) ?: return null
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj["pubkey"]?.jsonPrimitive?.contentOrNull?.takeIf { ProtocolValidation.isPubkeyHex(it) }
        }.getOrNull()
    }

    fun isLocked(): Boolean = (!unlocked && !creating) || vault.isLocked(storageKey())

    fun ensureIdentity(): DaftIdentity {
        getIdentity()?.let { return it }
        if (vault.isLocked(storageKey())) {
            throw IdentityLockedException(
                code = "locked",
                message = "Your account key is locked: restart the app and try again",
            )
        }
        throw IdentityLockedException(
            code = "no-sealer",
            message = "Your account key is locked or secure key storage is unavailable on this device",
        )
    }

    /**
     * Returns the opened identity or generates and seals a fresh one using
     * `writePlaintextFirst = true` when no identity exists yet.
     */
    suspend fun ensureIdentityAsync(): DaftIdentity {
        getIdentity()?.let { return it }
        if (vault.isLocked(storageKey())) {
            throw IdentityLockedException(
                code = "locked",
                message = "Your account key is locked: restart the app and try again",
            )
        }
        val generated = Nip01.generateIdentity()
        return try {
            creating = true
            val saved = setSecretKey(generated.secretKey, writePlaintextFirst = true)
            vaultStatus = VaultStatus.READY
            saved
        } finally {
            creating = false
            generated.secretKey.fill(0)
        }
    }

    suspend fun setSecretKey(secretKey: ByteArray, writePlaintextFirst: Boolean = false): DaftIdentity {
        require(secretKey.size == 32) { "Secret key must be 32 bytes" }
        val skCopy = secretKey.copyOf()
        val hex = ByteEncoding.bytesToHex(skCopy)
        val pk = Nip01.derivePublicKey(skCopy)
        val createdAt = clockMs()
        val recordJson = json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("secretKeyHex", hex)
                put("pubkey", pk)
                put("createdAt", createdAt)
            },
        )
        vault.setSecret(storageKey(), recordJson, writePlaintextFirst = writePlaintextFirst)
        if (vaultStatus != VaultStatus.READY) {
            vaultStatus = VaultStatus.READY
        }
        return DaftIdentity(secretKey = skCopy, secretKeyHex = hex, pubkey = pk, createdAt = createdAt)
    }

    /** Opens sealed device & rider keys at startup, creating a new rider key only when absent. */
    suspend fun unlockIdentity(
        sealers: List<PlatformSealer>,
        deviceKeyStorageKey: String = DEVICE_KEY_NAME,
    ): KeyVaultOpenResult {
        try {
            vault.useSealers(sealers)
            vault.open(deviceKeyStorageKey)
            val result = vault.open(storageKey())
            vaultStatus = when (result) {
                KeyVaultOpenResult.OPENED, KeyVaultOpenResult.SEALED -> VaultStatus.READY
                KeyVaultOpenResult.LOCKED -> VaultStatus.LOCKED
                KeyVaultOpenResult.UNSEALED -> VaultStatus.NO_SEALER
                KeyVaultOpenResult.NONE -> {
                    if (vault.kind == "none") {
                        VaultStatus.NO_SEALER
                    } else {
                        try {
                            creating = true
                            ensureIdentityAsync().wipe()
                            VaultStatus.READY
                        } catch (_: Throwable) {
                            VaultStatus.NO_SEALER
                        } finally {
                            creating = false
                        }
                    }
                }
            }
            return result
        } finally {
            unlocked = true
        }
    }

    fun exportBackup(password: String, logN: Int = Nip49.DEFAULT_LOG_N): String {
        val id = ensureIdentity()
        return try {
            Nip49.encryptSecretKey(id.secretKey, password, logN)
        } finally {
            id.wipe()
        }
    }

    /**
     * Recover Account: decrypts a NIP-49 `ncryptsec1` and saves it via [KeyVault],
     * automatically archiving any prior identity to `<key>.replaced.<ts>`.
     */
    suspend fun importBackup(
        ncryptsec: String,
        password: String,
        maxLogNOverride: Int? = null,
    ): DaftIdentity {
        val cap = maxLogNOverride ?: maxLogN()
        val decrypted = Nip49.decryptSecretKey(ncryptsec, password, maxLogN = cap)
        return try {
            setSecretKey(decrypted.secretKey, writePlaintextFirst = false)
        } finally {
            decrypted.secretKey.fill(0)
        }
    }

    companion object {
        const val STORAGE_KEY_IDENTITY: String = "daftfit:nostr:identity.v1"
        const val DEVICE_KEY_NAME: String = "daftfit:device:identity.v1"
    }
}

internal fun currentTimeMillisCompat(): Long =
    fit.daft.protocol.crypto.CryptoPrimitives.currentEpochSeconds() * 1000L
