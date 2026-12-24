package fit.daft.app.shared

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onRoot
import kotlin.test.assertTrue

/**
 * Every enabled tap target on screen: no two neighbouring targets overlap (a target nested inside a
 * clickable row is fine), and each named target is at least 48dp in one dimension.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.assertTouchTargets(label: String, minTargets: Int) {
    waitForIdle()
    // Targets scrolled fully out of view have empty bounds; a target cut by the viewport edge is only partly measurable.
    val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
        .fetchSemanticsNodes()
        .filter { it.config.getOrNull(SemanticsProperties.Disabled) == null }
        .map { it to visibleTouchBounds(it) }
        .filter { (_, r) -> r.width > 0.5f && r.height > 0.5f }
    val root = onRoot().fetchSemanticsNode().boundsInRoot
    assertTrue(nodes.size >= minTargets, "$label: found only ${nodes.size} tap targets")
    val boxes = nodes
    val overlaps = mutableListOf<String>()
    for (i in boxes.indices) for (j in i + 1 until boxes.size) {
        val (a, ra) = boxes[i]
        val (b, rb) = boxes[j]
        if (contains(ra, rb) || contains(rb, ra)) continue
        val x = ra.intersect(rb)
        if (x.width > 0.5f && x.height > 0.5f) overlaps += "${targetName(a)} $ra x ${targetName(b)} $rb"
    }
    assertTrue(overlaps.isEmpty(), "$label overlapping touch targets:\n" + overlaps.joinToString("\n"))
    val cut = { r: Rect -> r.top <= root.top + 0.5f || r.bottom >= root.bottom - 0.5f }
    val small = boxes.filter { (n, r) -> targetName(n).isNotBlank() && !cut(r) && r.height < 47.5f && r.width < 47.5f }
    assertTrue(small.isEmpty(), "$label targets under 48dp: " + small.joinToString { (n, r) -> "${targetName(n)} $r" })
}

/** Touch bounds cut to every scrolling ancestor: a scroller clips hit testing, so what lies past its edge can't be tapped. */
private fun visibleTouchBounds(n: SemanticsNode): Rect {
    var r = n.touchBoundsInRoot
    var p = n.parent
    while (p != null) {
        val scrolls = p.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null ||
            p.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
        if (scrolls) r = r.intersect(p.boundsInRoot)
        p = p.parent
    }
    return r
}

private fun contains(outer: Rect, inner: Rect) =
    outer.left <= inner.left + 0.5f && outer.top <= inner.top + 0.5f && outer.right >= inner.right - 0.5f && outer.bottom >= inner.bottom - 0.5f

internal fun targetName(n: SemanticsNode): String =
    (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString()
        ?: n.children.flatMap { c -> c.config.getOrNull(SemanticsProperties.Text) ?: emptyList() }.joinToString()).take(40)
