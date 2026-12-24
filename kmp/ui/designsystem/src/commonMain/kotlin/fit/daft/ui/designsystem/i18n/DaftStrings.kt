package fit.daft.ui.designsystem.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Supported locales matching `src/i18n/index.js` (`en`, `fr`, `nl`).
 */
enum class DaftLocale(val code: String, val label: String) {
    EN("en", "English"),
    FR("fr", "Français"),
    NL("nl", "Nederlands");

    companion object {
        fun normalize(input: String?): DaftLocale {
            if (input.isNullOrBlank()) return EN
            val base = input.trim().lowercase().split('-', '_').firstOrNull() ?: return EN
            return entries.firstOrNull { it.code == base } ?: EN
        }
    }
}

val LocalDaftLocale = staticCompositionLocalOf { DaftLocale.EN }

/**
 * Reactive controller for instant runtime locale switching without process restart.
 */
@Stable
class DaftLocaleController(initial: DaftLocale = DaftLocale.EN) {
    var locale: DaftLocale by mutableStateOf(initial)
        private set

    fun select(next: DaftLocale) {
        locale = next
    }

    fun setLocaleCode(code: String?) {
        locale = DaftLocale.normalize(code)
    }
}

/**
 * Runtime translation lookup matching `src/i18n/index.js` (`t()`), including
 * `{placeholder}` interpolation and trailing-period deduplication (`"5 janv."` + `"."`).
 */
object DaftStrings {
    private val PLACEHOLDER_RE = Regex("""\{(\w+)\}(\.?)""")

    fun dictionary(locale: DaftLocale): Map<String, String> = when (locale) {
        DaftLocale.EN -> LocaleEn.entries
        DaftLocale.FR -> LocaleFr.entries
        DaftLocale.NL -> LocaleNl.entries
    }

    fun keys(locale: DaftLocale): Set<String> = dictionary(locale).keys

    fun raw(key: String, locale: DaftLocale = DaftLocale.EN): String =
        dictionary(locale)[key] ?: LocaleKmp.dictionary(locale)[key] ?: LocaleEn.entries[key] ?: LocaleKmp.en[key] ?: key

    fun t(
        key: String,
        params: Map<String, Any?> = emptyMap(),
        locale: DaftLocale = DaftLocale.EN,
    ): String {
        val template = raw(key, locale)
        if (params.isEmpty()) return template
        return PLACEHOLDER_RE.replace(template) { match ->
            val name = match.groupValues[1]
            val stop = match.groupValues[2]
            if (!params.containsKey(name)) {
                match.value
            } else {
                val value = params[name]?.toString().orEmpty()
                if (stop.isNotEmpty() && value.endsWith('.')) value else value + stop
            }
        }
    }
}

@Composable
@ReadOnlyComposable
fun daftString(
    key: String,
    params: Map<String, Any?> = emptyMap(),
): String = DaftStrings.t(key, params, LocalDaftLocale.current)
