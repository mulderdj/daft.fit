package fit.daft.feature.training.progress

import fit.daft.domain.date.LocalDates
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.WellnessDay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CyclingCardsTest {
    private val today = "2026-12-20"

    private fun ride(day: String, id: String = "r$day", best20: Double = 280.0, after1000: Double? = null) = RideSummary(
        id = id,
        day = day,
        sport = "cycling",
        duration = 7200.0,
        tss = 100.0,
        kj = 1800.0,
        np = 210.0,
        avgPower = 200.0,
        avgHr = 131.0,
        decoupling = 3.5,
        intensity = 0.7,
        weight = 72.0,
        zoneSeconds = listOf(1800.0, 3600.0, 900.0, 600.0, 200.0, 80.0, 20.0),
        best = mapOf(300 to best20 * 1.15, 1200 to best20, 3600 to best20 * 0.93),
        durability = after1000?.let { mapOf("1000:300" to it) } ?: emptyMap(),
    )

    private val workout = SimpleWorkout(intervals = listOf(SimpleWorkoutInterval(duration = 3600.0, power = 0.75)))

    @Test
    fun buildsAYearOfWeeksForEveryCard() {
        val rides = (0 until 20).map { ride(LocalDates.addDays(today, -it * 7)) }
        val data = CyclingCardsData.build(rides, emptyList(), emptyList(), today, ftp = 250.0)
        assertEquals(52, data.volume.size)
        assertEquals(52, data.cpTrend.size)
        assertEquals(52, data.ftpRows.size)
        assertEquals(12, data.zonesWeek.size)
        assertEquals(LocalDates.weekStart(today), data.volume.last().week)
        assertEquals(2.0, data.volume.last().totals.sports["cycling"]?.hours ?: 0.0, 1e-6)
        assertEquals(20, data.efficiency.size)
        assertNotNull(data.profileMen)
    }

    @Test
    fun ftpNudgeOnlyWhenTheEstimateIsMoreThanFivePercentOff() {
        val rides = (0 until 6).map { ride(LocalDates.addDays(today, -it * 3), best20 = 300.0) }
        val est = CyclingCardsData.build(rides, emptyList(), emptyList(), today, ftp = 285.0).ftpRows.last().ftp
        assertNotNull(est)
        assertNull(CyclingCardsData.build(rides, emptyList(), emptyList(), today, ftp = est).ftpNudge)
        assertEquals(kotlin.math.round(est).toInt(), CyclingCardsData.build(rides, emptyList(), emptyList(), today, ftp = est * 0.8).ftpNudge)
    }

    @Test
    fun durabilityIsAShareOfTheFreshBest() {
        val rides = listOf(ride(today, after1000 = 276.0, best20 = 240.0)) // fresh 5 min = 276 / 1.0 ... 240 * 1.15 = 276
        val week = CyclingCardsData.build(rides, emptyList(), emptyList(), today, 250.0).durability.getValue("1000:300").last()
        assertEquals(100.0, week.pct!!, 1e-6)
        val half = CyclingCardsData.build(listOf(ride(today, after1000 = 138.0, best20 = 240.0)), emptyList(), emptyList(), today, 250.0)
        assertEquals(50.0, half.durability.getValue("1000:300").last().pct!!, 1e-6)
    }

    @Test
    fun weightUsesWeighInsFirstAndPowerPerKilo() {
        val wellness = listOf(WellnessDay(day = today, weight = 70.0), WellnessDay(day = LocalDates.addDays(today, -1), weight = 71.0))
        val data = CyclingCardsData.build(listOf(ride(today)), wellness, emptyList(), today, ftp = 252.0)
        val w = data.weight.last()
        assertEquals(70.5, w.kg!!, 1e-6)
        assertEquals(w.power!! / 70.5, w.wkg!!, 1e-6)
        assertEquals(70.0, data.weightKg)
        // a ride's own weight only counts for a rider without weigh-ins
        val before = LocalDates.addDays(today, -14)
        val rides = listOf(ride(before).copy(weight = 75.0))
        fun kg(w: List<WellnessDay>) = CyclingCardsData.build(rides, w, emptyList(), today, ftp = 252.0).weight.first { it.week == LocalDates.weekStart(before) }.kg
        assertNull(kg(wellness))
        assertEquals(75.0, kg(emptyList()))
    }

    @Test
    fun complianceCountsDoneAndMissedPerWeek() {
        val week = LocalDates.weekStart(today)
        val plan = listOf(
            PlanEntry(id = "a", day = week, workout = workout, rideId = "r$week"),
            PlanEntry(id = "b", day = LocalDates.addDays(week, 1).let { if (it < today) it else week }, workout = workout),
        )
        val data = CyclingCardsData.build(listOf(ride(week)), emptyList(), plan, today, 250.0)
        val row = data.compliance.last()
        assertEquals(1, row.done)
        assertTrue(row.done + row.missed in 1..2)
        assertNotNull(row.loadPct)
        assertEquals(24, data.compliance.size)
    }
}
