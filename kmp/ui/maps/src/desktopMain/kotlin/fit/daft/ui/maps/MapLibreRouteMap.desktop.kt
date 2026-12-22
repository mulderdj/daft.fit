package fit.daft.ui.maps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.rememberCameraState
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position
import java.awt.GraphicsEnvironment

private val desktopMapLibreAvailable: Boolean by lazy {
    if (runCatching { GraphicsEnvironment.isHeadless() }.getOrDefault(true)) {
        return@lazy false
    }
    runCatching {
        System.loadLibrary("maplibre-jni")
        true
    }.getOrDefault(false)
}

actual fun isNativeMapLibreSupported(): Boolean = desktopMapLibreAvailable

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
) {
    if (!desktopMapLibreAvailable) {
        CanvasRouteMapFallback(
            points = points,
            style = style,
            modifier = modifier,
            strokeColor = strokeColor,
            cursorState = cursorState,
            liveBeaconPosition = liveBeaconPosition,
            segmentHandles = segmentHandles,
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
        )
        return
    }

    val bounds = remember(points) { RouteBounds.fromPoints(points) }
    val initialCamera = remember(bounds) {
        if (bounds != null) {
            CameraPosition(
                target = Position(latitude = bounds.centerLat, longitude = bounds.centerLon),
                zoom = MapProjection.estimateZoomLevel(bounds, 800f, 600f),
            )
        } else {
            CameraPosition(target = Position(latitude = 0.0, longitude = 0.0), zoom = 1.0)
        }
    }
    val cameraState = rememberCameraState(firstPosition = initialCamera)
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
    val markerData = remember(points, cursorPoint, liveBeaconPosition, segmentHandles) {
        GeoJsonData.JsonString(RouteGeoJson.markersJson(points, cursorPoint, liveBeaconPosition, segmentHandles))
    }

    MaplibreMap(
        modifier = modifier,
        baseStyle = baseStyle,
        cameraState = cameraState,
        onMapLoadFailed = { failed = true },
    ) {
        val lineSource = rememberGeoJsonSource(data = lineData)
        LineLayer(
            id = "daft-route-line",
            source = lineSource,
            color = const(strokeColor),
            width = const(4.dp),
        )
        val markerSource = rememberGeoJsonSource(data = markerData)
        CircleLayer(
            id = "daft-route-markers",
            source = markerSource,
            color = const(strokeColor),
            radius = const(6.dp),
        )
    }
}
