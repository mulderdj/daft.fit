package fit.daft.feature.ride

import kotlin.test.assertNotNull
import fit.daft.feature.ride.layout.RideLayoutStore
import fit.daft.feature.ride.layout.RideTileSize
import fit.daft.training.history.KeyValueStore
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class InMemoryKvStore : KeyValueStore {
    val map = LinkedHashMap<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
}

class LayoutStoreTest {

    @Test
    fun separatePersistencePerWindowSizeClass() {
        val kv = InMemoryKvStore()
        val store = RideLayoutStore(kv)

        val compactDefault = store.screensFor(DaftWindowSizeClass.COMPACT).first()
        val mediumDefault = store.screensFor(DaftWindowSizeClass.MEDIUM).first()
        val expandedDefault = store.screensFor(DaftWindowSizeClass.EXPANDED).first()

        // Mutate COMPACT only
        assertTrue(store.addTile(DaftWindowSizeClass.COMPACT, compactDefault.id, "smo2"))
        // Duplicate add rejected
        assertFalse(store.addTile(DaftWindowSizeClass.COMPACT, compactDefault.id, "smo2"))

        // Reload fresh instance from same KeyValueStore
        val reloaded = RideLayoutStore(kv)
        val compactAfter = reloaded.screensFor(DaftWindowSizeClass.COMPACT).first()
        val mediumAfter = reloaded.screensFor(DaftWindowSizeClass.MEDIUM).first()
        val expandedAfter = reloaded.screensFor(DaftWindowSizeClass.EXPANDED).first()

        assertTrue(compactAfter.tiles.any { it.id == "smo2" })
        assertFalse(mediumAfter.tiles.any { it.id == "smo2" })
        assertFalse(expandedAfter.tiles.any { it.id == "smo2" })
        assertEquals(mediumDefault.tiles, mediumAfter.tiles)
        assertEquals(expandedDefault.tiles, expandedAfter.tiles)
    }

    @Test
    fun reorderResizeRemoveAndResetRoundTrip() {
        val kv = InMemoryKvStore()
        val store = RideLayoutStore(kv)
        val sizeClass = DaftWindowSizeClass.EXPANDED
        val screenId = store.screensFor(sizeClass).first().id
        val originalOrder = store.screensFor(sizeClass).first().tiles.map { it.id }
        assertTrue(originalOrder.size >= 3)

        // Move tile 0 to index 2
        assertTrue(store.moveTile(sizeClass, screenId, 0, 2))
        assertEquals(originalOrder[0], store.screensFor(sizeClass).first().tiles[2].id)

        // Resize with out-of-bounds span clamps safely
        assertTrue(store.resizeTile(sizeClass, screenId, originalOrder[0], RideTileSize.LARGE, w = 99, h = 99))
        val resized = store.screensFor(sizeClass).first().tiles.first { it.id == originalOrder[0] }
        assertEquals("large", resized.size)
        assertEquals(12, resized.w)
        assertTrue((resized.h ?: 0) <= 6)

        // Remove tile
        assertTrue(store.removeTile(sizeClass, screenId, originalOrder[0]))
        assertFalse(store.screensFor(sizeClass).first().tiles.any { it.id == originalOrder[0] })

        // Reset restores EXPANDED default cleanly
        store.reset(sizeClass)
        assertEquals(originalOrder, store.screensFor(sizeClass).first().tiles.map { it.id })
    }

    @Test
    fun runScreensAreKeptApartAndScreensRenameMoveAndTradeTiles() {
        val kv = InMemoryKvStore()
        val store = RideLayoutStore(kv)
        val sc = DaftWindowSizeClass.COMPACT
        val rideBefore = store.screensFor(sc)
        val first = store.screensFor(sc, run = true).first()
        val added = assertNotNull(store.addScreen(sc, "Track", run = true))
        store.renameScreen(sc, added.id, "Intervals", run = true)
        val tile = first.tiles.first().id
        assertTrue(store.moveTileToScreen(sc, first.id, tile, added.id, run = true))
        while (store.moveScreen(sc, added.id, -1, run = true)) Unit

        val run = RideLayoutStore(kv).screensFor(sc, run = true)
        assertEquals("Intervals", run.first().name)
        assertTrue(run.first().tiles.any { it.id == tile })
        assertFalse(run.first { it.id == first.id }.tiles.any { it.id == tile })
        assertEquals(rideBefore, store.screensFor(sc))
    }
}
