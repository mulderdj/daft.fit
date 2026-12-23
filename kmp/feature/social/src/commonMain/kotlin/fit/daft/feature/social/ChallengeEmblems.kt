package fit.daft.feature.social

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.protocol.ChallengeEmblem
import fit.daft.protocol.WorkoutStepV2
import fit.daft.ui.designsystem.DaftThemeTokens

/** The colours an organiser picks an emblem's from. */
internal val EMBLEM_COLORS = listOf("#d4a017", "#e4572e", "#2e86de", "#27ae60", "#8e44ad", "#ecf0f1")

private val SHAPES = mapOf(
    "hexagon" to "M32 15 47 23.5V40.5L32 49 17 40.5V23.5Z",
    "shield" to "M32 15 46 20V31C46 40 40 46 32 49 24 46 18 40 18 31V20Z",
    "diamond" to "M32 14 49 32 32 50 15 32Z",
    "chevron" to "M17 22 32 34 47 22V32L32 44 17 32Z",
    "triangle" to "M32 15 49 46H15Z",
)

internal fun medalColor(tier: String?): Color = when (tier) {
    "silver" -> Color(0xFFA9B2BC)
    "gold" -> Color(0xFFD4A017)
    "signature" -> Color(0xFF7A5CFF)
    else -> Color(0xFFB0743A)
}

internal fun hexColor(hex: String?): Color =
    hex?.takeIf { Regex("^#[0-9a-fA-F]{6}$").matches(it) }?.let { Color(0xFF000000 or it.drop(1).toLong(16)) } ?: Color(0xFF4A90D9)

/** A challenge's patch: its emblem in its colour, inside a rim in the medal's metal. */
@Composable
internal fun EmblemBadge(tier: String?, emblem: ChallengeEmblem?, size: Dp = 48.dp, label: String? = null, modifier: Modifier = Modifier) {
    val shape: Path? = remember(emblem?.shape) { SHAPES[emblem?.shape]?.let { PathParser().parsePathString(it).toPath() } }
    val rim = medalColor(tier)
    val fill = hexColor(emblem?.color)
    Canvas(modifier.size(size).semantics { label?.let { contentDescription = it } }) {
        scale(this.size.width / 64f, pivot = Offset.Zero) {
            val mid = Offset(32f, 32f)
            drawCircle(Color(0xFF1B1F24), 29f, mid)
            drawCircle(rim, 29f, mid, style = Stroke(5f))
            drawCircle(rim.copy(alpha = 0.45f), 23.5f, mid, style = Stroke(1f))
            if (shape != null) drawPath(shape, fill) else drawCircle(fill, 15f, mid)
        }
    }
}

/** A workout's steps as bars: the height is the target. */
@Composable
internal fun StepsProfile(steps: List<WorkoutStepV2>, label: String, modifier: Modifier = Modifier) {
    if (steps.isEmpty()) return
    val accent = DaftThemeTokens.colors.accent
    val total = steps.sumOf { it.d }.coerceAtLeast(1).toFloat()
    val top = steps.maxOf { maxOf(it.from, it.to ?: it.from) }.coerceAtLeast(1.0)
    Canvas(modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = label }) {
        var x = 0f
        for (s in steps) {
            val w = s.d / total * size.width
            val to = s.to ?: s.from
            fun y(v: Double) = size.height - (v / top).toFloat() * (size.height - 4.dp.toPx())
            val bar = Path().apply {
                moveTo(x, size.height)
                lineTo(x, y(s.from))
                lineTo(x + w, y(to))
                lineTo(x + w, size.height)
                close()
            }
            drawPath(bar, accent.copy(alpha = (0.45 + 0.55 * maxOf(s.from, to) / top).toFloat()))
            x += w
        }
    }
}
