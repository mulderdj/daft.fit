package fit.daft.ui.designsystem.tiles

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the bar under the page says after something changed. */
sealed interface TileNote {
    data class Removed(val id: String) : TileNote
    data class AlreadyOn(val page: Int) : TileNote
}

/** The size of a grid cell in px, and the space between tiles. */
internal data class CellSize(val w: Float, val h: Float, val gap: Float) {
    fun rect(s: GridSpot) = Rect(Offset(s.x * (w + gap), s.y * (h + gap)), Size(s.w * (w + gap) - gap, s.h * (h + gap) - gap))
}

/** One page of tiles on the screen. */
internal class TilePage(val scroll: ScrollState) {
    var cell by mutableStateOf<CellSize?>(null)
    var coords: LayoutCoordinates? = null
}

/** A tile in the hand. */
internal class TileMove(val id: String, val grab: Offset, val start: Offset, val isNew: Boolean) {
    var at by mutableStateOf(start)

    /** Over the bar: letting go removes the tile. */
    var out by mutableStateOf(false)

    /** At the side of the page: -1 left, 1 right. */
    var side by mutableStateOf(0)

    /** Its place on the page was found; before that the page may still move under the finger. */
    var settled = isNew

    /** From where the tile is drawn to its place when it was picked up; fades while it moves. */
    var shift = Offset.Zero
}

/** An edge in the hand. */
internal class TilePull(val id: String, val edge: TileEdge, val base: List<GridTile>, val rect: Rect, val start: Offset) {
    var by by mutableStateOf(Offset.Zero)
}

/**
 * Editing a page of tiles with the finger. Hold a tile and drag it; tap one and pull its edges. The
 * page passes in what it shows ([update]) and gets every finished change back.
 */
