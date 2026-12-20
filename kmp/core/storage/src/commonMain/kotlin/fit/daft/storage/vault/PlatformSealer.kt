package fit.daft.storage.vault

/**
 * Encrypts and decrypts secret strings using a platform-protected key that the
 * application never stores in plaintext.
 */
interface PlatformSealer {
    val kind: String
    suspend fun isAvailable(): Boolean
    suspend fun seal(plaintext: String): String
    suspend fun open(data: String): String
}

/**
 * Simple synchronous key-value backend used by [KeyVault] and [ConnectorVault]
 * (matches `KeyValue` in `src/storage/key-vault.js`).
 */
interface VaultKeyValue {
    fun getItem(key: String): String?
    fun setItem(key: String, value: String)
    fun removeItem(key: String)
    fun keys(): List<String>
}

class InMemoryVaultKeyValue : VaultKeyValue {
    private val map = LinkedHashMap<String, String>()
    override fun getItem(key: String): String? = map[key]
    override fun setItem(key: String, value: String) {
        map[key] = value
    }

    override fun removeItem(key: String) {
        map.remove(key)
    }

    override fun keys(): List<String> = map.keys.toList()
}

expect object PlatformSealers {
    suspend fun available(): List<PlatformSealer>
}
