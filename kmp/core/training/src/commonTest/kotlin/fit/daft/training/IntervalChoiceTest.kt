package fit.daft.training

import fit.daft.training.analysis.Intervals
import fit.daft.training.analysis.RunIntervals
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The rider's own choice of intervals, as src/analysis/intervals.js. */
class IntervalChoiceTest {
    /** 10 m a second for 250 s: two whole kilometres and half of a third. */
    private val ride = List(251) { RideSample(power = 100.0, distance = it * 10.0) }

    private fun pick(mode: String, own: List<LapRange> = emptyList(), pauses: List<PauseRange> = emptyList()) =
        Intervals.pickIntervals(samples = ride, pauses = pauses, ftp = 200.0, choice = Intervals.IntervalChoice(mode, own))

    @Test
    fun everyKilometreOrMile() {
        val km = pick("km", pauses = listOf(PauseRange(110, 115)))
        assertEquals("splits", km.source)
        assertEquals(listOf(0 to 100, 100 to 200, 200 to 251), km.intervals.map { it.start to it.end })
        assertEquals(listOf(1, 2, 3), km.intervals.map { it.lap })
        assertEquals(5, km.intervals[1].paused)
        assertEquals(listOf(0 to 161, 161 to 251), pick("mile").intervals.map { it.start to it.end })
        assertTrue(Intervals.distanceSplits(ride.take(20)).isEmpty())
    }

    @Test
    fun theRidersOwnWithRecoveriesBetween() {
        val mine = pick("mine", listOf(LapRange(120, 160), LapRange(20, 60), LapRange(165, 200), LapRange(9, 9)))
        assertEquals("mine", mine.source)
        assertEquals(listOf("work", "rest", "work", "work"), mine.intervals.map { it.kind })
        assertEquals(listOf(1, null, 2, 3), mine.intervals.map { it.rep })
        assertEquals("none", pick("none").source)
    }

    @Test
    fun aSetIsNamedByWhatItsRepsShare() {
        // 4 × 400 m, each 2 s slower than the one before, 60 s rest.
        val samples = ArrayList<RideSample>()
        val reps = ArrayList<Intervals.RawInterval>()
        var d = 0.0
        for (i in 0 until 4) {
            val secs = 80 + i * 2
            val from = samples.size
            repeat(secs) { samples += RideSample(distance = d); d += 400.0 / (secs - 1) }
            reps += Intervals.RawInterval(from, samples.size, "work", rep = i + 1)
            repeat(60) { samples += RideSample(distance = d) }
        }
        val set = RunIntervals.groupSets(reps, samples).single()
        assertEquals(4, set.reps)
        assertEquals("400 m", set.label)
        assertEquals(60, set.restS)
        assertEquals(7.0, set.fade!!, 0.1)
        assertEquals("1:25", RunIntervals.groupSets(reps).single().label)
    }
}
