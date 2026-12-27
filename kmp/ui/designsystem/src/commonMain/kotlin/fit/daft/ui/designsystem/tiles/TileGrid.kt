package fit.daft.ui.designsystem.tiles

import kotlin.math.hypot

/** A tile in the order of its page: how many columns and rows it takes. */
data class GridTile(val id: String, val w: Int, val h: Int)

/** Where a tile stands on the grid, in columns and rows. */
data class GridSpot(val x: Int, val y: Int, val w: Int, val h: Int)

/** How small and large a tile can be. Its width changes [stepW] columns at a time. */
data class TileLimits(val minW: Int, val maxW: Int, val minH: Int, val maxH: Int, val stepW: Int = 1)

enum class TileEdge { LEFT, TOP, RIGHT, BOTTOM }

class GridFlow internal constructor(val spots: Map<String, GridSpot>, val rows: Int, private val taken: List<BooleanArray>) {
    /** The free places at least [minW] columns wide; equal ones under each other are one place. */
    fun gaps(minW: Int): List<GridSpot> {
        val out = ArrayList<GridSpot>()
        for ((y, row) in taken.withIndex()) {
            var x = 0
            while (x < row.size) {
                if (row[x]) { x++; continue }
                var end = x
                while (end < row.size && !row[end]) end++
                val above = out.indexOfFirst { it.x == x && it.w == end - x && it.y + it.h == y }
                if (above >= 0) out[above] = out[above].copy(h = out[above].h + 1)
                else if (end - x >= minW) out += GridSpot(x, y, end - x, 1)
                x = end
            }
        }
        return out
    }
}

/**
 * The tile grid: tiles keep an order, and each takes the next free place after the one before it.
 * With `dense`, a later tile also fills an earlier gap.
 */
class TileGrid(val cols: Int, private val dense: Boolean = false) {

    fun flow(tiles: List<GridTile>): GridFlow {
        val taken = ArrayList<BooleanArray>()
        fun row(y: Int): BooleanArray {
            while (taken.size <= y) taken += BooleanArray(cols)
            return taken[y]
        }
        fun free(x: Int, y: Int, w: Int, h: Int) =
            (y until y + h).all { r -> r >= taken.size || (x until x + w).none { taken[r][it] } }

        val spots = LinkedHashMap<String, GridSpot>()
        var x = 0
        var y = 0
        // The rows above this one are full.
        var open = 0
        for (t in tiles) {
            val w = t.w.coerceIn(1, cols)
            val h = t.h.coerceAtLeast(1)
            if (dense) { x = 0; y = open }
            while (x + w > cols || !free(x, y, w, h)) {
                x++
                if (x + w > cols) { x = 0; y++ }
            }
            for (r in y until y + h) row(r).fill(true, x, x + w)
            while (open < taken.size && taken[open].all { it }) open++
            spots[t.id] = GridSpot(x, y, w, h)
        }
        return GridFlow(spots, taken.size, taken)
    }

    /**
     * [tiles] with [tile] at the place in the order whose spot lies nearest to a point ([cx], [cy]: its
     * middle, in the units of [centre]). It stays at the place it has unless another is nearer by [margin].
     */
    fun moved(tiles: List<GridTile>, tile: GridTile, cx: Float, cy: Float, margin: Float, centre: (GridSpot) -> Pair<Float, Float>): List<GridTile> {
        val now = tiles.indexOfFirst { it.id == tile.id }
        val rest = tiles.filterNot { it.id == tile.id }
        fun at(i: Int) = rest.toMutableList().apply { add(i, tile) }
        fun far(i: Int): Float {
            val (x, y) = centre(flow(at(i)).spots.getValue(tile.id))
            return hypot(x - cx, y - cy)
        }
        val far = (0..rest.size).map(::far)
        val best = far.indices.minBy { far[it] }
        return at(if (now >= 0 && far[now] <= far[best] + margin) now else best)
    }

    /**
     * Pulls the left or right [edge] of [id] by [by] columns (more: wider). The tiles on the other side of
     * that line give or take the space. When they can't, only this tile changes and the rest moves along.
     */
    fun resizedWidth(tiles: List<GridTile>, id: String, edge: TileEdge, by: Int, limits: (String) -> TileLimits): List<GridTile> {
        val spots = flow(tiles).spots
        val spot = spots[id] ?: return tiles
        val lim = limits(id)
        val right = edge == TileEdge.RIGHT
        val room = if (right) cols - spot.x else spot.x + spot.w
        val step = by / lim.stepW * lim.stepW
        val min = lim.minW.coerceAtMost(cols)
        val w = (spot.w + step).coerceIn(min, minOf(lim.maxW, room).coerceAtLeast(min))
        val grow = w - spot.w
        if (grow == 0) return tiles
        val (same, other) = seam(spots, id, right)
        val traded = tiles.map {
            when (it.id) {
                in same -> it.copy(w = it.w + grow)
                in other -> it.copy(w = it.w - grow)
                else -> it
            }
        }
        val fits = traded.all { t -> (t.id !in same && t.id !in other) || t.w in limits(t.id).let { it.minW..it.maxW } }
        return if (other.isNotEmpty() && fits) traded else tiles.map { if (it.id == id) it.copy(w = w) else it }
    }

    /** Makes [id] [by] rows higher. */
    fun resizedHeight(tiles: List<GridTile>, id: String, by: Int, limits: (String) -> TileLimits): List<GridTile> =
        tiles.map { if (it.id == id) it.copy(h = (it.h + by).coerceIn(limits(id).minH, limits(id).maxH)) else it }

    /** The tiles along both sides of the line at the edge of [id], so that stacked neighbours move together. */
    private fun seam(spots: Map<String, GridSpot>, id: String, right: Boolean): Pair<Set<String>, Set<String>> {
        val start = spots.getValue(id)
        val line = if (right) start.x + start.w else start.x
        val same = linkedSetOf(id)
        val other = linkedSetOf<String>()
        fun GridSpot.meets(o: GridSpot) = y < o.y + o.h && o.y < y + h
        do {
            var more = false
            for ((k, s) in spots) {
                val before = s.x + s.w == line
                val after = s.x == line
                if ((if (right) after else before) && k !in other && same.any { spots.getValue(it).meets(s) }) more = other.add(k)
                if ((if (right) before else after) && k !in same && other.any { spots.getValue(it).meets(s) }) more = same.add(k)
            }
        } while (more)
        return same to other
    }
}
