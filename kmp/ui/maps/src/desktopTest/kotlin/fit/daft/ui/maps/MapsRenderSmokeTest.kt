package fit.daft.ui.maps

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.designsystem.DaftTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MapsRenderSmokeTest {

    private fun render(width: Int = 800, height: Int = 600, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(darkTheme = true) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    @Test
    fun routeMapFallbackAndElevationProfileRenderHeadlessly() {
        val route = List(120) { i ->
            RouteMapPoint(
                latitude = 45.05 + i * 0.0005,
                longitude = 6.02 + kotlin.math.sin(i * 0.12) * 0.02,
                colorArgb = if (i % 3 == 0) 0xFFF8524B else 0xFF00CC99,
            )
        }
        val elevations = List(120) { i -> 700.0 + i * 8.5 + kotlin.math.sin(i * 0.2) * 20.0 }
        val cursor = ChartCursorState().apply { setFromIndex(42, route.size) }
        val handles = SegmentHandleState(startIndex = 20, endIndex = 80)

        // Confirm headless Desktop gracefully reports native MapLibre unavailable and falls back
        assertFalse("Headless Linux JVM should fall back safely", isNativeMapLibreSupported())

        render {
            Column(modifier = Modifier.fillMaxSize()) {
                RouteMap(
                    points = route,
                    style = RouteMapStyle.DARK,
                    cursorState = cursor,
                    liveBeaconPosition = route[60],
                    segmentHandles = handles,
                    modifier = Modifier.fillMaxWidth().height(420.dp),
                )
                ElevationProfile(
                    elevationsMeters = elevations,
                    cursorState = cursor,
                    segmentHandles = handles,
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                )
            }
        }

        // Light fallback + empty + single-point edge cases
        render {
            CanvasRouteMapFallback(
                points = route,
                style = RouteMapStyle.LIGHT,
                cursorState = cursor,
                modifier = Modifier.fillMaxSize(),
            )
        }
        render {
            Column(modifier = Modifier.fillMaxSize()) {
                CanvasRouteMapFallback(emptyList(), modifier = Modifier.fillMaxWidth().height(250.dp))
                ElevationProfile(emptyList(), modifier = Modifier.fillMaxWidth().height(150.dp))
                ElevationProfile(listOf(420.0), modifier = Modifier.fillMaxWidth().height(150.dp))
            }
        }
    }
}
