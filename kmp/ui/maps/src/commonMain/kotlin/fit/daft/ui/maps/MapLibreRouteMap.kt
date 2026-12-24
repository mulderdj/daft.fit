package fit.daft.ui.maps

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import fit.daft.ui.charts.ChartCursorState

/**
 * Platform-specific native MapLibre Compose renderer isolated inside `:ui:maps`.
 * Implementations automatically fall back to [CanvasRouteMapFallback] whenever native
 * GL/MapLibre initialization is unavailable or fails.
 */
@Composable
expect fun NativeMapLibreRouteMap(
    points: List<RouteMapPoint>,
    style: RouteMapStyle,
    modifier: Modifier,
    strokeColor: Color,
    cursorState: ChartCursorState?,
    liveBeaconPosition: RouteMapPoint?,
    segmentHandles: SegmentHandleState?,
    basemap: BasemapSource?,
    controls: RouteMapControls?,
    coursePoints: List<RouteMapPoint>,
    partnerPosition: RouteMapPoint?,
    corridorM: Double?,
    interactive: Boolean,
)

expect fun isNativeMapLibreSupported(): Boolean
