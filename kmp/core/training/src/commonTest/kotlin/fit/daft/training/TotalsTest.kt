package fit.daft.training

import fit.daft.training.history.Totals
import fit.daft.training.model.RideSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TotalsTest {
    private fun ride(day: String, km: Double, sport: String = "cycling", hours: Double = 1.0, up: Double = 100.0, hidden: Boolean = false) =
        RideSummary(id = "$day-$sport-$km", day = day, sport = sport, duration = hours * 3600, distance = km * 1000, elevationGain = up, tss = 50.0, hidden = hidden)

    private val today = "2026-12-25"
    private val rides = listOf(
        ride("2024-02-29", 40.0),
        ride("2025-01-10", 30.0),
        ride("2025-12-25", 20.0),
        ride("2025-12-28", 500.0),
        ride("2026-01-01", 60.0, up = 900.0),
        ride("2026-12-21", 10.0, sport = "running"),
        ride("2026-12-25", 50.0),
        ride("2026-12-26", 999.0),
        ride("2026-06-01", 777.0, hidden = true),
    )

    @Test
    fun thisYearRunsUpToTodayAgainstTheSameDayLastYear() {
        val v = Totals.of(rides, today, Totals.Period.THIS_YEAR)
        assertEquals(3, v.sum.count)
        assertEquals(120_000.0, v.sum.meters)
        assertEquals(3 * 3600.0, v.sum.seconds)
        assertEquals(150.0, v.sum.load)
        assertEquals(50_000.0, v.before, "not the ride of 28 December last year")
        assertEquals(12, v.bars.size)
        assertEquals(60_000.0, v.bars.last().sum.meters)
        assertEquals(mapOf("cycling" to 50_000.0, "running" to 10_000.0, "other" to 0.0), v.bars.last().meters)
    }

    @Test
    fun theRaceStopsTodayAndLastYearRunsOn() {
        val race = Totals.of(rides, today, Totals.Period.THIS_YEAR).race!!
        assertEquals("12-31", race.days.last())
        assertEquals(550_000.0, race.before.last())
        assertEquals(120_000.0, race.now.last { it != null })
        val early = Totals.of(rides, "2026-01-01", Totals.Period.THIS_YEAR).race!!
        assertEquals(listOf(60_000.0), early.now.filterNotNull())
        assertNull(Totals.of(rides.filter { it.day >= "2026" }, today, Totals.Period.THIS_YEAR).race, "no last year to race against")
    }

    @Test
    fun lastYearAndOverall() {
        val last = Totals.of(rides, today, Totals.Period.LAST_YEAR)
        assertEquals(2025, last.year)
        assertEquals(550_000.0, last.sum.meters)
        assertNull(last.before)
        val all = Totals.of(rides, today, Totals.Period.OVERALL)
        assertEquals(listOf("2024", "2025", "2026"), all.bars.map { it.key })
        assertEquals("2024-02-29", all.since)
        assertEquals(7, all.sum.count, "neither tomorrow's nor the hidden one")
    }

    @Test
    fun recordsPerSport() {
        val r = Totals.of(rides, today, Totals.Period.THIS_YEAR).records
        assertEquals("2026-01-01", r.longestRide!!.day)
        assertEquals("2026-12-21", r.longestRun!!.day)
        assertEquals(900.0, r.mostClimbing!!.elevationGain)
        // 60 km each in the week of 1 January and this one: the first.
        assertEquals("2025-12-29", r.biggestWeek!!.first, "a week may start in the year before")
        val runs = Totals.of(rides, today, Totals.Period.THIS_YEAR, "running")
        assertEquals(1, runs.sum.count)
        assertNull(runs.records.longestRide)
        assertTrue(Totals.of(emptyList(), today, Totals.Period.OVERALL).records.isEmpty)
    }
}