@Stable
class TileEditor(
    val grid: TileGrid,
    val limits: (String) -> TileLimits,
    /** Free places lower than this many rows aren't offered for a new tile. */
    internal val gapRows: Int = 1,
    private val newTile: (String) -> GridTile,
) {
    private var shown by mutableStateOf<List<List<GridTile>>>(emptyList())
    private var draft by mutableStateOf<List<List<GridTile>>?>(null)

    /** What is on every page now, with a change that is still going on. */
    val pages: List<List<GridTile>> get() = draft ?: shown
    var page by mutableStateOf(0)
        private set
    private var askedPage = 0
    val tiles: List<GridTile> get() = pages.getOrElse(page) { emptyList() }

    /** Off while the page can't be edited: holding a tile does nothing. */
    var enabled by mutableStateOf(false)
        private set
    var editing by mutableStateOf(false)
        private set
    var selected by mutableStateOf<String?>(null)
    var note by mutableStateOf<TileNote?>(null)
        internal set
    var adding by mutableStateOf(false)
        internal set

    /** The gap that was tapped: the next tile goes there. */
    internal var gap: GridSpot? = null

    internal var move by mutableStateOf<TileMove?>(null)
    internal var pull by mutableStateOf<TilePull?>(null)
    val busy: Boolean get() = move != null || pull != null

    private var onStart: () -> Unit = {}
    private var onStop: () -> Unit = {}
    private var onSave: (List<List<GridTile>>) -> Unit = {}
    private var onPage: (Int) -> Unit = {}
    private var takeCopy: () -> Any = {}
    private var putBack: (Any) -> Unit = {}
    internal var buzz: (HapticFeedbackType) -> Unit = {}

    private val past = mutableStateListOf<Any>()
    val canUndo: Boolean get() = past.isNotEmpty()

    // Where things are on the screen, all measured against the page's root.
    internal var root: LayoutCoordinates? = null
    internal var area: LayoutCoordinates? = null
    internal var bar: LayoutCoordinates? = null
    internal val views = mutableStateMapOf<Int, TilePage>()
    internal val offers = HashMap<String, LayoutCoordinates>()

    /** Pages that aren't a grid until they are edited say here which part of which tile can be held. */
    val holds = HashMap<String, LayoutCoordinates>()

    fun update(
        pages: List<List<GridTile>>,
        page: Int,
        enabled: Boolean,
        editing: Boolean,
        onStart: () -> Unit,
        onStop: () -> Unit,
        onSave: (List<List<GridTile>>) -> Unit,
        onPage: (Int) -> Unit = {},
        /** The whole layout as it is now, for Undo, and the way to put it back. */
        copy: () -> Any,
        restore: (Any) -> Unit,
    ) {
        if (pages != shown) {
            shown = pages
            if (!busy) draft = null
        }
        // Only when it changed: a page turned here comes back a little later.
        if (page != askedPage) {
            askedPage = page
            if (page != this.page) {
                this.page = page
                if (move == null) selected = null
            }
        }
        this.enabled = enabled
        if (editing != this.editing) {
            this.editing = editing
            past.clear()
            adding = false
            note = null
            if (!editing) {
                selected = null
                cancel()
            }
        }
        this.onStart = onStart
        this.onStop = onStop
        this.onSave = onSave
        this.onPage = onPage
        this.takeCopy = copy
        this.putBack = restore
    }

    fun start() = onStart()

    fun done() {
        cancel()
        onStop()
    }

    /** Back: the open sheet, then the edit. */
    fun back() {
        if (adding) closeSheet() else done()
    }

    fun undo() {
        val last = past.removeLastOrNull() ?: return
        cancel()
        note = null
        putBack(last)
    }

    /** Runs a change of the page's own (a screen added, a reset) so that Undo takes it back. */
    fun change(block: () -> Unit) {
        remember()
        note = null
        block()
    }

    private fun remember() {
        past += takeCopy()
        if (past.size > MAX_UNDO) past.removeAt(0)
    }

    private fun save(next: List<List<GridTile>>, before: List<List<GridTile>> = shown) {
        if (next == before) {
            draft = null
            return
        }
        remember()
        draft = next
        onSave(next)
    }

    private fun withTiles(next: List<GridTile>) = pages.mapIndexed { i, p -> if (i == page) next else p }

    fun remove(id: String) {
        note = TileNote.Removed(id)
        if (selected == id) selected = null
        save(withTiles(tiles.filterNot { it.id == id }))
    }

    fun openSheet(at: GridSpot? = null) {
        gap = at
        adding = true
    }

    fun closeSheet() {
        adding = false
        gap = null
        offers.clear()
    }

    fun has(id: String) = tiles.any { it.id == id }

    /** Adds [id] in the gap that was tapped, else at the end. */
    fun add(id: String) {
        if (has(id)) return
        val lim = limits(id)
        val at = gap
        note = null
        selected = id
        if (at == null) {
            save(withTiles(tiles + newTile(id)))
            return
        }
        val w = (at.w / lim.stepW * lim.stepW).coerceIn(lim.minW, lim.maxW)
        val tile = GridTile(id, w, at.h.coerceIn(lim.minH, lim.maxH))
        closeSheet()
        save(withTiles(grid.moved(tiles, tile, at.x + w / 2f, at.y + tile.h / 2f, 0f) { it.x + it.w / 2f to it.y + it.h / 2f }))
    }

    /** [by] places on in the order. */
    fun step(id: String, by: Int): Boolean {
        val from = tiles.indexOfFirst { it.id == id }
        val to = from + by
        if (from < 0 || to !in tiles.indices) return false
        note = null
        save(withTiles(tiles.toMutableList().apply { add(to, removeAt(from)) }))
        return true
    }

    /** One step wider or narrower ([dw]), higher or lower ([dh]). */
    fun size(id: String, dw: Int, dh: Int): Boolean {
        val now = tiles
        val next = now.map { t ->
            if (t.id != id) return@map t
            val l = limits(id)
            t.copy(w = (t.w + dw * l.stepW).coerceIn(l.minW, l.maxW), h = (t.h + dh).coerceIn(l.minH, l.maxH))
        }
        if (next == now) return false
        note = null
        save(withTiles(next))
        return true
    }

    // ---- with the finger

    private val view: TilePage? get() = views[page]

    private fun LayoutCoordinates.inRoot(): Rect? =
        root?.takeIf { it.isAttached && isAttached }?.localBoundingBoxOf(this, clipBounds = false)

    /** Where a spot of the open page is on the screen. */
    private fun rectOf(spot: GridSpot): Rect? {
        val v = view ?: return null
        val origin = v.coords?.inRoot() ?: return null
        return v.cell?.rect(spot)?.translate(origin.topLeft)
    }

    internal sealed interface Hit {
        data class Tile(val id: String) : Hit
        data class Edge(val edge: TileEdge) : Hit
        data class Offer(val id: String) : Hit
        data object Page : Hit
    }

    internal fun hit(at: Offset, density: Density): Hit? {
        if (adding) return offers.entries.firstOrNull { !has(it.key) && it.value.inRoot()?.contains(at) == true }?.let { Hit.Offer(it.key) }
        if (area?.inRoot()?.contains(at) != true) return null
        if (!editing && holds.isNotEmpty()) return holds.entries.firstOrNull { it.value.inRoot()?.contains(at) == true }?.let { Hit.Tile(it.key) }
        val flow = grid.flow(tiles)
        if (editing) {
            selected?.let { id -> flow.spots[id]?.let(::rectOf)?.let { r -> edgeAt(id, r, at, density)?.let { return Hit.Edge(it) } } }
            // A gap is a button of its own.
            if (flow.gaps(1).any { rectOf(it)?.contains(at) == true }) return null
        }
        return flow.spots.entries.firstOrNull { rectOf(it.value)?.contains(at) == true }?.let { Hit.Tile(it.key) } ?: Hit.Page.takeIf { editing }
    }

    internal fun edges(id: String): List<TileEdge> {
        val l = limits(id)
        return TileEdge.entries.filter { if (it == TileEdge.LEFT || it == TileEdge.RIGHT) l.minW < l.maxW else l.minH < l.maxH }
    }

    private fun edgeAt(id: String, r: Rect, at: Offset, density: Density): TileEdge? {
        val out = with(density) { 14.dp.toPx() }
        val inX = minOf(with(density) { 20.dp.toPx() }, r.width / 4)
        val inY = minOf(with(density) { 20.dp.toPx() }, r.height / 4)
        if (!Rect(r.left - out, r.top - out, r.right + out, r.bottom + out).contains(at)) return null
        return edges(id).map { e ->
            // Below zero: inside the tile.
            e to when (e) {
                TileEdge.LEFT -> (r.left - at.x) to inX
                TileEdge.RIGHT -> (at.x - r.right) to inX
                TileEdge.TOP -> (r.top - at.y) to inY
                TileEdge.BOTTOM -> (at.y - r.bottom) to inY
            }
        }.filter { (_, d) -> d.first >= -d.second }.minByOrNull { (_, d) -> abs(d.first) }?.first
    }

    internal fun tap(hit: Hit) {
        note = null
        selected = (hit as? Hit.Tile)?.id?.takeIf { it != selected }
    }

    internal fun lift(id: String, at: Offset, isNew: Boolean) {
        val from = if (isNew) null else grid.flow(tiles).spots[id]?.let(::rectOf)
        val held = if (editing || isNew) null else holds[id]?.inRoot()
        if (!editing) onStart()
        note = null
        closeSheet()
        if (isNew) draft = withTiles(tiles + newTile(id)) else draft = pages
        val size = tileSize(id)
        val grab = when {
            held != null -> at - held.topLeft
            from != null -> at - from.topLeft
            else -> Offset(size.width / 2, size.height / 2)
        }
        selected = id
        move = TileMove(id, grab, at, isNew)
        buzz(HapticFeedbackType.LongPress)
    }

    internal fun tileSize(id: String): Size {
        val spot = grid.flow(tiles).spots[id] ?: return Size.Zero
        return view?.cell?.rect(spot)?.size ?: Size.Zero
    }

    internal fun moveTo(at: Offset) {
        val m = move ?: return
        m.at = at
        val out = bar?.inRoot()?.let { at.y > it.top } == true
        if (out != m.out) {
            m.out = out
            buzz(HapticFeedbackType.SegmentTick)
        }
        val a = area?.inRoot()
        m.side = if (a == null || out) 0 else when {
            at.x < a.left + a.width * SIDE && page > 0 -> -1
            at.x > a.right - a.width * SIDE && page < pages.lastIndex -> 1
            else -> 0
        }
        place()
    }

    internal fun place() {
        val m = move ?: return
        val cell = view?.cell ?: return
        val origin = view?.coords?.inRoot()?.topLeft ?: return
        if (!m.settled || m.out) return
        val tile = tiles.firstOrNull { it.id == m.id } ?: return
        val size = tileSize(m.id)
        // The page can have moved when the edit began: at first the tile stays where it was in the order.
        val row = maxOf(cell.h, cell.gap * 8)
        val left = (1f - (m.at - m.start).getDistance() / (row * 1.5f)).coerceIn(0f, 1f)
        val middle = m.at - m.grab + Offset(size.width / 2, size.height / 2) + m.shift * left - origin
        val next = grid.moved(tiles, tile, middle.x, middle.y, row * 0.15f) { cell.rect(it).center.let { c -> c.x to c.y } }
        if (next != tiles) {
            draft = withTiles(next)
            buzz(HapticFeedbackType.SegmentFrequentTick)
        }
    }

    /** The tile in the hand goes to the page beside this one. */
    internal fun turnPage(by: Int) {
        val m = move ?: return
        val to = page + by
        val tile = tiles.firstOrNull { it.id == m.id } ?: return
        val target = pages.getOrNull(to) ?: return
        if (target.any { it.id == m.id }) {
            note = TileNote.AlreadyOn(to)
            return
        }
        draft = pages.mapIndexed { i, p -> if (i == page) p - tile else if (i == to) p + tile else p }
        m.shift = Offset.Zero
        page = to
        onPage(to)
        buzz(HapticFeedbackType.LongPress)
    }

    internal fun swipe(by: Int) {
        if (page + by in pages.indices) onPage(page + by)
    }

    internal fun drop() {
        val m = move ?: return
        move = null
        if (m.out) {
            selected = null
            // A tile that was never on the page leaves without a word.
            if (!m.isNew) note = TileNote.Removed(m.id)
            save(withTiles(tiles.filterNot { it.id == m.id }))
        } else {
            save(pages)
        }
    }

    internal fun startPull(edge: TileEdge, at: Offset) {
        val id = selected ?: return
        val cell = view?.cell ?: return
        val spot = grid.flow(tiles).spots[id] ?: return
        note = null
        draft = pages
        pull = TilePull(id, edge, tiles, cell.rect(spot), at)
        buzz(HapticFeedbackType.SegmentTick)
    }

    internal fun pullTo(at: Offset) {
        val p = pull ?: return
        val cell = view?.cell ?: return
        p.by = at - p.start
        val next = when (p.edge) {
            TileEdge.LEFT, TileEdge.RIGHT -> {
                val dx = if (p.edge == TileEdge.RIGHT) p.by.x else -p.by.x
                val step = limits(p.id).stepW
                grid.resizedWidth(p.base, p.id, p.edge, (dx / (cell.w + cell.gap) / step).roundToInt() * step, limits)
            }
            else -> grid.resizedHeight(p.base, p.id, ((if (p.edge == TileEdge.BOTTOM) p.by.y else -p.by.y) / (cell.h + cell.gap)).roundToInt(), limits)
        }
        if (next != tiles) {
            draft = withTiles(next)
            buzz(HapticFeedbackType.SegmentFrequentTick)
        }
    }

    internal fun endPull() {
        if (pull == null) return
        pull = null
        save(pages)
    }

    /** The gesture was taken away: everything as it was. */
    internal fun cancel() {
        if (!busy) return
        move = null
        pull = null
        draft = null
    }

    private companion object {
        const val MAX_UNDO = 40

        /** The part of the page's width at each side that turns the page. */
        const val SIDE = 0.06f
    }
}

