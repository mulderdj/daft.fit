package fit.daft.feature.training.progress

import fit.daft.training.history.KeyValueStore
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.tiles.GridTile
import kotlin.test.Test
import kotlin.test.assertEquals

class ProgressLayoutTest {
    private class Kv : KeyValueStore {
        val map = HashMap<String, String>()
        override fun getString(key: String) = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    @Test
    fun anEditIsKeptPerKindOfScreenAndLeavesTheOtherCardsInPlace() {
        val kv = Kv()
        val store = ProgressLayoutStore(kv)
        val large = DaftWindowSizeClass.EXPANDED
        val before = store.layouts.value.getValue(large)
        // Health removed, Form behind Weekly volume and as wide as the page; the running cards weren't in the edit.
        fun offered(c: CardPlacement) = ProgressCardDef.of(c.id)!!.sport != "running"
        val tiles = before.filter { offered(it) && it.id != "health" }.map { GridTile(it.id, ProgressLayoutStore.columns(it.size, large), 2) }
        val edited = listOf(tiles[1].copy(h = 5), tiles[0].copy(w = 12)) + tiles.drop(2)
        val next = ProgressLayoutStore.arranged(before, edited, large, 12, { 2 }, ::offered)
        store.save(large, next)

        val again = ProgressLayoutStore(kv).layouts.value
        assertEquals(next, again.getValue(large))
        assertEquals(listOf("health"), next.filter { it.hidden }.map { it.id })
        assertEquals(listOf("volume", "form"), next.filter { !it.hidden }.take(2).map { it.id })
        assertEquals("full", next.first { it.id == "form" }.size)
        // Only the card whose height was changed keeps one of its own.
        assertEquals(mapOf("volume" to 5), next.filter { it.h != null }.associate { it.id to it.h })
        assertEquals(before.indexOfFirst { it.id == "run-form" }, next.indexOfFirst { it.id == "run-form" })
        assertEquals(ProgressLayoutStore.defaults(DaftWindowSizeClass.COMPACT), again.getValue(DaftWindowSizeClass.COMPACT))
    }

    @Test
    fun aSavedLayoutGetsNewCardsAndLosesUnknownOnes() {
        val got = ProgressLayoutStore.clean(listOf(CardPlacement("nope", "full"), CardPlacement("pbs", "huge"), CardPlacement("pbs", "wide")), DaftWindowSizeClass.EXPANDED)
        assertEquals(ProgressCardDef.entries.size, got.size)
        assertEquals("full", got.first { it.id == "pbs" }.size)
    }
}
