package fit.daft.ui.maps

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import fit.daft.ui.charts.ChartCursorState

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
 * Abstraction over route map rendering so MapLibre Compose remains strictly isolated
 * inside `:ui:maps` with a full interactive Web-Mercator [CanvasRouteMapFallback]
 * whenever native Desktop GL initialization is unavailable or fails.
 */
@Composable
fun RouteMap(
    points: List<RouteMapPoint>,
    style: RouteMapStyle = RouteMapStyle.DARK,
    modifier: Modifier = Modifier,
    strokeColor: Color = MaterialTheme.colorScheme.primary,
    cursorState: ChartCursorState? = null,
    liveBeaconPosition: RouteMapPoint? = null,
    segmentHandles: SegmentHandleState? = null,
    preferNativeMap: Boolean = true,
    styleUri: String? = null,
    /** +, − and Fit from outside the map (full-screen view). */
    controls: RouteMapControls? = null,
    /** A planned course drawn thin and muted under the ride (Ride map). */
    coursePoints: List<RouteMapPoint> = emptyList(),
    /** The virtual partner's dot on the route. */
    partnerPosition: RouteMapPoint? = null,
    /** Metres either side of [coursePoints] that still count: the course is drawn as a band that wide. */
    corridorM: Double? = null,
    /** False on a page that scrolls: the map doesn't move, so a finger on it scrolls the page. */
    interactive: Boolean = true,
) {
    val basemapSettings = LocalMapBasemap.current
    val basemap = remember(styleUri, basemapSettings, style) {
        if (!styleUri.isNullOrBlank()) BasemapSource.StyleUrl(styleUri) else MapBasemap.source(basemapSettings, style)
    }
    if (preferNativeMap && isNativeMapLibreSupported()) {
        NativeMapLibreRouteMap(
            points = points,
            style = style,
            modifier = modifier,
            strokeColor = strokeColor,
            cursorState = cursorState,
            liveBeaconPosition = liveBeaconPosition,
            segmentHandles = segmentHandles,
            basemap = basemap,
            controls = controls,
            coursePoints = coursePoints,
            partnerPosition = partnerPosition,
            corridorM = corridorM,
            interactive = interactive,
        )
    } else {
        CanvasRouteMapFallback(
            points = points,
            style = style,
            modifier = modifier,
            strokeColor = strokeColor,
            cursorState = cursorState,
            liveBeaconPosition = liveBeaconPosition,
            segmentHandles = segmentHandles,
            controls = controls,
            coursePoints = coursePoints,
            partnerPosition = partnerPosition,
            corridorM = corridorM,
            interactive = interactive,
        )
    }
}