/** Keeps the page still under a tile that is picked up, scrolls near the edges, and turns the page at the sides. */
@Composable
internal fun TileEditorMotion(editor: TileEditor, density: Density) {
    val m = editor.move
    LaunchedEffect(m) {
        if (m == null) return@LaunchedEffect
        if (!m.settled) {
            // The edit's own page has to be there first.
            var tries = 0
            do withFrameNanos {} while (++tries < 30 && (tries < 3 || !editor.settle(m, null)))
            editor.settle(m, density)
            m.settled = true
        }
        // Again when the page got longer: it may have stood still at its end.
        snapshotFlow { editor.scrollSpeed(m, density) to editor.views[editor.page]?.scroll?.maxValue }.collectLatest { (by, _) ->
            while (by != 0f) {
                withFrameNanos {}
                if (editor.views[editor.page]?.scroll?.scrollBy(by) != by) break
                editor.place()
            }
            if (by != 0f) editor.place()
        }
    }
    val side = m?.side ?: 0
    LaunchedEffect(m, side) {
        var wait = TURN_MS
        while (side != 0) {
            delay(wait)
            editor.turnPage(side)
            // Time to see the new page and move away.
            wait = 2 * TURN_MS
        }
    }
}

/** Scrolls so that the place of [m] is under the finger, and keeps the rest as its shift. False: not on the screen yet. */
private suspend fun TileEditor.settle(m: TileMove, density: Density?): Boolean {
    val v = views[page] ?: return false
    if (v.cell == null || v.coords?.isAttached != true) return false
    if (density == null) return true
    val before = placeInRoot(m.id) ?: return false
    v.scroll.scrollBy(before.top - (m.at - m.grab).y)
    withFrameNanos {}
    placeInRoot(m.id)?.let { m.shift = it.topLeft - (m.at - m.grab) }
    return true
}

