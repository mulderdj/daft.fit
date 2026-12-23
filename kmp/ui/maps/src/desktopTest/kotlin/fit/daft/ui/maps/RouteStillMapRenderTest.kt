package fit.daft.ui.maps

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import com.sun.net.httpserver.HttpServer
import fit.daft.ui.designsystem.DaftTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import javax.imageio.ImageIO
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteStillMapRenderTest {
    /** Tiles of several maps come in on several threads at once. */
    @Test
    fun keepsTilesThatComeInTogether() = runBlocking(Dispatchers.Default) {
        repeat(20_000) { i -> launch { StillMap.load("together/${i % 500}") { yield(); ImageBitmap(1, 1) } } }
    }

    /** Tiles from a local server land behind the line, edge to edge, each asked for once. */
    @Test
    fun drawsTheTilesBehindTheRoute() {
        val asked = ConcurrentLinkedQueue<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { x ->
            asked += x.requestURI.path
            val (tx, ty) = x.requestURI.path.removeSuffix(".png").split("/").takeLast(2).map { it.toInt() }
            val tile = BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB)
            val g = tile.createGraphics()
            g.color = if ((tx + ty) % 2 == 0) java.awt.Color(0, 90, 0) else java.awt.Color(0, 140, 0)
            g.fillRect(0, 0, 256, 256)
            g.dispose()
            val bytes = ByteArrayOutputStream().also { ImageIO.write(tile, "png", it) }.toByteArray()
            x.sendResponseHeaders(200, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        server.start()
        val settings = MapBasemapSettings(style = MapStyleId.CUSTOM, customUrl = "http://127.0.0.1:${server.address.port}/{z}/{x}/{y}.png")
        val route = List(200) { RouteMapPoint(48.85 + it * 0.0002, 2.30 + sin(it * 0.05) * 0.03) }
        val scene = ImageComposeScene(width = 1000, height = 450, density = Density(2.6f)) {
            DaftTheme(darkTheme = true) {
                CompositionLocalProvider(LocalMapBasemap provides settings) {
                    RouteStillMap(route, RouteMapStyle.DARK, Color.Cyan, Modifier.fillMaxSize(), foot = 0.38f)
                }
            }
        }
        try {
            fun offMap(): Int {
                val px = scene.render().toComposeImageBitmap().toPixelMap()
                return (0 until 450 step 3).sumOf { y -> (0 until 1000 step 3).count { x -> px[x, y].green < 0.3f } }
            }
            val end = System.currentTimeMillis() + 10_000
            while (offMap() > 0 && System.currentTimeMillis() < end) Thread.sleep(50)
            assertEquals("no gaps between the tiles", 0, offMap())
            assertTrue(asked.isNotEmpty())
            assertEquals(asked.toSet().size, asked.size)
            File("build/still-map.png").writeBytes(scene.render().encodeToData()!!.bytes)
        } finally {
            scene.close()
            server.stop(0)
        }
    }
}
