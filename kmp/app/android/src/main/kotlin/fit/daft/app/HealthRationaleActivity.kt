package fit.daft.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftStrings
import java.util.Locale

/** What DAFT.fit does with health data, opened from Health Connect's permission screens. */
class HealthRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val locale = when (Locale.getDefault().language) {
            "fr" -> DaftLocale.FR
            "nl" -> DaftLocale.NL
            else -> DaftLocale.EN
        }
        AlertDialog.Builder(this)
            .setTitle("DAFT.fit")
            .setMessage(DaftStrings.t("kmp.brands.healthPrivacy", emptyMap(), locale))
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { finish() }
            .show()
    }
}
