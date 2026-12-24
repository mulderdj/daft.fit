package fit.daft.ui.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RouteStillMapTest {
    private val route = List(50) { RouteMapPoint(48.85 + it * 0.001, 2.30 + it * 0.002) }

    @Test
    fun tilesCoverTheMapAndTheRouteStaysAboveItsFoot() {
        val camera = assertNotNull(StillMap.camera(route, 1000f, 450f, 0.38f, 40f))
        route.forEach {
            val (x, y) = camera.project(it.latitude, it.longitude)
            assertTrue(x in 39f..961f && y in 39f..(450f * 0.62f - 39f), "$x,$y")
        }
        val tiles = StillMap.tiles(camera, 1000f, 450f, 500f, 16)
        assertTrue(tiles.minOf { it.left } <= 0f && tiles.maxOf { it.left + it.size } >= 1000f)
        assertTrue(tiles.minOf { it.top } <= 0f && tiles.maxOf { it.top + it.size } >= 450f)
        assertTrue(tiles.size <= 12, "${tiles.size}")
        // The tile under a point is the one web maps use for it.
        val m = MapProjection.latLonToMercator(route[0].latitude, route[0].longitude)
        val (px, py) = camera.project(route[0].latitude, route[0].longitude)
        val t = tiles.first { px >= it.left && px < it.left + it.size && py >= it.top && py < it.top + it.size }
        assertEquals((m.x * (1 shl t.z)).toInt() to (m.y * (1 shl t.z)).toInt(), t.x to t.y)
    }

    @Test
    fun aRouteOnTheSpotShowsItsSurroundings() {
        val camera = assertNotNull(StillMap.camera(List(3) { RouteMapPoint(48.85, 2.30) }, 1000f, 450f, 0f, 40f))
        assertTrue(camera.metersPerPixel(48.85) > 0.5)
        assertTrue(StillMap.tiles(camera, 1000f, 450f, 500f, 16).all { it.z <= 16 })
    }

    @Test
    fun aVectorStyleFallsBackToTilesThatCanBeDrawn() {
        assertEquals(MapStyleId.STANDARD, StillMap.style(MapBasemapSettings(style = MapStyleId.VECTOR)))
        assertEquals(MapStyleId.CYCLOSM, StillMap.style(MapBasemapSettings(style = MapStyleId.CYCLOSM)))
    }
}
