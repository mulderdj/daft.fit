package fit.daft.storage.vault

import android.content.Context

/**
 * Optional one-time migration reader for legacy Capacitor WebView preferences
 * (`CapacitorStorage.xml`). Never reads or parses raw Chromium IndexedDB files;
 * `.daftbackup` v1 restore is the official data migration path.
 */
object LegacyCapacitorStorage {
    const val PREFS_NAME = "CapacitorStorage"

    fun readAll(context: Context): Map<String, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val out = LinkedHashMap<String, String>()
        for ((key, value) in prefs.all) {
            if (value is String) {
                out[key] = value
            }
        }
        return out
    }

    fun getString(context: Context, key: String): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(key, null)
}
