package fit.daft.app.shared

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * On the Ride tab every touch target is at least 48dp (where the layout allows) and no two
 * neighbouring touch targets overlap, on a phone in portrait and in landscape.
 */
@OptIn(ExperimentalTestApi::class)
class RideHitboxTest {
    private lateinit var dir: File
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-hitbox-").toFile()
        container = AppContainer(TestPlatformServices(dir))
        runBlocking { container.boot() }
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    @Test
    fun phonePortrait() = check(390, 844, DaftWindowSizeClass.COMPACT)

    @Test
    fun phoneLandscape() = check(844, 390, DaftWindowSizeClass.MEDIUM)

    private fun check(w: Int, h: Int, cls: DaftWindowSizeClass) = runDesktopComposeUiTest(width = w, height = h) {
        setContent {
            DaftApp(container = container, initialTab = DaftTabs.RIDE, forcedSizeClass = cls, preferNativeMap = false)
        }
        assertTouchTargets("Ride ${w}x$h", minTargets = 10)
    }
}
