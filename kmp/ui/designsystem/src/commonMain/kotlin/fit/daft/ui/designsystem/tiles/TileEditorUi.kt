package fit.daft.ui.designsystem.tiles

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.animateSizeAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.OnShortcut
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.daftKeepsEdgeDrags
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.tone
import kotlin.math.roundToInt

/** Draws a tile's own content; [GridTile] says how large it stands on the grid. */
typealias TileContent = @Composable (tile: GridTile, modifier: Modifier) -> Unit

/** A page of tiles, still or being edited. [index] is its number among the pages of [editor]. */
@Composable
fun DaftTileGrid(
    editor: TileEditor,
    index: Int,
    rowHeight: Dp,
    nameOf: @Composable (String) -> String,
    modifier: Modifier = Modifier,
    /** Room under the last tile. */
    bottomRoom: Dp = 0.dp,
    empty: (@Composable () -> Unit)? = null,
    scroll: ScrollState = rememberScrollState(),
    tile: TileContent,
) {
    val density = LocalDensity.current
    val gap = DaftThemeTokens.spacing.s2
    val view = remember(scroll) { TilePage(scroll) }
    DisposableEffect(view, index) {
        editor.views[index] = view
        onDispose { if (editor.views[index] === view) editor.views.remove(index) }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val cols = editor.grid.cols
        val cell = with(density) { CellSize((maxWidth.toPx() - gap.toPx() * (cols - 1)) / cols, rowHeight.toPx(), gap.toPx()) }
        if (view.cell != cell) view.cell = cell
        val tiles = editor.pages.getOrElse(index) { emptyList() }
        val flow = remember(tiles, editor.grid) { editor.grid.flow(tiles) }
        val editing = editor.editing
        val pull = editor.pull.takeIf { index == editor.page }
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            if (tiles.isEmpty() && !editing) empty?.invoke()
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(with(density) { (cell.rect(GridSpot(0, 0, 1, flow.rows.coerceAtLeast(editor.gapRows))).height).toDp() })
                    // The top edge follows the finger; the tile's bottom stays.
                    .graphicsLayer { if (pull?.edge == TileEdge.TOP) translationY = pull.by.y }
                    .onGloballyPositioned { view.coords = it },
            ) {
                for (t in tiles) key(t.id) {
                    val spot = cell.rect(flow.spots.getValue(t.id))
                    val inHand = editor.move?.id == t.id
                    val at by animateRectAsState(spot, if (editing && !inHand) spring(stiffness = Spring.StiffnessMediumLow) else snap())
                    Box(Modifier.at { at }) {
                        // Far from what is in view: only its place.
                        val near by remember(spot, view) {
                            derivedStateOf {
                                val port = scroll.viewportSize.coerceAtLeast(1)
                                spot.bottom > scroll.value - port && spot.top < scroll.value + 2 * port
                            }
                        }
                        if (inHand) Slot() else TileBox(editor, t, nameOf(t.id), editing) { g, m -> if (near) tile(g, m) }
                    }
                }
                if (editing && !editor.busy) {
                    val gaps = if (tiles.isEmpty()) listOf(GridSpot(0, 0, cols, editor.gapRows)) else flow.gaps(editor.grid.cols / 4).filter { it.h >= editor.gapRows }
                    for (g in gaps) key(g) { Gap(Modifier.at { cell.rect(g) }) { editor.openSheet(g) } }
                }
                val selected = editor.selected?.takeIf { editing && index == editor.page && editor.move == null }
                val spot = selected?.let { flow.spots[it] }?.let(cell::rect)
                if (selected != null && spot != null) key(selected) { Frame(editor, selected, spot, pull) }
            }
            if (bottomRoom > 0.dp) Box(Modifier.height(bottomRoom))
        }
    }
}

private fun Modifier.at(rect: () -> Rect): Modifier = this
    .offset { rect().topLeft.let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }
    .layout { m, _ ->
        val r = rect()
        val w = (r.right.roundToInt() - r.left.roundToInt()).coerceAtLeast(0)
        val h = (r.bottom.roundToInt() - r.top.roundToInt()).coerceAtLeast(0)
        val p = m.measure(Constraints.fixed(w, h))
        layout(w, h) { p.place(0, 0) }
    }

