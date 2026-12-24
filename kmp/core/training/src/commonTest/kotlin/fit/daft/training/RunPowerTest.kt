package fit.daft.training

import fit.daft.training.history.LoadSources
import fit.daft.training.history.RunPower
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.ThresholdValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RunPowerTest {
    private fun run(day: String, watts: Double, hr: Double, device: String = "Watch") = RideSummary(
        id = day, day = day, start = 1L, sport = "running", duration = 3300.0, avgHr = hr,
        bestRunPower = mapOf(1800 to watts + 5, 2700 to watts), runPowerDevice = device, source = "garmin", hasFit = true,
    )

    /** An easy run at 318 W and 150 bpm, threshold 175 bpm, resting 55: 318 x 120 / 95. */
    private val runs = listOf(run("2026-12-01", 318.0, 150.0), run("2026-12-08", 318.0, 150.0), run("2026-12-15", 330.0, 160.0))

    @Test
    fun estimatesTheThresholdFromPowerAndHeartRate() {
        val t = RunPower.estimate(runs, 175.0, { 55.0 }, "2026-12-23")!!
        assertEquals(RunPower.Threshold(402, RunPower.Source.HEART, 3), t)
        assertEquals(t, RunPower.decode(t.encoded()))
    }

    @Test
    fun needsThreeRunsOfOneDeviceNearTheDay() {
        assertNull(RunPower.estimate(runs.take(2), 175.0, { 55.0 }, "2026-12-23"))
        assertNull(RunPower.estimate(runs.take(2) + run("2026-12-15", 250.0, 150.0, "Pod"), 175.0, { 55.0 }, "2026-12-23"))
        assertNull(RunPower.estimate(runs, 175.0, { 55.0 }, "2027-06-01"))
        assertNull(RunPower.estimate(runs, null, { 55.0 }, "2026-12-23"))
    }

    @Test
    fun hardEffortsCountWhenTheyShowMore() {
        // 380 W critical power with 15 kJ above it
        val hard = run("2026-12-20", 300.0, 172.0).copy(bestRunPower = listOf(120, 180, 300, 600, 1200, 2700).associateWith { if (it > 1200) 300.0 else 420.0 + 15_000.0 / it })
        val t = RunPower.estimate(runs + hard, 175.0, { 55.0 }, "2026-12-23")!!
        assertEquals(RunPower.Source.EFFORTS, t.source)
        assertEquals(420, t.watts)
    }

    @Test
    fun countsStrydsZonesWithoutPausesAndZeros() {
        val watts = listOf(200.0, 319.0, 320.0, 360.0, 400.0, 459.0, 460.0, 0.0, 500.0)
        val zones = RunPower.zones(watts.map { RideSample(power = it) }, listOf(PauseRange(8, 9)), 400)!!
        assertEquals(listOf(2, 1, 1, 2, 1), zones.map { it.seconds })
        assertEquals(listOf("Easy", "Moderate", "Threshold", "Interval", "Repetition"), zones.map { it.name })
    }

    @Test
    fun aRunsTssFromTheBikesFtpIsNotItsLoad() {
        val own = RideSummary(id = "a", day = "2026-12-01", start = 1L, sport = "running", duration = 3600.0, tss = 250.0, avgHr = 150.0)
        val load = LoadSources.effectiveLoad(own, thresholds = ThresholdValues(running = 175.0), restingHr = 55.0)
        assertEquals("hr", load.loadSource)
        assertEquals(250.0, LoadSources.effectiveLoad(own.copy(sport = "cycling")).tss)
        assertEquals(250.0, LoadSources.effectiveLoad(own.copy(source = "garmin")).tss)
    }
}