private fun TileEditor.placeInRoot(id: String): Rect? {
    val v = views[page] ?: return null
    val spot = grid.flow(tiles).spots[id] ?: return null
    val r = root?.takeIf { it.isAttached } ?: return null
    val c = v.coords?.takeIf { it.isAttached } ?: return null
    return v.cell?.rect(spot)?.translate(r.localPositionOf(c, Offset.Zero))
}

/** How far the page scrolls each frame with the finger near its top or bottom. */
private fun TileEditor.scrollSpeed(m: TileMove, density: Density): Float {
    val at = m.at
    val r = root?.takeIf { it.isAttached } ?: return 0f
    val a = area?.takeIf { it.isAttached }?.let { r.localBoundingBoxOf(it, false) } ?: return 0f
    val near = with(density) { 48.dp.toPx() }
    val speed = with(density) { 7.dp.toPx() }
    // Only when the finger went there, not when the tile was picked up there.
    if (m.out || (at - m.start).getDistance() < near / 3) return 0f
    return if (at.y < a.top + near) -speed else if (at.y > a.bottom - near) speed else 0f
}

private const val TURN_MS = 600L
private const val HOLD_MS = 400L
private const val HOLD_EDITING_MS = 250L

/** Follows a finger until it goes up; true when it did. */
private suspend fun AwaitPointerEventScope.follow(finger: PointerId, consume: Boolean, on: (Offset) -> Unit): Boolean {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val c = event.changes.firstOrNull { it.id == finger } ?: return false
        if (consume) event.changes.forEach { it.consume() }
        if (c.changedToUpIgnoreConsumed()) return true
        on(c.position)
    }
}

