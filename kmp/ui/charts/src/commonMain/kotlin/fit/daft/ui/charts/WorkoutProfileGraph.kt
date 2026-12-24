package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import fit.daft.ui.designsystem.DaftThemeTokens

/** One block of a structured workout profile (steady state, ramp, or free ride). */
data class WorkoutProfileBlock(
    val durationSeconds: Int,
    /** Starting power as fraction of FTP (e.g. `0.88` = 88% FTP). */
    val startPowerPct: Double,
    /** Ending power as fraction of FTP (differs from [startPowerPct] for ramps). */
    val endPowerPct: Double = startPowerPct,
)

/**
 * Zone-colored structured workout profile graph supporting steady states, ramps,
 * FTP reference line, and an optional live playhead indicator.
 */
@Composable
fun WorkoutProfileGraph(
    blocks: List<WorkoutProfileBlock>,
    modifier: Modifier = Modifier,
    playheadSeconds: Double? = null,
    background: Color = DaftThemeTokens.colors.recessed,
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(background, shape),
    ) {
        val padL = 6f
        val padR = 6f
        val padT = 8f
        val padB = 6f
        val drawW = (size.width - padL - padR).coerceAtLeast(1f)
        val drawH = (size.height - padT - padB).coerceAtLeast(1f)

        val valid = blocks.filter { it.durationSeconds > 0 }
        if (valid.isEmpty()) return@Canvas

        val totalSec = valid.sumOf { it.durationSeconds }.toDouble().coerceAtLeast(1.0)
        val maxPct = maxOf(
            1.25,
            valid.maxOf { maxOf(it.startPowerPct, it.endPowerPct) },
        ) * 1.08

        fun xOf(sec: Double): Float = padL + (sec / totalSec).toFloat().coerceIn(0f, 1f) * drawW
        fun yOf(pct: Double): Float = padT + (1f - (pct / maxPct).toFloat().coerceIn(0f, 1f)) * drawH

        val baseY = padT + drawH
        var elapsed = 0.0
        for (block in valid) {
            val x0 = xOf(elapsed)
            val x1 = xOf(elapsed + block.durationSeconds.toDouble())
            val y0 = yOf(block.startPowerPct)
            val y1 = yOf(block.endPowerPct)
            val avgPct = (block.startPowerPct + block.endPowerPct) * 0.5
            val zone = ChartMath.powerZoneFor(avgPct, 1.0)
            val fill = zones.fillColor(zone)

            // What is still to come is drawn paler once the workout runs.
            val ahead = (playheadSeconds ?: 0.0) > 0.0 && elapsed > playheadSeconds!!
            val color = if (ahead) fill.copy(alpha = 0.4f) else fill
            val gap = 1.dp.toPx().coerceAtMost((x1 - x0) / 4f)
            if (y0 == y1) {
                val corner = CornerRadius(4.dp.toPx().coerceAtMost((x1 - x0) / 3f))
                drawRoundRect(color, Offset(x0 + gap, y0), Size(x1 - x0 - 2 * gap, baseY - y0), corner)
            } else {
                val path = Path().apply {
                    moveTo(x0 + gap, baseY)
                    lineTo(x0 + gap, y0)
                    lineTo(x1 - gap, y1)
                    lineTo(x1 - gap, baseY)
                    close()
                }
                drawPath(path, color = color)
            }
            elapsed += block.durationSeconds.toDouble()
        }

        // 100% FTP reference line
        val ftpY = yOf(1.0)
        drawLine(
            color = colors.ink.copy(alpha = 0.55f),
            start = Offset(padL, ftpY),
            end = Offset(padL + drawW, ftpY),
            strokeWidth = 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f)),
        )

        // Live playhead indicator
        if (playheadSeconds != null && playheadSeconds.isFinite()) {
            val px = xOf(playheadSeconds.coerceIn(0.0, totalSec))
            drawLine(colors.ink, Offset(px, padT), Offset(px, baseY), strokeWidth = 2.2f)
            drawCircle(colors.ink, radius = 4f, center = Offset(px, padT))
        }
    }
}
