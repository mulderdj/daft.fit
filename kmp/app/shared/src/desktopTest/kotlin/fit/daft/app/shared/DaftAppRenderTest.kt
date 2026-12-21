package fit.daft.app.shared

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals

/** Renders the full DaftApp for every tab at COMPACT, MEDIUM and EXPANDED sizes. */
class DaftAppRenderTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-app-render-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking { container.boot() }
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private data class Size(val w: Int, val h: Int, val cls: DaftWindowSizeClass)

    private val sizes = listOf(
        Size(390, 844, DaftWindowSizeClass.COMPACT),
        Size(844, 390, DaftWindowSizeClass.MEDIUM),
        Size(1280, 800, DaftWindowSizeClass.EXPANDED),
    )

    @Test
    fun rendersAllSixTabsAtAllSizeClasses() {
        var rendered = 0
        for (size in sizes) {
            for (tab in DaftTabs.ALL) {
                val scene = ImageComposeScene(width = size.w, height = size.h, density = Density(1f)) {
                    DaftApp(
                        container = container,
                        initialTab = tab,
                        forcedSizeClass = size.cls,
                        preferNativeMap = false,
                    )
                }
                try {
                    scene.render(nanoTime = 0L)
                    val img = scene.render(nanoTime = 16_000_000L)
                    assertEquals(size.w, img.width, "$tab @ ${size.cls}")
                    assertEquals(size.h, img.height, "$tab @ ${size.cls}")
                    rendered++
                } finally {
                    scene.close()
                }
            }
        }
        assertEquals(18, rendered)
    }
}
