package fit.daft.app

import android.content.Context
import android.content.SharedPreferences
import fit.daft.storage.vault.VaultKeyValue

/**
 * App-level vault storage on Android. Secrets in it are already sealed by the Keystore
 * (`daftfit.identity.wrap.v1`) before they reach this layer; this store only persists envelopes.
 * Writes use commit() so a sealed identity is on disk before the call returns (crash safety).
 */
class SharedPreferencesVaultKeyValue(
    private val prefs: SharedPreferences,
) : VaultKeyValue {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    override fun getItem(key: String): String? = prefs.getString(key, null)

    override fun setItem(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun removeItem(key: String) {
        prefs.edit().remove(key).commit()
    }

    override fun keys(): List<String> = prefs.all.keys.sorted()

    companion object {
        const val PREFS_NAME: String = "daftfit.vault"
    }
}
