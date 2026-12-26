package fit.daft.ui.designsystem.tiles

import kotlin.test.Test
import kotlin.test.assertEquals

class TileGridTest {
    private val grid = TileGrid(12)
    private val limits: (String) -> TileLimits = { TileLimits(3, 12, 1, 4) }
    private val tiles = listOf(
        GridTile("power", 8, 2), GridTile("target", 4, 1), GridTile("interval", 4, 1),
        GridTile("hr", 4, 1), GridTile("cadence", 4, 1), GridTile("time", 4, 1),
    )

    private fun List<GridTile>.w(id: String) = first { it.id == id }.w

    @Test
    fun smallTilesStackNextToATallOne() {
        val f = grid.flow(tiles)
        assertEquals(GridSpot(8, 0, 4, 1), f.spots["target"])
        assertEquals(GridSpot(8, 1, 4, 1), f.spots["interval"])
        assertEquals(GridSpot(0, 2, 4, 1), f.spots["hr"])
        assertEquals(3, f.rows)
        assertEquals(emptyList(), f.gaps(1))
    }

    @Test
    fun aGapIsOnePlaceOverItsRowsAndDenseFillsIt() {
        val t = listOf(GridTile("a", 6, 2), GridTile("b", 12, 2), GridTile("c", 6, 2))
        assertEquals(listOf(GridSpot(6, 0, 6, 2), GridSpot(6, 4, 6, 2)), grid.flow(t).gaps(3))
        assertEquals(GridSpot(6, 0, 6, 2), TileGrid(12, dense = true).flow(t).spots["c"])
    }

    @Test
    fun stackedNeighboursGiveWayTogether() {
        val wider = grid.resizedWidth(tiles, "power", TileEdge.RIGHT, 1, limits)
        assertEquals(listOf(9, 3, 3, 4), listOf("power", "target", "interval", "hr").map { wider.w(it) })
        // The left edge of one of them moves the same line.
        val other = grid.resizedWidth(tiles, "target", TileEdge.LEFT, 2, limits)
        assertEquals(listOf(6, 6, 6), listOf("power", "target", "interval").map { other.w(it) })
        assertEquals(GridSpot(6, 1, 6, 1), grid.flow(other).spots["interval"])
    }

    @Test
    fun aNeighbourAtItsSmallestMovesDown() {
        val full = grid.resizedWidth(tiles, "power", TileEdge.RIGHT, 9, limits)
        assertEquals(listOf(12, 4), listOf(full.w("power"), full.w("target")))
        assertEquals(GridSpot(0, 2, 4, 1), grid.flow(full).spots["target"])
        assertEquals(3, grid.resizedWidth(tiles, "power", TileEdge.RIGHT, -9, limits).w("power"))
    }

    @Test
    fun widthsKeepTheirSteps() {
        val cards = listOf(GridTile("a", 12, 2), GridTile("b", 6, 2))
        val half: (String) -> TileLimits = { TileLimits(6, 12, 2, 2, stepW = 6) }
        assertEquals(12, grid.resizedWidth(cards, "a", TileEdge.RIGHT, -5, half).w("a"))
        assertEquals(6, grid.resizedWidth(cards, "a", TileEdge.RIGHT, -7, half).w("a"))
    }

    @Test
    fun aTileGoesToTheNearestPlace() {
        val centre: (GridSpot) -> Pair<Float, Float> = { it.x + it.w / 2f to it.y + it.h / 2f }
        val hr = tiles[3]
        assertEquals(
            listOf("power", "target", "interval", "cadence", "time", "hr"),
            grid.moved(tiles, hr, 10f, 2.5f, 0.1f, centre).map { it.id },
        )
        assertEquals(tiles, grid.moved(tiles, hr, 2.2f, 2.6f, 0.1f, centre))
    }
}
