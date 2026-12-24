package fit.daft.ui.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapBasemapTest {
    @Test
    fun tenStylesInCapacitorOrder() {
        assertEquals(
            listOf("standard", "vector", "terrain", "cyclosm", "satellite", "osm", "mapy", "thunderforest", "maptiler", "custom"),
            MapStyleId.entries.map { it.id },
        )
        assertEquals(MapStyleId.STANDARD, MapStyleId.of("nope"))
    }

    @Test
    fun standardFollowsMapColours() {
        val auto = MapBasemapSettings()
        val dark = MapBasemap.source(auto, RouteMapStyle.DARK) as BasemapSource.StyleJson
        assertTrue("World_Dark_Gray_Base" in dark.json)
        val light = MapBasemap.source(auto, RouteMapStyle.LIGHT) as BasemapSource.StyleJson
        assertTrue("World_Light_Gray_Base" in light.json)
        val forced = MapBasemap.source(auto.copy(tone = MapTone.LIGHT), RouteMapStyle.DARK) as BasemapSource.StyleJson
        assertTrue("World_Light_Gray_Base" in forced.json)
        assertTrue("\"maxzoom\":16" in dark.json && "© Esri" in dark.json)
    }

    @Test
    fun vectorStylesUseStyleUrls() {
        val v = MapBasemap.source(MapBasemapSettings(style = MapStyleId.VECTOR), RouteMapStyle.DARK)
        assertEquals(BasemapSource.StyleUrl("https://tiles.openfreemap.org/styles/dark"), v)
        assertNull(MapBasemap.source(MapBasemapSettings(style = MapStyleId.MAPTILER), RouteMapStyle.DARK))
        val keys = MapKeys.withKey("", MapStyleId.MAPTILER, "k1")
        val m = MapBasemap.source(MapBasemapSettings(style = MapStyleId.MAPTILER, keys = keys), RouteMapStyle.LIGHT)
        assertEquals(BasemapSource.StyleUrl("https://api.maptiler.com/maps/outdoor-v4/style.json?key=k1"), m)
    }

    @Test
    fun keyedRasterStylesNeedTheirKey() {
        assertNull(MapBasemap.source(MapBasemapSettings(style = MapStyleId.MAPY), RouteMapStyle.DARK))
        val keys = MapKeys.withKey(MapKeys.withKey("", MapStyleId.MAPY, "a b"), MapStyleId.THUNDERFOREST, "tf")
        assertEquals("a b", MapKeys.keyFor(keys, MapStyleId.MAPY))
        assertEquals("tf", MapKeys.keyFor(keys, MapStyleId.THUNDERFOREST))
        assertEquals("", MapKeys.keyFor(keys, MapStyleId.MAPTILER))
        val mapy = MapBasemap.source(MapBasemapSettings(style = MapStyleId.MAPY, keys = keys), RouteMapStyle.DARK) as BasemapSource.StyleJson
        assertTrue("apikey=a%20b" in mapy.json)
        // Clearing a key drops it; an old plain-string key still serves every provider.
        assertEquals("", MapKeys.keyFor(MapKeys.withKey(keys, MapStyleId.MAPY, ""), MapStyleId.MAPY))
        assertEquals("old", MapKeys.keyFor("old", MapStyleId.THUNDERFOREST))
    }

    @Test
    fun customNeedsAnHttpUrlAndFillsTheKey() {
        assertNull(MapBasemap.source(MapBasemapSettings(style = MapStyleId.CUSTOM, customUrl = "file:///x/{z}"), RouteMapStyle.DARK))
        val keys = MapKeys.withKey("", MapStyleId.CUSTOM, "zz")
        val c = MapBasemap.source(
            MapBasemapSettings(style = MapStyleId.CUSTOM, keys = keys, customUrl = "https://t.example/{z}/{x}/{y}.png?k={key}"),
            RouteMapStyle.DARK,
        ) as BasemapSource.StyleJson
        assertTrue("https://t.example/{z}/{x}/{y}.png?k=zz" in c.json)
    }

    @Test
    fun rasterStylesForEveryOpenProvider() {
        for (s in listOf(MapStyleId.TERRAIN, MapStyleId.CYCLOSM, MapStyleId.SATELLITE, MapStyleId.OSM)) {
            val src = MapBasemap.source(MapBasemapSettings(style = s), RouteMapStyle.DARK) as BasemapSource.StyleJson
            assertTrue("\"type\":\"raster\"" in src.json && "\"maxzoom\":${s.maxZoom}" in src.json, s.id)
        }
    }
}