@Composable
private fun BoxScope.TileBox(editor: TileEditor, t: GridTile, name: String, editing: Boolean, tile: TileContent) {
    val shape = RoundedCornerShape(DaftThemeTokens.radii.card)
    Box(Modifier.fillMaxSize().then(if (editing) Modifier.clip(shape).clearAndSetSemantics {} else Modifier)) { tile(t, Modifier.fillMaxSize()) }
    if (!editing) return
    val colors = DaftThemeTokens.colors
    val limits = editor.limits(t.id)
    val earlier = daftString("kmp.layout.earlier")
    val later = daftString("kmp.layout.later")
    val wider = daftString("kmp.layout.wider")
    val narrower = daftString("kmp.layout.narrower")
    val taller = daftString("kmp.layout.taller")
    val shorter = daftString("kmp.layout.shorter")
    val remove = daftString("kmp.layout.removeShort")
    // Over the tile's own buttons and charts, which rest while it is edited.
    Box(
        Modifier
            .fillMaxSize()
            .border(1.5.dp, colors.line, shape)
            .semantics {
                contentDescription = name
                selected = editor.selected == t.id
                onClick { editor.tap(TileEditor.Hit.Tile(t.id)); true }
                customActions = listOfNotNull(
                    CustomAccessibilityAction(earlier) { editor.step(t.id, -1) },
                    CustomAccessibilityAction(later) { editor.step(t.id, 1) },
                    CustomAccessibilityAction(wider) { editor.size(t.id, 1, 0) },
                    CustomAccessibilityAction(narrower) { editor.size(t.id, -1, 0) },
                    CustomAccessibilityAction(taller) { editor.size(t.id, 0, 1) }.takeIf { limits.minH < limits.maxH },
                    CustomAccessibilityAction(shorter) { editor.size(t.id, 0, -1) }.takeIf { limits.minH < limits.maxH },
                    CustomAccessibilityAction(remove) { editor.remove(t.id); true },
                )
            }
            .onFocusChanged { if (it.isFocused) editor.selected = t.id }
            .focusable()
            .pointerInput(Unit) { detectTapGestures { } },
    )
}

/** Where the tile in the hand would land. */
@Composable
private fun Slot() {
    val colors = DaftThemeTokens.colors
    val radius = DaftThemeTokens.radii.card
    Canvas(Modifier.fillMaxSize()) {
        val line = 2.dp.toPx()
        drawRoundRect(colors.accent.copy(alpha = 0.12f), cornerRadius = CornerRadius(radius.toPx()))
        drawRoundRect(
            colors.accent,
            topLeft = Offset(line / 2, line / 2),
            size = Size(size.width - line, size.height - line),
            cornerRadius = CornerRadius(radius.toPx()),
            style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
        )
    }
}

@Composable
private fun Gap(modifier: Modifier, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.card)
    val label = daftString("kmp.layout.addHere")
    Box(modifier) {
        Box(Modifier.fillMaxSize().daftFocusRing(shape).clip(shape).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val line = 1.5.dp.toPx()
                drawRoundRect(
                    colors.line, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(16.dp.toPx()),
                    style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))),
                )
            }
            Icon(DaftIcons.Add, label, tint = colors.muted, modifier = Modifier.size(24.dp))
        }
    }
}

/** The picked tile's outline with a grip on every edge that can be pulled. While pulling it follows the finger. */
@Composable
private fun Frame(editor: TileEditor, id: String, spot: Rect, pull: TilePull?) {
    val colors = DaftThemeTokens.colors
    val radius = DaftThemeTokens.radii.card
    val edges = remember(id) { editor.edges(id) }
    val target = if (pull == null) spot else pull.rect.let { r ->
        val least = 48f
        when (pull.edge) {
            TileEdge.LEFT -> r.copy(left = minOf(r.left + pull.by.x, r.right - least))
            TileEdge.RIGHT -> r.copy(right = maxOf(r.right + pull.by.x, r.left + least))
            // The page itself moves with the finger here.
            TileEdge.TOP -> r.copy(bottom = maxOf(r.bottom - pull.by.y, r.top + least))
            TileEdge.BOTTOM -> r.copy(bottom = maxOf(r.bottom + pull.by.y, r.top + least))
        }
    }
    val rect by animateRectAsState(target, if (pull != null) snap() else spring(stiffness = Spring.StiffnessMediumLow))
    Box(Modifier.at { rect }) {
        // Not a Back swipe when it starts on a grip at the side of the phone.
        if (TileEdge.LEFT in edges) Box(Modifier.align(Alignment.CenterStart).width(32.dp).heightIn(max = 96.dp).fillMaxHeight().daftKeepsEdgeDrags())
        if (TileEdge.RIGHT in edges) Box(Modifier.align(Alignment.CenterEnd).width(32.dp).heightIn(max = 96.dp).fillMaxHeight().daftKeepsEdgeDrags())
        Canvas(Modifier.fillMaxSize()) {
            val line = 2.5.dp.toPx()
            drawRoundRect(colors.accent, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(radius.toPx()), Stroke(line))
            val long = 32.dp.toPx()
            val thick = 7.dp.toPx()
            val rim = 3.dp.toPx()
            for (e in edges) {
                val across = e == TileEdge.TOP || e == TileEdge.BOTTOM
                val s = if (across) Size(minOf(long, size.width / 2), thick) else Size(thick, minOf(long, size.height / 2))
                val o = when (e) {
                    TileEdge.LEFT -> Offset(0f, (size.height - s.height) / 2)
                    TileEdge.RIGHT -> Offset(size.width - thick, (size.height - s.height) / 2)
                    TileEdge.TOP -> Offset((size.width - s.width) / 2, 0f)
                    TileEdge.BOTTOM -> Offset((size.width - s.width) / 2, size.height - thick)
                }
                drawRoundRect(colors.bg, o - Offset(rim, rim), Size(s.width + 2 * rim, s.height + 2 * rim), CornerRadius(thick))
                drawRoundRect(colors.accent, o, s, CornerRadius(thick / 2))
            }
        }
    }
}

