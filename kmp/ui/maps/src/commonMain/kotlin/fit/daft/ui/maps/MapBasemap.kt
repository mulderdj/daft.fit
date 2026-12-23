package fit.daft.ui.maps

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The map styles of the Capacitor app (route-map.js MAP_PROVIDERS, models.js mapStyle), in its
 * order. [keyed] styles need the rider's API key; [vector] ones are drawn from a MapLibre style
 * URL, the rest from raster tiles.
 */
enum class MapStyleId(val id: String, val label: String, val maxZoom: Int, val attribution: String, val keyed: Boolean = false, val vector: Boolean = false) {
    STANDARD("standard", "Standard", 16, "© Esri"),
    VECTOR("vector", "Vector", 19, "© OpenFreeMap · © OpenMapTiles · © OpenStreetMap", vector = true),
    TERRAIN("terrain", "Terrain", 17, "© OSM · OpenTopoMap"),
    CYCLOSM("cyclosm", "CyclOSM", 18, "© OSM · CyclOSM"),
    SATELLITE("satellite", "Satellite", 18, "© Esri"),
    OSM("osm", "OSM", 18, "© OpenStreetMap"),
    MAPY("mapy", "Mapy.com", 19, "© Seznam.cz · Mapy.com", keyed = true),
    THUNDERFOREST("thunderforest", "Thunderforest", 18, "© OSM · Thunderforest", keyed = true),
    MAPTILER("maptiler", "MapTiler", 19, "© MapTiler · © OpenStreetMap", keyed = true, vector = true),
    CUSTOM("custom", "Custom", 18, "© Map tiles", keyed = true),
    ;

