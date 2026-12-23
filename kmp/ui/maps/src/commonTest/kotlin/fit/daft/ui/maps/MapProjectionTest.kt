package fit.daft.ui.maps

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapProjectionTest {

    @Test
    fun mapLibreFitZoomKeepsA7kmLoopInView() {
        // 7 km wide at 45° N: 0.089° of longitude.
        val b = RouteBounds(minLat = 44.98, maxLat = 45.02, minLon = 6.0, maxLon = 6.089)
        val z = MapProjection.mapLibreFitZoom(b, 360f, 240f)
        // MapLibre's world is 512 dp × 2^zoom: the loop must fit the map less its margins, and not be tiny.
        val nw = MapProjection.latLonToMercator(b.maxLat, b.minLon)
        val se = MapProjection.latLonToMercator(b.minLat, b.maxLon)
        val world = 512.0 * 2.0.pow(z)
        val w = (se.x - nw.x) * world
        val h = (se.y - nw.y) * world
        assertTrue(w <= 312.0 + 0.5 && h <= 192.0 + 0.5, "w=$w h=$h at zoom $z")
        assertTrue(w >= 300.0 || h >= 180.0, "w=$w h=$h at zoom $z")
    }

    @Test
    fun webMercatorRoundTripIsAccurate() {
        val samples = listOf(
            48.8566 to 2.3522,     // Paris
            45.0919 to 6.0695,     // Alpe d'Huez
            -33.8688 to 151.2093,  // Sydney
            0.0 to 0.0,            // Equator
            80.0 to -170.0,        // High latitude
        )
        for ((lat, lon) in samples) {
            val m = MapProjection.latLonToMercator(lat, lon)
            val (backLat, backLon) = MapProjection.mercatorToLatLon(m.x, m.y)
            assertTrue(abs(backLat - lat) < 1e-6, "lat round-trip failed for $lat -> $backLat")
            assertTrue(abs(backLon - lon) < 1e-6, "lon round-trip failed for $lon -> $backLon")
        }
    }

    @Test
    fun boundsFitAndDegenerateSinglePoint() {
        assertNull(RouteBounds.fromPoints(emptyList()))
        val single = listOf(RouteMapPoint(45.0, 6.0))
        val singleBounds = assertNotNull(RouteBounds.fromPoints(single))
        val tSingle = MapCameraTransform.fit(singleBounds, 800f, 600f)
        val (sx, sy) = tSingle.project(45.0, 6.0)
        assertEquals(400f, sx, 1f)
        assertEquals(300f, sy, 1f)

        val route = listOf(RouteMapPoint(45.0, 6.0), RouteMapPoint(45.1, 6.2))
        val b = assertNotNull(RouteBounds.fromPoints(route))
        val t = MapCameraTransform.fit(b, 800f, 600f, paddingPx = 20f)
        val (x0, y0) = t.project(45.0, 6.0)
        val (x1, y1) = t.project(45.1, 6.2)
        assertTrue(x0 < x1 && y0 > y1, "Projected NE point should be right & above SW point")
        assertTrue(x0 >= 0f && x1 <= 800f && y1 >= 0f && y0 <= 600f)
    }

    @Test
    fun scaleBarAndSegmentHandleClamping() {
        val (m, px) = MapProjection.niceScaleBarMeters(metersPerPixel = 10.0, maxWidthPx = 120f)
        assertEquals(1000.0, m)
        assertEquals(100f, px, 1e-2f)
        assertEquals("1 km", MapProjection.formatScaleMeters(1000.0))
        assertEquals("500 m", MapProjection.formatScaleMeters(500.0))

        assertNull(MapProjection.clampSegmentHandles(0, 1, size = 1))
        assertEquals(SegmentHandleState(0, 9), MapProjection.clampSegmentHandles(-5, 99, size = 10))
        assertEquals(SegmentHandleState(4, 5), MapProjection.clampSegmentHandles(4, 2, size = 10))
        assertEquals(SegmentHandleState(8, 9), MapProjection.clampSegmentHandles(99, 99, size = 10))
    }

    @Test
    fun geoJsonOutputContainsSegmentsAndMarkers() {
        val pts = listOf(
            RouteMapPoint(45.0, 6.0, colorArgb = 0xFF00CC99),
            RouteMapPoint(45.01, 6.01, colorArgb = 0xFFF8524B),
            RouteMapPoint(45.02, 6.02, colorArgb = 0xFFF8524B),
        )
        val lines = RouteGeoJson.routeLinesJson(pts, Color.Cyan)
        assertTrue(lines.contains("LineString"))
        assertTrue(lines.contains("#00CC99"))
        assertTrue(lines.contains("#F8524B"))

        val markers = RouteGeoJson.markersJson(
            points = pts,
            cursorPoint = pts[1],
            liveBeaconPosition = pts[1],
            segmentHandles = SegmentHandleState(0, 2),
        )
        assertTrue(markers.contains("\"start\""))
        assertTrue(markers.contains("\"finish\""))
        assertTrue(markers.contains("\"beacon\""))
        assertTrue(markers.contains("\"cursor\""))
        assertTrue(markers.contains("\"seg-start\""))
        assertTrue(markers.contains("\"seg-end\""))

        val style = RouteGeoJson.minimalOfflineStyleJson(RouteMapStyle.DARK)
        assertTrue(style.contains("\"version\": 8"))
    }
}