/**
 * The frame of a page with tiles: takes the touches, and draws the tile in the hand, the sheet with tiles
 * to add and (while editing) the bar under the page, which stands in for a phone's tab bar. [content] places a [DaftTileGrid] in [tileArea].
 */
@Composable
fun DaftTileEditorHost(
    editor: TileEditor,
    /** Every tile there is, with the groups of the add sheet; those on the page are ticked. */
    offers: List<TileOffer>,
    nameOf: @Composable (String) -> String,
    pageName: @Composable (Int) -> String,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    tile: TileContent,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    editor.buzz = { haptics.performHapticFeedback(it) }
    TileEditorMotion(editor, density)
    OnBack(editor.editing) { editor.back() }
    if (editor.editing) TileKeys(editor)
    Box(modifier.fillMaxSize().tileGestures(editor)) {
        Column(Modifier.fillMaxSize()) {
            // The bar deals with the bottom inset.
            val below = if (editor.editing) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) else Modifier
            Box(Modifier.weight(1f).fillMaxWidth().then(below)) { content() }
            if (editor.editing) EditBar(editor, nameOf, pageName)
        }
        PageSides(editor)
        InHand(editor, tile)
        AddSheet(editor, offers, nameOf, onReset, tile)
    }
}

/** Marks where the tiles are, between the header and the bar. */
fun Modifier.tileArea(editor: TileEditor): Modifier = onGloballyPositioned { editor.area = it }

@Composable
private fun TileKeys(editor: TileEditor) = OnShortcut { e ->
    val ctrl = e.isCtrlPressed || e.isMetaPressed
    val id = editor.selected
    when {
        e.key == Key.Escape -> { editor.back(); true }
        ctrl && e.key == Key.Z && !e.isShiftPressed -> { editor.undo(); true }
        ctrl || e.isAltPressed -> false
        // Not a ride started, or another screen, while the tiles are moved.
        e.key == Key.Spacebar -> true
        e.key != Key.DirectionLeft && e.key != Key.DirectionRight && e.key != Key.DirectionUp && e.key != Key.DirectionDown ->
            if (id != null && (e.key == Key.Delete || e.key == Key.Backspace)) { editor.remove(id); true } else false
        id == null || editor.adding -> true
        else -> {
            val by = if (e.key == Key.DirectionRight || e.key == Key.DirectionDown) 1 else -1
            val across = e.key == Key.DirectionLeft || e.key == Key.DirectionRight
            if (!e.isShiftPressed) editor.step(id, by) else editor.size(id, if (across) by else 0, if (across) 0 else by)
            true
        }
    }
}

