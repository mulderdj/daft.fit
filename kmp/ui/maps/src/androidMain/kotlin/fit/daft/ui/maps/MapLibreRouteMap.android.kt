package fit.daft.ui.maps

import org.maplibre.compose.map.GestureOptions
import org.maplibre.compose.map.OrnamentOptions
import org.maplibre.compose.map.MapOptions
import androidx.compose.ui.BiasAlignment
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.dsl.exponential
import org.maplibre.compose.expressions.dsl.interpolate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import org.maplibre.compose.expressions.dsl.convertToColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.rememberCameraState
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonOptions
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

actual fun isNativeMapLibreSupported(): Boolean = true

@Composable
actual fun NativeMapLibreRouteMap(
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
) {
    if (LocalInspectionMode.current) {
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
        return
    }

    var failed by remember { mutableStateOf(false) }
    if (failed) {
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
        return
    }

    val bounds = remember(points, coursePoints) { RouteBounds.fromPoints(points + coursePoints) }
    val initialCamera = remember(bounds) {
        if (bounds != null) {
            CameraPosition(
                target = Position(latitude = bounds.centerLat, longitude = bounds.centerLon),
                zoom = MapProjection.mapLibreFitZoom(bounds, 360f, 240f),
            )
        } else {
            CameraPosition(target = Position(latitude = 0.0, longitude = 0.0), zoom = 1.0)
        }
    }
    val cameraState = rememberCameraState(firstPosition = initialCamera)
    var mapSize by remember { mutableStateOf(IntSize(800, 600)) }
    val density = LocalDensity.current
    val fitCamera = { b: RouteBounds? ->
        if (b == null) initialCamera else CameraPosition(
            target = Position(latitude = b.centerLat, longitude = b.centerLon),
            zoom = MapProjection.mapLibreFitZoom(b, mapSize.width / density.density, mapSize.height / density.density),
        )
    }
    LaunchedEffect(bounds, mapSize) { if (bounds != null && mapSize.width > 0) cameraState.position = fitCamera(bounds) }
    LaunchedEffect(controls) {
        controls?.commands?.collect { c ->
            val now = cameraState.position
            val next = when (c) {
                RouteMapControls.Command.ZOOM_IN -> now.copy(zoom = (now.zoom + 1).coerceAtMost(20.0))
                RouteMapControls.Command.ZOOM_OUT -> now.copy(zoom = (now.zoom - 1).coerceAtLeast(1.0))
                RouteMapControls.Command.FIT -> fitCamera(bounds)
            }
            runCatching { cameraState.animateTo(next) }
        }
    }
    val baseStyle = remember(basemap, style) {
        when (basemap) {
            is BasemapSource.StyleUrl -> BaseStyle.Uri(basemap.url)
            is BasemapSource.StyleJson -> BaseStyle.Json(basemap.json)
            null -> BaseStyle.Json(RouteGeoJson.minimalOfflineStyleJson(style))
        }
    }

    val cursorPoint = cursorState?.activeIndex?.let { points.getOrNull(it) }
    val lineData = remember(points, strokeColor) {
        GeoJsonData.JsonString(RouteGeoJson.routeLinesJson(points, strokeColor))
    }
    val markerData = remember(points, cursorPoint, liveBeaconPosition, segmentHandles, partnerPosition) {
        GeoJsonData.JsonString(RouteGeoJson.markersJson(points, cursorPoint, liveBeaconPosition, segmentHandles, partnerPosition))
    }

    MaplibreMap(
        modifier = modifier.onSizeChanged { if (it.width > 0 && it.height > 0) mapSize = it },
        baseStyle = baseStyle,
        cameraState = cameraState,
        onMapLoadFailed = { failed = true },
        // At the bottom between the logo and the info button: the colour and map-style pickers sit at the top.
        options = MapOptions(
            gestureOptions = if (interactive) GestureOptions.Standard else GestureOptions.AllDisabled,
            ornamentOptions = OrnamentOptions(scaleBarAlignment = BiasAlignment(0.5f, 1f)),
        ),
    ) {
        if (coursePoints.size >= 2) {
            val courseSource = rememberGeoJsonSource(data = GeoJsonData.JsonString(RouteGeoJson.routeLinesJson(coursePoints, Color(0xFF8C98A8))))
            if (corridorM != null) {
                val lat = coursePoints.first().latitude
                LineLayer(
                    id = "daft-course-line",
                    source = courseSource,
                    color = const(Color(CORRIDOR_ARGB)),
                    opacity = const(CORRIDOR_ALPHA),
                    // a line's width is in dp, so it doubles with every zoom step to stay the same in metres
                    width = interpolate(
                        exponential(2f),
                        zoom(),
                        0 to const(MapProjection.metersToDp(2 * corridorM, lat, 0.0).dp),
                        22 to const(MapProjection.metersToDp(2 * corridorM, lat, 22.0).dp),
                    ),
                    cap = const(LineCap.Round),
                    join = const(LineJoin.Round),
                )
            } else {
                LineLayer(id = "daft-course-line", source = courseSource, color = const(Color(0xFF8C98A8)), width = const(3.dp), opacity = const(0.7f))
            }
        }
        // The line is many short pieces, one per colour. Simplifying drops the pieces that are small on
        // screen, which left gaps when zoomed out, so it is off.
        val lineSource = rememberGeoJsonSource(data = lineData, options = GeoJsonOptions(tolerance = 0f))
        LineLayer(
            id = "daft-route-line",
            source = lineSource,
            // each segment in its own metric colour (RouteGeoJson writes it per feature)
            color = feature.get("color").convertToColor(),
            width = const(4.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
        val markerSource = rememberGeoJsonSource(data = markerData)
        CircleLayer(
            id = "daft-route-markers",
            source = markerSource,
            color = feature.get("color").convertToColor(),
            radius = const(6.dp),
            strokeColor = const(Color.White),
            strokeWidth = const(1.5.dp),
        )
    }
}
