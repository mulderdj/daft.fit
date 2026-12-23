package fit.daft.ui.maps

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** Normalized Web-Mercator coordinate in `[0, 1] x [0, 1]` (origin top-left). */
data class MercatorPoint(
    val x: Double,
    val y: Double,
)

/** Axis-aligned geographic bounding box (WGS-84 degrees). */
data class RouteBounds(
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
) {
    val centerLat: Double get() = (minLat + maxLat) * 0.5
    val centerLon: Double get() = (minLon + maxLon) * 0.5

    companion object {
        fun fromPoints(points: List<RouteMapPoint>): RouteBounds? {
            if (points.isEmpty()) return null
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (p in points) {
                if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
                if (p.latitude < minLat) minLat = p.latitude
                if (p.latitude > maxLat) maxLat = p.latitude
                if (p.longitude < minLon) minLon = p.longitude
                if (p.longitude > maxLon) maxLon = p.longitude
            }
            if (!minLat.isFinite() || !maxLat.isFinite()) return null
            return RouteBounds(minLat, maxLat, minLon, maxLon)
        }
    }
}

/** Fitted Web-Mercator viewport transform for [CanvasRouteMapFallback]. */
data class MapCameraTransform(
    val scale: Double,
    val offsetX: Double,
    val offsetY: Double,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    fun project(lat: Double, lon: Double): Pair<Float, Float> {
        val m = MapProjection.latLonToMercator(lat, lon)
        val x = (m.x * scale + offsetX + panX).toFloat()
        val y = (m.y * scale + offsetY + panY).toFloat()
        return x to y
    }

    fun metersPerPixel(centerLat: Double): Double {
        val worldCircumference = 40_075_016.686
        val latRad = centerLat.coerceIn(-85.0, 85.0) * PI / 180.0
        val effectiveScale = (scale * zoom).coerceAtLeast(1e-9)
        return (worldCircumference * cos(latRad)) / effectiveScale
    }

    companion object {
        fun fit(
            bounds: RouteBounds,
            widthPx: Float,
            heightPx: Float,
            paddingPx: Float = 24f,
            zoom: Float = 1f,
            panX: Float = 0f,
            panY: Float = 0f,
        ): MapCameraTransform {
            val w = (widthPx - paddingPx * 2f).coerceAtLeast(1f).toDouble()
            val h = (heightPx - paddingPx * 2f).coerceAtLeast(1f).toDouble()
            val nw = MapProjection.latLonToMercator(bounds.maxLat, bounds.minLon)
            val se = MapProjection.latLonToMercator(bounds.minLat, bounds.maxLon)
            val spanX = kotlin.math.abs(se.x - nw.x).takeIf { it > 1e-7 } ?: 0.0005
            val spanY = kotlin.math.abs(se.y - nw.y).takeIf { it > 1e-7 } ?: 0.0005
            val baseScale = minOf(w / spanX, h / spanY)
            val z = zoom.coerceIn(1f, 32f).toDouble()
            val finalScale = baseScale * z
            val cx = (nw.x + se.x) * 0.5
            val cy = (nw.y + se.y) * 0.5
            val offsetX = widthPx.toDouble() * 0.5 - cx * finalScale
            val offsetY = heightPx.toDouble() * 0.5 - cy * finalScale
            val maxPanX = (widthPx * (z.toFloat() - 1f) * 0.75f).coerceAtLeast(0f)
            val maxPanY = (heightPx * (z.toFloat() - 1f) * 0.75f).coerceAtLeast(0f)
            return MapCameraTransform(
                scale = finalScale,
                offsetX = offsetX,
                offsetY = offsetY,
                zoom = z.toFloat(),
                panX = panX.coerceIn(-maxPanX, maxPanX),
                panY = panY.coerceIn(-maxPanY, maxPanY),
            )
        }
    }
}

/** Segment cropper start/end indices into a route point list. */
data class SegmentHandleState(
    val startIndex: Int,
    val endIndex: Int,
)

/**
 * Pure Web-Mercator projection, distance, scale bar, and segment handle math.
 */
object MapProjection {
    const val MAX_MERCATOR_LAT: Double = 85.05112878
    private const val EARTH_RADIUS_M: Double = 6_371_008.8

    fun latLonToMercator(lat: Double, lon: Double): MercatorPoint {
        val clampedLat = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        val clampedLon = lon.coerceIn(-180.0, 180.0)
        val x = (clampedLon + 180.0) / 360.0
        val latRad = clampedLat * PI / 180.0
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) * 0.5
        return MercatorPoint(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
    }

