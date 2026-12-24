package fit.daft.ui.maps

import androidx.compose.ui.graphics.Color

/**
 * Pure GeoJSON and minimal offline MapLibre style builders shared by Android and Desktop
 * MapLibre implementations.
 */
object RouteGeoJson {

    private fun hexColor(argb: Long): String {
        val rgb = (argb and 0xFFFFFFL).toInt()
        return "#" + rgb.toString(16).padStart(6, '0').uppercase()
    }

    fun colorToHex(color: Color): String {
        val r = (color.red * 255f).toInt().coerceIn(0, 255)
        val g = (color.green * 255f).toInt().coerceIn(0, 255)
        val b = (color.blue * 255f).toInt().coerceIn(0, 255)
        return "#" + r.toString(16).padStart(2, '0') + g.toString(16).padStart(2, '0') + b.toString(16).padStart(2, '0')
    }

    /** Builds a GeoJSON FeatureCollection of LineString segments colored by power/zone. */
    fun routeLinesJson(
        points: List<RouteMapPoint>,
        defaultStrokeColor: Color,
    ): String {
        if (points.size < 2) return """{"type":"FeatureCollection","features":[]}"""
        val defaultHex = colorToHex(defaultStrokeColor)
        val sb = StringBuilder(points.size * 48)
        sb.append("""{"type":"FeatureCollection","features":[""")
        var firstFeature = true
        var segStart = 0
        while (segStart < points.size - 1) {
            val segHex = points[segStart].colorArgb?.let(::hexColor) ?: defaultHex
            var segEnd = segStart + 1
            while (segEnd < points.size - 1) {
                val nextHex = points[segEnd].colorArgb?.let(::hexColor) ?: defaultHex
                if (nextHex != segHex) break
                segEnd += 1
            }
            if (!firstFeature) sb.append(',')
            firstFeature = false
            sb.append("""{"type":"Feature","properties":{"color":"$segHex"},"geometry":{"type":"LineString","coordinates":[""")
            for (i in segStart..segEnd) {
                if (i > segStart) sb.append(',')
                val p = points[i]
                sb.append('[').append(p.longitude).append(',').append(p.latitude).append(']')
            }
            sb.append("]}}")
            segStart = segEnd
        }
        sb.append("]}")
        return sb.toString()
    }

    /** Builds a GeoJSON FeatureCollection of start, finish, cursor, beacon, and segment markers. */
    fun markersJson(
        points: List<RouteMapPoint>,
        cursorPoint: RouteMapPoint? = null,
        liveBeaconPosition: RouteMapPoint? = null,
        segmentHandles: SegmentHandleState? = null,
        partnerPosition: RouteMapPoint? = null,
    ): String {
        val sb = StringBuilder(512)
        sb.append("""{"type":"FeatureCollection","features":[""")
        var first = true
        fun addPoint(kind: String, color: String, radius: Double, pt: RouteMapPoint) {
            if (!first) sb.append(',')
            first = false
            sb.append("""{"type":"Feature","properties":{"kind":"$kind","color":"$color","radius":$radius},"geometry":{"type":"Point","coordinates":[${pt.longitude},${pt.latitude}]}}""")
        }
        if (points.isNotEmpty()) {
            addPoint("start", "#00CC99", 6.0, points.first())
            if (points.size >= 2) {
                addPoint("finish", "#FF4D4D", 6.0, points.last())
            }
        }
        if (segmentHandles != null && points.size >= 2) {
            val clamped = MapProjection.clampSegmentHandles(segmentHandles.startIndex, segmentHandles.endIndex, points.size)
            if (clamped != null) {
                addPoint("seg-start", "#FF9900", 7.0, points[clamped.startIndex])
                addPoint("seg-end", "#FF9900", 7.0, points[clamped.endIndex])
            }
        }
        if (liveBeaconPosition != null) {
            addPoint("beacon", "#33B5E5", 8.0, liveBeaconPosition)
        }
        if (partnerPosition != null) {
            addPoint("partner", "#F5A623", 7.0, partnerPosition)
        }
        if (cursorPoint != null) {
            addPoint("cursor", "#FFFFFF", 6.5, cursorPoint)
        }
        sb.append("]}")
        return sb.toString()
    }

    /** Minimal offline MapLibre style JSON (zero external network dependency). */
    fun minimalOfflineStyleJson(style: RouteMapStyle): String {
        val bg = if (style == RouteMapStyle.DARK) "#101112" else "#ECEEF0"
        return """
            {
              "version": 8,
              "name": "daft-offline-${style.name.lowercase()}",
              "sources": {},
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": { "background-color": "$bg" }
                }
              ]
            }
        """.trimIndent()
    }
}
