package fit.daft.ui.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Fetches and decodes one map tile; null when it can't be had (offline, refused). */
internal expect suspend fun loadMapTile(url: String): ImageBitmap?

/** One tile of a still map and where its top left corner goes, in pixels. */
internal data class StillTile(val z: Int, val x: Int, val y: Int, val left: Float, val top: Float, val size: Float) {
    fun url(template: String): String =
        template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
}

internal object StillMap {
    /** Shorter routes than this many degrees are shown in their surroundings instead of filling the map. */
    private const val MIN_SPAN = 0.004

    /** The route fitted in the part of the map above its foot. */
    fun camera(points: List<RouteMapPoint>, width: Float, height: Float, foot: Float, padding: Float): MapCameraTransform? {
        val b = RouteBounds.fromPoints(points) ?: return null
        val lat = ((MIN_SPAN - (b.maxLat - b.minLat)) / 2).coerceAtLeast(0.0)
        val lon = ((MIN_SPAN - (b.maxLon - b.minLon)) / 2).coerceAtLeast(0.0)
        val wide = RouteBounds(b.minLat - lat, b.maxLat + lat, b.minLon - lon, b.maxLon + lon)
        return MapCameraTransform.fit(wide, width, height * (1f - foot), padding)
    }

    /** The tiles that cover the map, at the zoom where a 256 px tile is about [tilePx] on screen. */
    fun tiles(camera: MapCameraTransform, width: Float, height: Float, tilePx: Float, maxZoom: Int): List<StillTile> {
        val z = log2(camera.scale / tilePx).roundToInt().coerceIn(0, maxZoom)
        val n = 1 shl z
        val size = camera.scale / 2.0.pow(z)
        val xs = floor(-camera.offsetX / size).toInt()..<ceil((width - camera.offsetX) / size).toInt()
        val ys = floor(-camera.offsetY / size).toInt()..<ceil((height - camera.offsetY) / size).toInt()
        return ys.filter { it in 0 until n }.flatMap { y ->
            xs.map { x -> StillTile(z, x.mod(n), y, (camera.offsetX + x * size).toFloat(), (camera.offsetY + y * size).toFloat(), size.toFloat()) }
        }
    }

    /** The raster style behind a still map: the rider's own, or the standard one where theirs has no tiles to draw. */
    fun style(settings: MapBasemapSettings): MapStyleId = if (settings.style.vector) MapStyleId.STANDARD else settings.style

    private const val KEPT = 64
    private val loads = Semaphore(4)

    /** Replaced as a whole, never changed: outside Android's main thread several tiles can come in at once. */
    @OptIn(ExperimentalAtomicApi::class)
    private val kept = AtomicReference<Map<String, ImageBitmap>>(emptyMap())

    @OptIn(ExperimentalAtomicApi::class)
    fun cached(url: String): ImageBitmap? = kept.load()[url]

    @OptIn(ExperimentalAtomicApi::class)
    suspend fun load(url: String, fetch: suspend (String) -> ImageBitmap? = ::loadMapTile): ImageBitmap? {
        val image = cached(url) ?: loads.withPermit { cached(url) ?: fetch(url) } ?: return null
        while (true) {
            val old = kept.load()
            // Last used at the end, the longest unused out first.
            val next = (old - url + (url to image)).entries.toList().takeLast(KEPT).associate { it.key to it.value }
            if (kept.compareAndSet(old, next)) return image
        }
    }
}

/**
 * A small map of a route that doesn't move, for lists: tiles and the line drawn on a canvas, so a feed
 * full of them scrolls without a live map view in each card. [foot] is the share at the bottom that
 * something else is laid over; the route is fitted above it.
 */
@Composable
fun RouteStillMap(
    points: List<RouteMapPoint>,
    style: RouteMapStyle,
    strokeColor: Color,
    modifier: Modifier = Modifier,
    foot: Float = 0f,
) {
    val settings = LocalMapBasemap.current
    val light = settings.light(style)
    val mapStyle = StillMap.style(settings)
    val template = remember(settings, light) {
        MapBasemap.tileTemplate(mapStyle, light, MapKeys.keyFor(settings.keys, mapStyle), settings.customUrl)
    }
    val density = LocalDensity.current.density
    var size by remember { mutableStateOf(IntSize.Zero) }
    val camera = remember(points, size, foot) {
        if (size == IntSize.Zero) null else StillMap.camera(points, size.width.toFloat(), size.height.toFloat(), foot, 14f * density)
    }
    val tiles = remember(camera, template) {
        if (camera == null || template == null) emptyList()
        else StillMap.tiles(camera, size.width.toFloat(), size.height.toFloat(), 192f * density, mapStyle.maxZoom)
    }
    val images = remember(tiles) {
        mutableStateMapOf<StillTile, ImageBitmap>().apply { tiles.forEach { t -> StillMap.cached(t.url(template!!))?.let { put(t, it) } } }
    }
    val preview = LocalInspectionMode.current
    LaunchedEffect(tiles) {
        if (!preview) tiles.filter { it !in images }.forEach { t -> launch { StillMap.load(t.url(template!!))?.let { images[t] = it } } }
    }
    val route = remember(camera) {
        Path().apply {
            if (camera != null) points.forEachIndexed { i, p ->
                val (x, y) = camera.project(p.latitude, p.longitude)
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
    }
    Box(modifier.background(if (light) Color(0xFFECEEF0) else Color(0xFF101112)).clipToBounds().onSizeChanged { size = it }) {
        Canvas(Modifier.fillMaxSize()) {
            tiles.forEach { t ->
                val image = images[t] ?: return@forEach
                // Whole pixels up to the next tile's edge, so no seam shows between them.
                val left = floor(t.left).toInt()
                val top = floor(t.top).toInt()
                drawImage(
                    image,
                    dstOffset = IntOffset(left, top),
                    dstSize = IntSize(floor(t.left + t.size).toInt() - left, floor(t.top + t.size).toInt() - top),
                    filterQuality = FilterQuality.Medium,
                )
            }
            drawPath(route, strokeColor, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (images.isNotEmpty()) {
            Text(
                mapStyle.attribution,
                Modifier.align(Alignment.TopEnd).padding(horizontal = 6.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 12.sp),
                color = if (light) Color(0xFF4A4F55) else Color(0xFFB4B9BF),
                maxLines = 1,
            )
        }
    }
}
