package fit.daft.ui.maps

import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.designsystem.DaftThemeTokens

/**
 * Interactive Web-Mercator Compose `Canvas` route renderer (zero GL/native dependencies).
 * Supports pinch/drag pan & zoom, double-tap reset, power-colored polyline segments,
 * start/finish/live-beacon markers, segment cropper gates, synced [ChartCursorState],
 * and metric scale bar. Automatically used when native MapLibre/GL is unavailable.
 */
@Composable
fun CanvasRouteMapFallback(
    points: List<RouteMapPoint>,
    style: RouteMapStyle = RouteMapStyle.DARK,
    modifier: Modifier = Modifier,
    strokeColor: Color = MaterialTheme.colorScheme.primary,
    cursorState: ChartCursorState? = null,
    liveBeaconPosition: RouteMapPoint? = null,
    segmentHandles: SegmentHandleState? = null,
    controls: RouteMapControls? = null,
    coursePoints: List<RouteMapPoint> = emptyList(),
    partnerPosition: RouteMapPoint? = null,
    corridorM: Double? = null,
    interactive: Boolean = true,
) {
    val bgColor = when (style) {
        RouteMapStyle.DARK -> Color(0xFF101318)
        RouteMapStyle.LIGHT -> Color(0xFFF3F5F7)
    }
    val gridColor = when (style) {
        RouteMapStyle.DARK -> Color(0xFF262C36)
        RouteMapStyle.LIGHT -> Color(0xFFD5DCE4)
    }
    val labelColor = when (style) {
        RouteMapStyle.DARK -> Color(0xFFB4B9BF)
        RouteMapStyle.LIGHT -> Color(0xFF3E454E)
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    val bounds = remember(points, coursePoints) { RouteBounds.fromPoints(points + coursePoints) }
    LaunchedEffect(controls) {
        controls?.commands?.collect { c ->
            when (c) {
                RouteMapControls.Command.ZOOM_IN -> zoom = (zoom * 2f).coerceAtMost(32f)
                RouteMapControls.Command.ZOOM_OUT -> zoom = (zoom / 2f).coerceAtLeast(1f)
                RouteMapControls.Command.FIT -> zoom = 1f
            }
            if (zoom <= 1f) { panX = 0f; panY = 0f }
        }
    }
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    var scaleLabel by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .background(bgColor, shape),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(if (!interactive) Modifier else Modifier
                    .pointerInput(bounds) {
                        detectTapGestures(
                            onDoubleTap = {
                                zoom = 1f
                                panX = 0f
                                panY = 0f
                            },
                        )
                    }
                    .pointerInput(bounds) {
                        detectTransformGestures { _, pan, zoomChange, _ ->
                            if (zoomChange != 1f) {
                                zoom = (zoom * zoomChange).coerceIn(1f, 32f)
                            }
                            if (zoom > 1f) {
                                panX += pan.x
                                panY += pan.y
                            } else {
                                panX = 0f
                                panY = 0f
                            }
                        }
                    }),
        ) {
            // Subtle background graticule grid
            val step = 64f
            var gx = step
            while (gx < size.width) {
                drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += step
            }
            var gy = step
            while (gy < size.height) {
                drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                gy += step
            }

            if ((points.isEmpty() && coursePoints.isEmpty()) || bounds == null) return@Canvas

            val transform = MapCameraTransform.fit(
                bounds = bounds,
                widthPx = size.width,
                heightPx = size.height,
                paddingPx = 28f,
                zoom = zoom,
                panX = panX,
                panY = panY,
            )

            // Update scale bar
            val mpp = transform.metersPerPixel(bounds.centerLat)
            val (barMeters, barPx) = MapProjection.niceScaleBarMeters(mpp, maxWidthPx = 110f)
            scaleLabel = barMeters.toFloat()

            // the planned course, thin and muted, under the ride
            if (coursePoints.size >= 2) {
                val course = androidx.compose.ui.graphics.Path()
                coursePoints.forEachIndexed { i, p ->
                    val (x, y) = transform.project(p.latitude, p.longitude)
                    if (i == 0) course.moveTo(x, y) else course.lineTo(x, y)
                }
                val band = corridorM?.let { (2 * it / mpp).toFloat() }
                if (band != null) {
                    drawPath(
                        course,
                        Color(CORRIDOR_ARGB).copy(alpha = CORRIDOR_ALPHA),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(band, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                } else {
                    drawPath(course, Color(0xFF8C98A8).copy(alpha = 0.7f), style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
                }
            }

            // Base route polyline (power-colored per segment)
            val clampedSeg = segmentHandles?.let { MapProjection.clampSegmentHandles(it.startIndex, it.endIndex, points.size) }
            if (points.size >= 2) {
                for (i in 0 until points.size - 1) {
                    val a = points[i]
                    val b = points[i + 1]
                    val (ax, ay) = transform.project(a.latitude, a.longitude)
                    val (bx, by) = transform.project(b.latitude, b.longitude)
                    val inSegment = clampedSeg == null || (i >= clampedSeg.startIndex && i < clampedSeg.endIndex)
                    val segColor = a.colorArgb?.let { Color(it.toInt() or (0xFF shl 24)) } ?: strokeColor
                    drawLine(
                        color = if (inSegment) segColor else segColor.copy(alpha = 0.25f),
                        start = Offset(ax, ay),
                        end = Offset(bx, by),
                        strokeWidth = if (inSegment) 5f else 3f,
                        cap = StrokeCap.Round,
                    )
                }
            }

            // Start & Finish markers
            if (points.isNotEmpty()) {
                val (sx, sy) = transform.project(points.first().latitude, points.first().longitude)
                drawCircle(Color(0xFF00CC99), radius = 7f, center = Offset(sx, sy))
                drawCircle(bgColor, radius = 3f, center = Offset(sx, sy))
            }
            if (points.size >= 2) {
                val (ex, ey) = transform.project(points.last().latitude, points.last().longitude)
                drawCircle(Color(0xFFFF4D4D), radius = 7f, center = Offset(ex, ey))
                drawCircle(bgColor, radius = 3f, center = Offset(ex, ey))
            }

            // Segment handle gates
            if (clampedSeg != null) {
                val (gsx, gsy) = transform.project(points[clampedSeg.startIndex].latitude, points[clampedSeg.startIndex].longitude)
                val (gex, gey) = transform.project(points[clampedSeg.endIndex].latitude, points[clampedSeg.endIndex].longitude)
                drawCircle(Color(0xFFFF9900), radius = 8f, center = Offset(gsx, gsy))
                drawCircle(Color(0xFFFF9900), radius = 8f, center = Offset(gex, gey))
            }

            // Live beacon marker
            if (partnerPosition != null) {
                val (px, py) = transform.project(partnerPosition.latitude, partnerPosition.longitude)
                drawCircle(Color(0xFFF5A623).copy(alpha = 0.3f), radius = 14f, center = Offset(px, py))
                drawCircle(Color(0xFFF5A623), radius = 6f, center = Offset(px, py))
            }
            if (liveBeaconPosition != null) {
                val (bx, by) = transform.project(liveBeaconPosition.latitude, liveBeaconPosition.longitude)
                drawCircle(Color(0xFF33B5E5).copy(alpha = 0.28f), radius = 16f, center = Offset(bx, by))
                drawCircle(Color(0xFF33B5E5), radius = 7f, center = Offset(bx, by))
            }

            // Synchronized cursor marker
            val cIdx = cursorState?.activeIndex?.takeIf { points.isNotEmpty() }?.coerceIn(0, points.lastIndex)
            if (cIdx != null) {
                val cp = points[cIdx]
                val (cx, cy) = transform.project(cp.latitude, cp.longitude)
                drawCircle(Color.White, radius = 9f, center = Offset(cx, cy))
                drawCircle(strokeColor, radius = 5f, center = Offset(cx, cy))
            }

            // Scale bar line (bottom-left)
            val barY = size.height - 14f
            drawLine(labelColor, Offset(14f, barY), Offset(14f + barPx, barY), strokeWidth = 2f)
            drawLine(labelColor, Offset(14f, barY - 4f), Offset(14f, barY + 2f), strokeWidth = 2f)
            drawLine(labelColor, Offset(14f + barPx, barY - 4f), Offset(14f + barPx, barY + 2f), strokeWidth = 2f)
        }

        if (scaleLabel > 0f) {
            Text(
                text = MapProjection.formatScaleMeters(scaleLabel.toDouble()),
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 18.dp),
            )
        }
    }
}