    fun mercatorToLatLon(x: Double, y: Double): Pair<Double, Double> {
        val lon = x.coerceIn(0.0, 1.0) * 360.0 - 180.0
        val n = PI - 2.0 * PI * y.coerceIn(0.0, 1.0)
        val lat = (180.0 / PI) * atan(sinh(n))
        return lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT) to lon
    }

    fun haversineMeters(a: RouteMapPoint, b: RouteMapPoint): Double {
        val dLat = (b.latitude - a.latitude) * PI / 180.0
        val dLon = (b.longitude - a.longitude) * PI / 180.0
        val lat1 = a.latitude * PI / 180.0
        val lat2 = b.latitude * PI / 180.0
        val s1 = sin(dLat * 0.5)
        val s2 = sin(dLon * 0.5)
        val h = s1 * s1 + cos(lat1) * cos(lat2) * s2 * s2
        return 2.0 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
    }

    /**
     * Estimates a Web-Mercator zoom level fitting [bounds] inside `[widthPx, heightPx]`, for a world of
     * `tileSize * 2^zoom` units. MapLibre counts 512-unit tiles in dp: see [mapLibreFitZoom].
     */
    fun estimateZoomLevel(bounds: RouteBounds, widthPx: Float, heightPx: Float, paddingPx: Float = 48f, tileSize: Double = 256.0): Double {
        val nw = latLonToMercator(bounds.maxLat, bounds.minLon)
        val se = latLonToMercator(bounds.minLat, bounds.maxLon)
        val spanX = kotlin.math.abs(se.x - nw.x).takeIf { it > 1e-6 } ?: 0.0005
        val spanY = kotlin.math.abs(se.y - nw.y).takeIf { it > 1e-6 } ?: 0.0005
        val availW = (widthPx - paddingPx * 2f).coerceAtLeast(64f).toDouble()
        val availH = (heightPx - paddingPx * 2f).coerceAtLeast(64f).toDouble()
        val zoomX = kotlin.math.log2(availW / (tileSize * spanX))
        val zoomY = kotlin.math.log2(availH / (tileSize * spanY))
        return minOf(zoomX, zoomY).coerceIn(1.0, 17.5)
    }

    /** MapLibre's zoom fitting [bounds] in a map of `[widthDp, heightDp]`: 512 dp tiles, 24 dp margin. */
    fun mapLibreFitZoom(bounds: RouteBounds, widthDp: Float, heightDp: Float): Double =
        estimateZoomLevel(bounds, widthDp, heightDp, paddingPx = 24f, tileSize = 512.0)

    /** How many dp [meters] take on a MapLibre map at [zoom] (512 dp tiles). */
    fun metersToDp(meters: Double, latitude: Double, zoom: Double): Double =
        meters * 512.0 * 2.0.pow(zoom) / (40_075_016.686 * cos(latitude.coerceIn(-85.0, 85.0) * PI / 180.0))

    /** Picks a crisp metric scale bar length (`1`, `2`, `5` × `10^n`) fitting inside [maxWidthPx]. */
    fun niceScaleBarMeters(metersPerPixel: Double, maxWidthPx: Float = 120f): Pair<Double, Float> {
        if (!metersPerPixel.isFinite() || metersPerPixel <= 0.0 || maxWidthPx <= 0f) {
            return 100.0 to 60f
        }
        val rawMax = metersPerPixel * maxWidthPx
        val exp = kotlin.math.floor(kotlin.math.log10(rawMax))
        val base = 10.0.pow(exp)
        val meters = when {
            rawMax >= 5.0 * base -> 5.0 * base
            rawMax >= 2.0 * base -> 2.0 * base
            else -> base
        }
        val px = (meters / metersPerPixel).toFloat().coerceIn(8f, maxWidthPx)
        return meters to px
    }

    fun formatScaleMeters(meters: Double): String =
        if (meters >= 1000.0) {
            val km = meters / 1000.0
            if (km == km.toLong().toDouble()) "${km.toLong()} km" else "$km km"
        } else {
            "${meters.toLong()} m"
        }

    /** Clamps segment handles strictly to `0 <= start < end <= size - 1` when `size >= 2`. */
    fun clampSegmentHandles(start: Int, end: Int, size: Int): SegmentHandleState? {
        if (size < 2) return null
        val s = start.coerceIn(0, size - 2)
        val e = end.coerceIn(s + 1, size - 1)
        return SegmentHandleState(s, e)
    }
}

internal const val CORRIDOR_ARGB = 0xFF4FA3FF
internal const val CORRIDOR_ALPHA = 0.35f
