package fit.daft.app.shared

import fit.daft.storage.vault.VaultKeyValue

/**
 * Rider view over the app-level vault storage, matching the web app's key layout
 * (`RiderBackupService.riderKeys`): the default rider uses bare keys, any other rider uses
 * `rider:<id>:<key>`. The default rider never sees other riders' prefixed keys, so switching
 * riders can't leak identity, connector sign-ins or share settings across riders.
 */
class RiderScopedVaultKeyValue(
    private val base: VaultKeyValue,
    val riderId: String,
) : VaultKeyValue {
    private val prefix: String? = if (riderId == DEFAULT_RIDER) null else "$RIDER_PREFIX$riderId:"

    private fun full(key: String): String = if (prefix == null) key else prefix + key

    override fun getItem(key: String): String? = base.getItem(full(key))

    override fun setItem(key: String, value: String) = base.setItem(full(key), value)

    override fun removeItem(key: String) = base.removeItem(full(key))

    override fun keys(): List<String> = base.keys().mapNotNull { k ->
        if (prefix == null) {
            k.takeUnless { it.startsWith(RIDER_PREFIX) }
        } else {
            k.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
        }
    }

    companion object {
        const val DEFAULT_RIDER: String = "default"
        const val RIDER_PREFIX: String = "rider:"
    }
}
