package fit.daft.ui.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke

/** Geographic coordinate for route rendering (WGS-84). */
data class RouteMapPoint(
    val latitude: Double,
    val longitude: Double,
    val colorArgb: Long? = null,
)

/** Rendering style hint for [RouteMap]. */
enum class RouteMapStyle {
    DARK,
    LIGHT,
}

/**
 * Abstraction over route map rendering so MapLibre Compose (Slice 8) remains
 * strictly isolated to `:ui:maps` with a pure Compose Canvas polyline fallback
 * whenever native Desktop GL initialization is unavailable.
 */
@Composable
fun RouteMap(
    points: List<RouteMapPoint>,
    style: RouteMapStyle = RouteMapStyle.DARK,
    modifier: Modifier = Modifier,
    strokeColor: Color = MaterialTheme.colorScheme.primary,
) {
    CanvasRouteMapFallback(
        points = points,
        style = style,
        strokeColor = strokeColor,
        modifier = modifier,
    )
}

/** Lightweight Compose Canvas polyline fallback (zero GL/native dependencies). */
@Composable
fun CanvasRouteMapFallback(
    points: List<RouteMapPoint>,
    style: RouteMapStyle = RouteMapStyle.DARK,
    modifier: Modifier = Modifier,
    strokeColor: Color = MaterialTheme.colorScheme.primary,
) {
    val backgroundColor = when (style) {
        RouteMapStyle.DARK -> Color(0xFF101318)
        RouteMapStyle.LIGHT -> Color(0xFFF3F5F7)
    }
    Box(modifier = modifier.background(backgroundColor)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (points.size < 2) return@Canvas
            val minLat = points.minOf { it.latitude }
            val maxLat = points.maxOf { it.latitude }
            val minLon = points.minOf { it.longitude }
            val maxLon = points.maxOf { it.longitude }
            val pad = 16f
            val drawW = (size.width - pad * 2f).coerceAtLeast(1f)
            val drawH = (size.height - pad * 2f).coerceAtLeast(1f)
            val spanLon = (maxLon - minLon).takeIf { it > 0.0 } ?: 1.0
            val spanLat = (maxLat - minLat).takeIf { it > 0.0 } ?: 1.0

            val path = Path()
            points.forEachIndexed { idx, pt ->
                val x = pad + ((pt.longitude - minLon) / spanLon).toFloat() * drawW
                val y = pad + (1f - ((pt.latitude - minLat) / spanLat).toFloat()) * drawH
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path = path,
                color = strokeColor,
                style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            val start = points.first()
            drawCircle(
                color = Color(0xFF22C55E),
                radius = 6f,
                center = Offset(
                    x = pad + ((start.longitude - minLon) / spanLon).toFloat() * drawW,
                    y = pad + (1f - ((start.latitude - minLat) / spanLat).toFloat()) * drawH,
                ),
            )
        }
    }
}
