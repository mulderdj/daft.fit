package fit.daft.ui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens

/** A point of a route's height profile; [slope] in % to the next point. */
data class CourseProfilePoint(val distanceM: Double, val altitudeM: Double, val slope: Double)

/** A route's height profile, coloured by its slope, with the rider at [positionM]. */
@Composable
fun CourseProfileGraph(points: List<CourseProfilePoint>, modifier: Modifier = Modifier, positionM: Double? = null, background: Color = DaftThemeTokens.colors.recessed) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Canvas(modifier.fillMaxSize().background(background, shape)) {
        if (points.size < 2) return@Canvas
        val pad = 6.dp.toPx()
        val w = (size.width - 2 * pad).coerceAtLeast(1f)
        val h = (size.height - 2 * pad).coerceAtLeast(1f)
        val total = points.last().distanceM.coerceAtLeast(1.0)
        val low = points.minOf { it.altitudeM }
        // A flat route stays flat: at least 30 m of height across the graph.
        val span = (points.maxOf { it.altitudeM } - low).coerceAtLeast(30.0) * 1.1
        fun x(p: CourseProfilePoint) = pad + (p.distanceM / total).toFloat() * w
        fun y(p: CourseProfilePoint) = pad + (1f - ((p.altitudeM - low) / span).toFloat() * 0.9f - 0.05f) * h
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            val zone = when {
                a.slope < 2.0 -> 2
                a.slope < 4.0 -> 3
                a.slope < 6.0 -> 4
                a.slope < 8.0 -> 5
                a.slope < 10.0 -> 6
                else -> 7
            }
            drawPath(
                Path().apply {
                    moveTo(x(a), y(a))
                    lineTo(x(b), y(b))
                    lineTo(x(b), pad + h)
                    lineTo(x(a), pad + h)
                    close()
                },
                zones.fillColor(zone).copy(alpha = 0.55f),
            )
        }
        val line = Path()
        points.forEachIndexed { i, p -> if (i == 0) line.moveTo(x(p), y(p)) else line.lineTo(x(p), y(p)) }
        drawPath(line, colors.ink, style = Stroke(1.5.dp.toPx()))
        positionM?.let {
            val px = pad + (it / total).toFloat().coerceIn(0f, 1f) * w
            drawLine(colors.accent, Offset(px, pad), Offset(px, pad + h), 2.dp.toPx())
        }
    }
}
