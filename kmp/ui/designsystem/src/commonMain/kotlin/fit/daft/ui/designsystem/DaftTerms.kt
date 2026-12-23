package fit.daft.ui.designsystem

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.LocalDaftLocale

/**
 * What the figures mean, in a few plain sentences each (glossary.js of the web app). The texts are the locale
 * keys `term.<key>.title` and `term.<key>.text`; a label is matched by what it says.
 */
object DaftGlossary {
    val KEYS = listOf(
        "tss", "if", "np", "xpower", "bikescore", "vi", "kj", "ftp", "pctFtp", "aboveFtp", "cp",
        "wprime", "wbal", "matches", "fit", "fitness", "fatigue", "form", "rampRate", "ef",
        "decoupling", "durability", "fade", "hrDrift", "onTarget", "diffTarget", "vam", "wkg",
        "gradient", "height", "category", "load", "done", "hrv", "restingHr", "lthr", "pace", "gap",
        "ngp", "rtss", "thresholdPace", "criticalSpeed", "vdot", "marathonShape", "cadence",
        "stepLength", "gct", "gctBalance", "verticalOscillation", "verticalRatio", "splits", "rpe",
        "powerMatch", "simulation", "servers",
    )

    private val LABELS = mapOf(
        "tss" to "tss", "training stress score" to "tss",
        "if" to "if", "intensity factor" to "if",
        "np" to "np", "normalized power" to "np",
        "xpower" to "xpower", "bikescore" to "bikescore",
        "variability" to "vi", "vi" to "vi", "variability index" to "vi",
        "kj" to "kj", "work" to "kj",
        "ftp" to "ftp", "% ftp" to "pctFtp", "above ftp" to "aboveFtp",
        "cp" to "cp", "critical power" to "cp",
        "w′" to "wprime", "w'" to "wprime",
        "w′bal" to "wbal", "w′ balance" to "wbal", "w'bal" to "wbal",
        "matches" to "matches", "fit" to "fit",
        "fitness" to "fitness", "ctl" to "fitness",
        "fatigue" to "fatigue", "atl" to "fatigue",
        "form" to "form", "tsb" to "form",
        "ramp rate" to "rampRate", "ramp" to "rampRate",
        "efficiency" to "ef", "efficiency factor" to "ef", "ef" to "ef",
        "decoupling" to "decoupling", "power:hr drift" to "decoupling",
        "durability" to "durability",
        "fade" to "fade", "hr drift" to "hrDrift",
        "on target" to "onTarget", "± target" to "diffTarget",
        "vam" to "vam", "w/kg" to "wkg", "average w/kg" to "wkg",
        "gradient" to "gradient", "height" to "height", "category" to "category",
        "load" to "load", "4-wk done" to "done",
        "hrv" to "hrv", "resting hr" to "restingHr", "resting heart rate" to "restingHr",
        "lthr" to "lthr", "threshold hr" to "lthr", "rpe" to "rpe",
        "pace" to "pace", "gap" to "gap", "ngp" to "ngp", "rtss" to "rtss",
        "threshold pace" to "thresholdPace", "threshold pace, running" to "thresholdPace",
        "critical speed" to "criticalSpeed", "vdot" to "vdot", "marathon shape" to "marathonShape",
        "cadence" to "cadence", "step length" to "stepLength",
        "ground contact" to "gct", "ground contact time" to "gct", "gct" to "gct", "gct balance" to "gctBalance",
        "vertical oscillation" to "verticalOscillation", "vertical ratio" to "verticalRatio",
        "splits" to "splits",
    )

    private val UNITS = Regex("\\s*\\([^)]*\\)\\s*$")
    private val SPACES = Regex("\\s+")

    /** The glossary key of a label, or null: its English text, or a term's title (or a part of it) in the rider's language. */
    fun keyOf(label: String, locale: DaftLocale): String? {
        val clean = label.replace(UNITS, "").replace(SPACES, " ").trim().lowercase()
        if (clean.isEmpty() || clean.length > 30) return null
        return LABELS[clean] ?: KEYS.firstOrNull { key ->
            val title = DaftStrings.t("term.$key.title", locale = locale).lowercase()
            title == clean || clean in title.split(" · ")
        }
    }
}

/** A label that may be a glossary term, and whether its explanation is open. */
@Stable
class DaftTerm internal constructor(val key: String?, internal val hint: String) {
    var open by mutableStateOf(false)
        internal set
}

/** Looks up [label]; put [explains] on the tile it heads and draw the label with [DaftTermLabel]. */
@Composable
fun rememberTerm(label: String): DaftTerm {
    val locale = LocalDaftLocale.current
    return remember(label, locale) {
        val key = DaftGlossary.keyOf(label, locale)
        DaftTerm(key, key?.let { DaftStrings.t("term.$it.title", locale = locale) }.orEmpty())
    }
}

/** A tap anywhere on the tile explains its [term]. Does nothing where the label is no term. Not inside a button. */
fun Modifier.explains(term: DaftTerm): Modifier =
    if (term.key == null) this else clickable(onClickLabel = term.hint, role = Role.Button) { term.open = !term.open }

/** The label of a tile, with a dotted line under it where a tap explains it, and that explanation. */
@Composable
fun DaftTermLabel(
    text: String,
    term: DaftTerm,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    val line = DaftThemeTokens.colors.muted
    Box(modifier) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = if (term.key == null) Modifier else Modifier.drawBehind {
                val dot = 1.dp.toPx()
                val y = size.height - dot / 2
                drawLine(line, Offset(0f, y), Offset(size.width, y), dot, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dot, dot * 2)))
            },
        )
        if (term.open && term.key != null) TermPopup(term.key) { term.open = false }
    }
}

@Composable
private fun TermPopup(key: String, onClose: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val locale = LocalDaftLocale.current
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(gap) { BesideLabel(gap) },
        onDismissRequest = onClose,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            Modifier.widthIn(max = 300.dp)
                .dismissOnEscape(onClose)
                .background(colors.surface, shape)
                .border(1.dp, colors.borderControl, shape)
                .padding(DaftThemeTokens.spacing.s3),
        ) {
            Text(DaftStrings.t("term.$key.title", locale = locale), style = MaterialTheme.typography.titleSmall, color = colors.ink)
            Text(DaftStrings.t("term.$key.text", locale = locale), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
    }
}

/** Under the label, or above it where there is no room below; always inside the window. */
private class BesideLabel(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = anchorBounds.left.coerceAtMost(windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap)
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - popupContentSize.height - gap
        return IntOffset(x, if (below + popupContentSize.height <= windowSize.height - gap || above < gap) below else above)
    }
}
