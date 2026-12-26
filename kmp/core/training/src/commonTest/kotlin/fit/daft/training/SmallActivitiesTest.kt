package fit.daft.training

import fit.daft.training.history.Merge
import fit.daft.training.history.SmallActivities
import fit.daft.training.model.RideSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SmallActivitiesTest {
    private fun ride(sport: String, seconds: Double, meters: Double?, source: String? = "healthconnect") =
        RideSummary(id = "$source-1", day = "2026-10-23", start = 1_792_000_000_000, sport = sport, duration = seconds, distance = meters, source = source)

    @Test
    fun onlyShortHealthConnectActivitiesAreSmall() {
        val small = listOf(ride("run", 866.0, 1_100.0), ride("cycling", 1_621.0, 400.0), ride("weighttraining", 300.0, null))
        val real = listOf(
            ride("run", 1_800.0, 5_000.0), ride("cycling", 3_600.0, 25_000.0), ride("cycling", 2_700.0, null), ride("weighttraining", 1_200.0, null),
            ride("run", 866.0, 1_100.0, "garmin"), ride("cycling", 300.0, 400.0, null),
        )
        assertEquals(listOf(true, true, true), small.map(SmallActivities::isSmall))
        assertEquals(real.map { false }, real.map(SmallActivities::isSmall))
    }

    /** A small piece that belongs to a real ride must not hide that ride. */
    @Test
    fun aSmallPieceDoesNotHideTheRideItBelongsTo() {
        val merged = Merge.mergeRides(emptyList(), listOf(ride("cycling", 700.0, 400.0).copy(hidden = true), ride("cycling", 5_400.0, 40_000.0, "garmin")))
        assertEquals("garmin-1", merged.single().id)
        assertFalse(merged.single().hidden)
    }
}