/** The tile that is moved, above everything. */
@Composable
private fun InHand(editor: TileEditor, tile: TileContent) {
    val m = editor.move ?: return
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.card)
    val density = LocalDensity.current
    key(m) {
        var last by remember { mutableStateOf(editor.tileSize(m.id)) }
        val now = editor.tileSize(m.id)
        if (now != Size.Zero && now != last) last = now
        val size by animateSizeAsState(last)
        val grid = editor.tiles.firstOrNull { it.id == m.id }
        if (grid != null) Box(
            Modifier
                .offset { (m.at - m.grab).let { IntOffset(it.x.roundToInt(), it.y.roundToInt()) } }
                .size(with(density) { size.width.toDp() }, with(density) { size.height.toDp() })
                .scale(if (m.out) 0.7f else 1.04f)
                .alpha(if (m.out) 0.7f else 0.95f)
                .shadow(16.dp, shape)
                .background(colors.surface, shape)
                .clearAndSetSemantics {},
        ) {
            tile(grid, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().border(2.dp, colors.accent, shape))
        }
    }
}

/** Shows at which side a tile goes to another page. */
@Composable
private fun BoxScope.PageSides(editor: TileEditor) {
    val colors = DaftThemeTokens.colors
    val side = editor.move?.side ?: 0
    for (s in listOf(-1, 1)) AnimatedVisibility(side == s, Modifier.align(if (s < 0) Alignment.CenterStart else Alignment.CenterEnd), enter = fadeIn(), exit = fadeOut()) {
        val shape = if (s < 0) RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp) else RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)
        Box(Modifier.size(width = 28.dp, height = 160.dp).background(colors.accentFill, shape), contentAlignment = Alignment.Center) {
            Icon(if (s < 0) DaftIcons.ChevronLeft else DaftIcons.ChevronRight, null, tint = colors.onAccentFill)
        }
    }
}

/** Add, Undo and Done, in the places of the page's own buttons. */
@Composable
fun TileEditButtons(editor: TileEditor) {
    val colors = DaftThemeTokens.colors
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        RoundButton(DaftIcons.Add, daftString("kmp.layout.addTitle"), colors.accentFill, colors.onAccentFill) { editor.openSheet() }
        RoundButton(DaftIcons.Undo, daftString("training.undo"), colors.surface2, colors.ink, enabled = editor.canUndo) { editor.undo() }
        RoundButton(DaftIcons.Check, daftString("ride.done"), scheme.primaryContainer, scheme.onPrimaryContainer) { editor.done() }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, fill: Color, ink: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).daftFocusRing(CircleShape).clip(CircleShape).clickable(enabled = enabled, onClick = onClick).padding(3.dp)
            .alpha(if (enabled) 1f else 0.4f).background(fill, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = ink, modifier = Modifier.size(24.dp)) }
}