    companion object {
        fun of(id: String?): MapStyleId = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

/** Map colours: as the app's theme, always light, always dark (Capacitor's mapTone). */
enum class MapTone(val id: String) {
    AUTO("auto"), LIGHT("light"), DARK("dark");

    companion object {
        fun of(id: String?): MapTone = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * The rider's map keys, one per keyed provider, kept as one JSON setting exactly like the
 * Capacitor app's `mapApiKey` (map-keys.js): `{"mapy":"…","thunderforest":"…"}`, or a plain
 * string from before there was one per provider, which serves every provider.
 */
object MapKeys {
    private val keyed = MapStyleId.entries.filter { it.keyed }.map { it.id }

    data class Parsed(val shared: String, val keys: Map<String, String>)

    fun parse(raw: String?): Parsed {
        val s = raw.orEmpty().trim()
        if (s.startsWith("{")) {
            val o = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()
            if (o != null) {
                val keys = keyed.mapNotNull { k -> (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { k to it } }.toMap()
                return Parsed((o["*"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty(), keys)
            }
        }
        return Parsed(s, emptyMap())
    }

    /** The key for this style ("" when none). */
    fun keyFor(raw: String?, style: MapStyleId): String {
        if (!style.keyed) return ""
        val p = parse(raw)
        return p.keys[style.id] ?: p.shared
    }

    /** The setting with this style's key set, or cleared (back to the shared one). */
    fun withKey(raw: String?, style: MapStyleId, key: String): String {
        if (!style.keyed) return raw.orEmpty().trim()
        val p = parse(raw)
        val keys = p.keys.toMutableMap()
        val k = key.trim()
        if (k.isNotEmpty()) keys[style.id] = k else keys.remove(style.id)
        val out = LinkedHashMap<String, String>()
        if (p.shared.isNotEmpty()) out["*"] = p.shared
        out.putAll(keys)
        if (out.isEmpty()) return ""
        return JsonObject(out.mapValues { JsonPrimitive(it.value) }).toString()
    }
}

/** What every map draws behind its route, from Settings > Appearance. */
data class MapBasemapSettings(
    val style: MapStyleId = MapStyleId.STANDARD,
    val tone: MapTone = MapTone.AUTO,
    /** The keys setting as stored ([MapKeys]). */
    val keys: String = "",
    /** Custom style: a tile URL with {z}, {x}, {y} and optionally {key}. */
    val customUrl: String = "",
) {
    /** Light map tiles for an app in [appStyle], after Map colours. */
    fun light(appStyle: RouteMapStyle): Boolean = when (tone) {
        MapTone.LIGHT -> true
        MapTone.DARK -> false
        MapTone.AUTO -> appStyle == RouteMapStyle.LIGHT
    }
}

/** The map settings the app provides to every [RouteMap] (DaftApp sets it from the rider's settings). */
val LocalMapBasemap = staticCompositionLocalOf { MapBasemapSettings() }

/** How MapLibre draws a basemap: a style URL, or a style document we build; null = no basemap (offline fill). */
sealed interface BasemapSource {
    data class StyleUrl(val url: String) : BasemapSource
    data class StyleJson(val json: String) : BasemapSource
}

object MapBasemap {
    /** The tile URL template ({z}/{x}/{y}) of a raster style; null when it needs a key or URL the rider hasn't given. */
    fun tileTemplate(style: MapStyleId, light: Boolean, key: String, customUrl: String): String? = when (style) {
        MapStyleId.TERRAIN -> "https://a.tile.opentopomap.org/{z}/{x}/{y}.png"
        MapStyleId.CYCLOSM -> "https://a.tile-cyclosm.openstreetmap.fr/cyclosm/{z}/{x}/{y}.png"
        MapStyleId.SATELLITE -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"
        MapStyleId.OSM -> "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
        MapStyleId.MAPY -> key.trim().takeIf { it.isNotEmpty() }?.let { "https://api.mapy.com/v1/maptiles/outdoor/256/{z}/{x}/{y}?apikey=${encode(it)}" }
        MapStyleId.THUNDERFOREST -> key.trim().takeIf { it.isNotEmpty() }?.let { "https://tile.thunderforest.com/cycle/{z}/{x}/{y}.png?apikey=${encode(it)}" }
        MapStyleId.CUSTOM -> customUrl.trim().takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
            ?.replace("{key}", encode(key.trim()))
        MapStyleId.STANDARD ->
            if (light) "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Light_Gray_Base/MapServer/tile/{z}/{y}/{x}"
            else "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/{z}/{y}/{x}"
        MapStyleId.VECTOR, MapStyleId.MAPTILER -> null
    }

    /** The style URL of a vector style (vector-basemap.js); null when it needs a key the rider hasn't given. */
    fun vectorStyleUrl(style: MapStyleId, light: Boolean, key: String): String? = when (style) {
        MapStyleId.VECTOR -> "https://tiles.openfreemap.org/styles/${if (light) "liberty" else "dark"}"
        MapStyleId.MAPTILER -> key.trim().takeIf { it.isNotEmpty() }
            ?.let { "https://api.maptiler.com/maps/${if (light) "outdoor-v4" else "outdoor-v4-dark"}/style.json?key=${encode(it)}" }
        else -> null
    }

    /** The basemap for these settings in an app drawn in [appStyle]; null = the plain offline fill. */
    fun source(settings: MapBasemapSettings, appStyle: RouteMapStyle): BasemapSource? {
        val light = settings.light(appStyle)
        val key = MapKeys.keyFor(settings.keys, settings.style)
        if (settings.style.vector) return vectorStyleUrl(settings.style, light, key)?.let { BasemapSource.StyleUrl(it) }
        val tiles = tileTemplate(settings.style, light, key, settings.customUrl) ?: return null
        return BasemapSource.StyleJson(rasterStyleJson(tiles, settings.style, light))
    }

    /** A MapLibre style with one raster source, over the offline fill so gaps never flash white. */
    fun rasterStyleJson(tiles: String, style: MapStyleId, light: Boolean): String {
        val bg = if (light) "#ECEEF0" else "#101112"
        val t = JsonPrimitive(tiles).toString()
        val attr = JsonPrimitive(style.attribution).toString()
        return """{"version":8,"name":"daft-${style.id}","sources":{"basemap":{"type":"raster","tiles":[$t],"tileSize":256,"maxzoom":${style.maxZoom},"attribution":$attr}},""" +
            """"layers":[{"id":"background","type":"background","paint":{"background-color":"$bg"}},{"id":"basemap","type":"raster","source":"basemap"}]}"""
    }

    private fun encode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            if (c.toChar().isLetterOrDigit() && c < 128 || c.toChar() in "-_.~") append(c.toChar())
            else append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
    }
}