/** The finger on the page: holds, taps, drags and pulls. Goes on the root of the page, which stays while the edit starts. */
fun Modifier.tileGestures(editor: TileEditor): Modifier = this
    .onGloballyPositioned { editor.root = it }
    .pointerInput(editor) {
        awaitEachGesture {
            // Before the children: a hold takes the touch away from the button under it.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!editor.enabled || editor.busy) return@awaitEachGesture
            val hit = editor.hit(down.position, this) ?: return@awaitEachGesture
            val mouse = down.type == PointerType.Mouse
            try {
                if (hit is TileEditor.Hit.Edge) {
                    down.consume()
                    editor.startPull(hit.edge, down.position)
                    if (follow(down.id, true, editor::pullTo)) editor.endPull()
                    return@awaitEachGesture
                }
                var at = down.position
                var up = false
                var others = false
                val waited = withTimeoutOrNull(if (editor.editing) HOLD_EDITING_MS else HOLD_MS) {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val c = event.changes.firstOrNull { it.id == down.id }
                        if (c == null || event.changes.size > 1) { others = true; break }
                        at = c.position
                        if (c.changedToUpIgnoreConsumed()) { up = true; break }
                        if ((at - down.position).getDistance() > viewConfiguration.touchSlop) break
                    }
                    true
                }
                val held = waited == null || (mouse && editor.editing && !up && !others)
                when {
                    held && hit is TileEditor.Hit.Tile || held && hit is TileEditor.Hit.Offer -> {
                        val id = if (hit is TileEditor.Hit.Tile) hit.id else (hit as TileEditor.Hit.Offer).id
                        editor.lift(id, down.position, isNew = hit is TileEditor.Hit.Offer)
                        editor.moveTo(at)
                        if (follow(down.id, true, editor::moveTo)) editor.drop()
                    }
                    others || hit is TileEditor.Hit.Offer || !editor.editing -> Unit
                    up -> editor.tap(hit)
                    else -> {
                        // A swipe to the page beside this one; up and down stays a scroll.
                        if (!follow(down.id, false) { at = it }) return@awaitEachGesture
                        val d = at - down.position
                        if (abs(d.x) > 56.dp.toPx() && abs(d.x) > 2 * abs(d.y)) editor.swipe(if (d.x < 0) 1 else -1)
                    }
                }
            } finally {
                editor.cancel()
            }
        }
    }