/** Under the page: a hint, the picked tile with Remove, or the place to drop a tile to remove it. */
@Composable
private fun EditBar(editor: TileEditor, nameOf: @Composable (String) -> String, pageName: @Composable (Int) -> String) {
    val colors = DaftThemeTokens.colors
    val move = editor.move
    val danger = colors.tone(colors.danger)
    val fill by animateColorAsState(if (move == null) colors.surface else if (move.out) colors.dangerFill else danger.container)
    Row(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { editor.bar = it }
            .background(fill)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .height(68.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (move != null) {
            val ink = if (move.out) colors.onDanger else danger.content
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                Icon(DaftIcons.Delete, null, tint = ink)
                Text(daftString("kmp.layout.drop"), style = MaterialTheme.typography.titleSmall, color = ink)
            }
            return@Row
        }
        val note = editor.note
        val tile = editor.tiles.firstOrNull { it.id == editor.selected }
        val limits = tile?.let { editor.limits(it.id) }
        val (title, text) = when {
            note is TileNote.Removed -> daftString("layout.removed", mapOf("name" to nameOf(note.id))) to null
            note is TileNote.AlreadyOn -> daftString("kmp.layout.alreadyOn", mapOf("screen" to pageName(note.page))) to null
            tile != null && limits != null -> nameOf(tile.id) to daftString(
                if (limits.minH < limits.maxH) "kmp.layout.widthHeight" else "kmp.layout.width",
                mapOf("w" to "${tile.w}", "max" to "${editor.grid.cols}", "h" to "${tile.h}"),
            )
            else -> daftString("kmp.layout.hold") to daftString("kmp.layout.tap")
        }
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            note is TileNote.Removed && editor.canUndo -> TextButton(onClick = { editor.undo() }) { Text(daftString("training.undo"), color = colors.accent) }
            note == null && tile != null -> FilledTonalButton(
                onClick = { editor.remove(tile.id) },
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = danger.container, contentColor = danger.content),
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(DaftIcons.Delete, null, Modifier.size(20.dp))
                Text(daftString("kmp.layout.removeShort"), Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** A tile that can be added. [wide] ones take the whole width of the sheet; [named] ones don't show their own name. */
data class TileOffer(val id: String, val group: String, val wide: Boolean = false, val height: Dp = 82.dp, val named: Boolean = false)

@Composable
private fun BoxScope.AddSheet(editor: TileEditor, offers: List<TileOffer>, nameOf: @Composable (String) -> String, onReset: () -> Unit, tile: TileContent) {
    val colors = DaftThemeTokens.colors
    AnimatedVisibility(editor.adding, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().background(colors.overlay).pointerInput(Unit) { detectTapGestures { editor.closeSheet() } })
    }
    AnimatedVisibility(editor.adding, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        val shape = RoundedCornerShape(topStart = DaftThemeTokens.radii.large, topEnd = DaftThemeTokens.radii.large)
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.68f)
                .clip(shape)
                .background(colors.bg)
                .border(1.dp, colors.line, shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(daftString("kmp.layout.addTitle"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = colors.ink)
                TextButton(onClick = { editor.closeSheet(); editor.selected = null; editor.change(onReset) }) { Text(daftString("kmp.ride.resetDefault"), color = colors.accent) }
            }
            Text(daftString("kmp.layout.addHint"), Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            val groups = remember(offers) { offers.map { it.group }.distinct() }
            var group by rememberSaveable { mutableStateOf<String?>(null) }
            if (groups.size > 1) TileChips(listOf<String?>(null) + groups, group, { group = it }, { if (it == null) daftString("training.topicAll") else daftString(it) })
            // Every group starts at its top.
            key(group) { LazyVerticalGrid(
                GridCells.Fixed(2),
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(offers.filter { group == null || it.group == group }, key = { it.id }, span = { GridItemSpan(if (it.wide) 2 else 1) }) {
                    if (it.named) Column {
                        Text(nameOf(it.id), Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = colors.muted)
                        Offer(editor, it, nameOf(it.id), tile)
                    } else Offer(editor, it, nameOf(it.id), tile)
                }
            } }
        }
    }
}

@Composable
private fun Offer(editor: TileEditor, offer: TileOffer, name: String, tile: TileContent) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.card)
    val here = editor.has(offer.id)
    val label = daftString("kmp.layout.addTile", mapOf("name" to name))
    DisposableEffect(offer.id) { onDispose { editor.offers.remove(offer.id) } }
    Box(
        Modifier
            .fillMaxWidth()
            .height(offer.height)
            .onGloballyPositioned { editor.offers[offer.id] = it }
            .daftFocusRing(shape)
            .clip(shape),
    ) {
        Box(Modifier.fillMaxSize().alpha(if (here) 0.45f else 1f).clearAndSetSemantics {}) { tile(GridTile(offer.id, if (offer.wide) editor.grid.cols else editor.grid.cols / 2, 1), Modifier.fillMaxSize()) }
        Box(Modifier.fillMaxSize().clickable(enabled = !here) { editor.add(offer.id) }.semantics { contentDescription = label; selected = here })
        Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).background(colors.surface2, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (here) DaftIcons.Check else DaftIcons.Add, null, tint = colors.accent, modifier = Modifier.size(18.dp))
        }
    }
}

/** A row of names to pick from that scrolls sideways; [end] comes after the last. */
@Composable
fun <T> TileChips(options: List<T>, selected: T, onSelect: (T) -> Unit, labelOf: @Composable (T) -> String, modifier: Modifier = Modifier, selectedIcon: ImageVector? = null, end: (@Composable RowScope.() -> Unit)? = null) {
    val colors = DaftThemeTokens.colors
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        for (o in options) {
            val on = o == selected
            Row(
                Modifier.height(48.dp).padding(vertical = 4.dp).daftFocusRing(CircleShape).clip(CircleShape)
                    .background(if (on) scheme.primaryContainer else colors.surface2)
                    .clickable { onSelect(o) }
                    .semantics { this.selected = on }
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(labelOf(o), style = MaterialTheme.typography.labelLarge, color = if (on) scheme.onPrimaryContainer else colors.ink, maxLines = 1)
                if (on && selectedIcon != null) Icon(selectedIcon, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(16.dp))
            }
        }
        end?.invoke(this)
    }
}

/** Shows the top of a page's tall card in a tile of one height. */
@Composable
fun TileCrop(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(DaftThemeTokens.radii.card)).clipToBounds().layout { m, c ->
            val p = m.measure(c.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            layout(c.maxWidth, c.maxHeight) { p.place(0, 0) }
        },
    ) { content() }
}
