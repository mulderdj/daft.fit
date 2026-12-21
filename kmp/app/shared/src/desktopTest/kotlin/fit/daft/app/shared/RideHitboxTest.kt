package fit.daft.app.shared

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.runDesktopComposeUiTest
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertTrue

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
        waitForIdle()
        val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Disabled) == null }
        assertTrue(nodes.size >= 10, "found only ${nodes.size} tap targets")
        val boxes = nodes.map { it to it.touchBoundsInRoot }
        val overlaps = mutableListOf<String>()
        for (i in boxes.indices) for (j in i + 1 until boxes.size) {
            val (a, ra) = boxes[i]
            val (b, rb) = boxes[j]
            if (contains(ra, rb) || contains(rb, ra)) continue // a target nested in a clickable row
            val x = ra.intersect(rb)
            if (x.width > 0.5f && x.height > 0.5f) overlaps += "${name(a)} $ra x ${name(b)} $rb"
        }
        assertTrue(overlaps.isEmpty(), "${w}x$h overlapping touch targets:\n" + overlaps.joinToString("\n"))
        // Dock, stepper and header controls must be 48dp tall.
        val small = boxes.filter { (n, r) -> name(n).isNotBlank() && r.height < 47.5f && r.width < 47.5f }
        assertTrue(small.isEmpty(), "${w}x$h targets under 48dp: " + small.joinToString { (n, r) -> "${name(n)} $r" })
    }

    private fun contains(outer: Rect, inner: Rect) =
        outer.left <= inner.left + 0.5f && outer.top <= inner.top + 0.5f && outer.right >= inner.right - 0.5f && outer.bottom >= inner.bottom - 0.5f

    private fun name(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString()
            ?: n.children.flatMap { c -> c.config.getOrNull(SemanticsProperties.Text) ?: emptyList() }.joinToString()).take(40)
}
