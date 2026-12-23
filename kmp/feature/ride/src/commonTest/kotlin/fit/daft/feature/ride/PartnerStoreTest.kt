package fit.daft.feature.ride

import fit.daft.domain.partner.PartnerAttempt
import fit.daft.domain.partner.PartnerResult
import fit.daft.training.history.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PartnerStoreTest {
    private class MapStore : KeyValueStore {
        private val map = HashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    @Test
    fun keepsTheBestRidesPerRoute() {
        val kv = MapStore()
        listOf(600.0, 580.0, 640.0, 590.0).forEachIndexed { i, time ->
            val attempt = PartnerAttempt(dateMs = i.toLong(), time = time, splits = listOf(time / 2, time))
            PartnerStore.save(kv, PartnerResult(routeKey = "hill", attempt = attempt, best = false, previous = null))
        }
        val kept = PartnerStore.attempts(kv, "hill")
        assertEquals(setOf(580.0, 590.0, 600.0), kept.map { it.time }.toSet())
        assertEquals(listOf(290.0, 580.0), kept.minBy { it.time }.splits)
        assertTrue(PartnerStore.attempts(kv, "other").isEmpty())
    }
}
