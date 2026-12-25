package fit.daft.feature.ride

import kotlin.test.assertNotNull
import fit.daft.feature.ride.layout.RideLayoutStore
import fit.daft.feature.ride.layout.RideLayoutsDocument
import fit.daft.feature.ride.layout.RideScreenConfig
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.ui.designsystem.tiles.TileGrid
import kotlinx.serialization.json.Json
import fit.daft.training.history.KeyValueStore
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals

private class InMemoryKvStore : KeyValueStore {
    val map = LinkedHashMap<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
}

class LayoutStoreTest {

    private val phone = DaftWindowSizeClass.COMPACT

    @Test
    fun aChangeIsKeptForItsOwnKindOfScreen() {
        val kv = InMemoryKvStore()
        val store = RideLayoutStore(kv)
        val before = store.document.value
        val first = before.compact.first()
        val changed = listOf(first.copy(tiles = first.tiles.drop(1).map { it.copy(w = 99, h = 2) })) + before.compact.drop(1)
        store.save(phone, changed)

        val again = RideLayoutStore(kv)
        assertEquals(first.tiles.drop(1).map { it.id }, again.screensFor(phone).first().tiles.map { it.id })
        assertEquals(12, RideTileCatalog.effectiveCols(again.screensFor(phone).first().tiles.last(), phone))
        assertEquals(before.medium, again.screensFor(DaftWindowSizeClass.MEDIUM))
        assertEquals(before.expanded, again.screensFor(DaftWindowSizeClass.EXPANDED))
        again.reset(phone)
        assertEquals(before.compact, again.screensFor(phone))
    }

    /** Before version 3 a row was as high as its highest tile, and filled to the side. */
    @Test
    fun anOlderLayoutKeepsItsLookOnTheGrid() {
        val kv = InMemoryKvStore()
        val mine = RideScreenConfig(
            "mine", "Mine",
            listOf(
                RideTilePlacement("power", "wide", 6, 2), RideTilePlacement("target", "small", 4, 1),
                RideTilePlacement("speed", "small", 6, 1), RideTilePlacement("chart", "large"),
            ),
        )
        val builtIn = RideTileCatalog.defaultCompactScreens().first()
        kv.map[RideLayoutStore.STORAGE_KEY] = Json.encodeToString(
            RideLayoutsDocument.serializer(),
            RideTileCatalog.defaultDocument().copy(version = 2, compact = listOf(builtIn, mine)),
        )
        val store = RideLayoutStore(kv)
        val (ride, own) = store.screensFor(phone)
        assertEquals(builtIn, ride)
        assertEquals(listOf(7 to 2, 5 to 2, 12 to 1, 12 to 2), own.tiles.map { it.w to it.h })
        // Once is enough.
        store.renameScreen(phone, "mine", "Own")
        assertEquals(own.tiles, RideLayoutStore(kv).screensFor(phone)[1].tiles)
    }

    @Test
    fun builtInScreensHaveNoHoles() {
        for (sizeClass in DaftWindowSizeClass.entries) for (run in listOf(false, true)) {
            for (screen in RideLayoutStore(InMemoryKvStore()).screensFor(sizeClass, run)) {
                assertEquals(emptyList(), TileGrid(12).flow(screen.tiles.map { it.onGrid(sizeClass) }).gaps(1), "$sizeClass run=$run ${screen.id}")
            }
        }
    }

    @Test
    fun runScreensAreKeptApartAndScreensRenameAndMove() {
        val kv = InMemoryKvStore()
        val store = RideLayoutStore(kv)
        val rideBefore = store.screensFor(phone)
        val added = assertNotNull(store.addScreen(phone, "Track", run = true))
        store.renameScreen(phone, added.id, "Intervals", run = true)
        while (store.moveScreen(phone, added.id, -1, run = true)) Unit

        assertEquals("Intervals", RideLayoutStore(kv).screensFor(phone, run = true).first().name)
        assertEquals(rideBefore, store.screensFor(phone))
    }
}
