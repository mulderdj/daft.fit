package fit.daft.feature.training.progress

import fit.daft.training.history.KeyValueStore
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProgressLayoutTest {
    private class Kv : KeyValueStore {
        val map = HashMap<String, String>()
        override fun getString(key: String) = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    @Test
    fun anEditCanBeUndoneAndIsKeptPerKindOfScreen() {
        val kv = Kv()
        val store = ProgressLayoutStore(kv)
        val large = DaftWindowSizeClass.EXPANDED
        var d = LayoutDraft(store.layouts.value.getValue(large))
        d = d.move("pbs", "form").size("pbs", "full").hide("health")
        assertEquals("pbs", d.now.first().id)
        d = d.undo()
        assertFalse(d.now.first { it.id == "health" }.hidden)
        d = d.redo()
        d = d.step("form", 1)
        assertEquals(listOf("pbs", "health", "volume", "form"), d.now.take(4).map { it.id }, "a step passes over a card that is left out")
        store.save(large, d.now)

        val again = ProgressLayoutStore(kv).layouts.value
        assertEquals(d.now, again.getValue(large))
        assertEquals(ProgressLayoutStore.defaults(DaftWindowSizeClass.COMPACT), again.getValue(DaftWindowSizeClass.COMPACT))
        assertEquals("health", d.add("health").now.last().id)
    }

    @Test
    fun cardsFillRowsInOrder() {
        val cards = listOf(CardPlacement("form", "narrow"), CardPlacement("volume", "wide"), CardPlacement("curve", "wide"), CardPlacement("health", "full"), CardPlacement("ftp", "narrow"))
        fun rows(sizeClass: DaftWindowSizeClass, cols: Int) = ProgressLayoutStore.rows(cards, sizeClass, cols).map { r -> r.map { it.first.id } }
        assertEquals(listOf(listOf("form", "volume"), listOf("curve", "ftp"), listOf("health")), rows(DaftWindowSizeClass.EXPANDED, 12))
        assertEquals(4, rows(DaftWindowSizeClass.COMPACT, 12).size)
        assertTrue(ProgressLayoutStore.rows(cards, DaftWindowSizeClass.EXPANDED, 4).all { it.single().second == 4 })
    }

    @Test
    fun aSavedLayoutGetsNewCardsAndLosesUnknownOnes() {
        val got = ProgressLayoutStore.clean(listOf(CardPlacement("nope", "full"), CardPlacement("pbs", "huge"), CardPlacement("pbs", "wide")), DaftWindowSizeClass.EXPANDED)
        assertEquals(ProgressCardDef.entries.size, got.size)
        assertEquals("full", got.first { it.id == "pbs" }.size)
    }
}
