package fit.daft.feature.training.progress

import fit.daft.domain.date.LocalDates
import fit.daft.training.history.RunningProgress
import fit.daft.training.model.RideSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RunningCardsTest {
    private val today = "2026-12-20"

    private fun run(i: Int) = RideSummary(
        id = "r$i", day = LocalDates.addDays(today, -i * 3), sport = "running", source = "fit",
        duration = 3000.0, distance = 10_000.0, elevationGain = 20.0, avgHr = 150.0, avgSpeed = 3.33, gapSpeed = 3.33,
        bestGap = mapOf(300 to 4.0, 1200 to 3.6), bestEfforts = mapOf(5000 to 1450.0 - i, 10_000 to 3000.0 - i),
    )

    @Test
    fun buildsEveryRunningCardAndBothPbSports() {
        val data = RunningCardsData.build((0 until 30).map(::run), today)
        assertEquals(52, data.weekly.size)
        assertEquals(10.0 * data.weekly.last().runs, data.weekly.last().km, 1e-6)
        assertEquals(6, data.pbs.size)
        assertTrue(data.pbs.getValue("run:all").any)
        assertFalse(data.pbs.getValue("ride:all").any)
        assertTrue(data.paceCurve!!.allTime.any { it != null })
        assertEquals(setOf("cadence", "stanceTime", "verticalRatio", "stepLength"), data.form.keys)
    }

    @Test
    fun pbsOfAPeriodOnlyCountThatPeriod() {
        val data = RunningCardsData.build((0 until 60).map(::run), today)
        val all = data.pbs.getValue("run:all").keys.first { it.key == 5000 }
        val recent = data.pbs.getValue("run:90d").keys.first { it.key == 5000 }
        assertEquals(1450.0 - 59, all.ever!!.value, 1e-6)
        assertEquals(all.ever!!.value, recent.ever!!.value, 1e-6)
    }

    /** The expected numbers are what the web app's run-progress.js gives for the same runs. */
    @Test
    fun predictsRaceTimesAsTheWebApp() {
        val runs = (0 until 30).map { i -> run(i).copy(maxHr = 185.0, distance = if (i % 5 == 0) 21_000.0 else 10_000.0) }
        val data = RunningCardsData.build(runs, today)
        assertEquals(40.9, data.latestVdot!!, 1e-6)
        assertEquals(RunningProgress.MarathonShapeResult(0.472, 14.1, 68, 22.9, 1.0), data.marathonShape)
        assertEquals(
            listOf(5000 to 1419, 10_000 to 2944, 21_097 to 6528, 42_195 to 13_527),
            data.predictions.map { it.metres to it.seconds },
        )
        assertEquals(listOf<Double?>(1.0, 1.0, 1.0, 0.47), data.predictions.map { it.ready })
    }

    @Test
    fun noPredictionsWithoutHeartRate() {
        val data = RunningCardsData.build((0 until 10).map { run(it).copy(avgHr = null) }, today)
        assertTrue(data.predictions.isEmpty())
        assertEquals(null, data.marathonShape)
    }

    @Test
    fun offersAThresholdPaceWhenNoneIsSetOrItIsMoreThanThreePercentOff() {
        val estimate = RunningProgress.ThresholdPaceResult(pace = 290, speed = 3.45, runs = 12, r2 = 0.8)
        assertEquals(estimate, RunningCardsData().withThresholdPace(null, estimate).paceOffer)
        assertEquals(null, RunningCardsData().withThresholdPace(295.0, estimate).paceOffer)
        assertEquals(estimate, RunningCardsData().withThresholdPace(310.0, estimate).paceOffer)
        assertEquals(null, RunningCardsData().withThresholdPace(310.0, null).paceOffer)
    }
}
