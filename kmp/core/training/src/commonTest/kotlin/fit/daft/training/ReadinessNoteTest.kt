package fit.daft.training

import fit.daft.training.history.Readiness
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The readiness note's helpers, as `src/training/readiness.js`. */
class ReadinessNoteTest {
    private fun workout(vararg steps: Pair<Double, Double>) = SimpleWorkout(
        id = "w",
        meta = SimpleWorkoutMeta(name = "W"),
        intervals = steps.map { (sec, p) -> SimpleWorkoutInterval(duration = sec, steps = listOf(SimpleWorkoutStep(duration = sec, power = p))) },
    )

    @Test
    fun hardIsTenMinutesNearFtpOrThreeAbove() {
        assertTrue(Readiness.isHard(workout(600.0 to 0.9), 250.0))
        assertTrue(Readiness.isHard(workout(600.0 to 225.0), 250.0))
        assertTrue(Readiness.isHard(workout(180.0 to 1.2), 250.0))
        assertFalse(Readiness.isHard(workout(3600.0 to 0.75, 120.0 to 1.2), 250.0))
        assertFalse(Readiness.isHard(Readiness.recoverySpin(), 250.0))
    }

    @Test
    fun easierCapsTheStepsInTheirOwnUnits() {
        val e = Readiness.easier(workout(600.0 to 1.0, 600.0 to 250.0, 300.0 to 0.5), 250.0)
        assertEquals("w-easier", e.id)
        assertEquals("W (easier)", e.meta.name)
        assertEquals(listOf(0.85, 213.0, 0.5), e.intervals.map { it.steps.single().power })
    }

    @Test
    fun nextFreeDaySkipsPlannedDaysAndGivesUpAfterAWeek() {
        fun e(day: Int, deleted: Boolean = false) = PlanEntry(id = "$day", day = "2026-12-$day", deleted = deleted)
        assertEquals("2026-12-26", Readiness.nextFreeDay(listOf(e(24), e(25), e(26, deleted = true)), "2026-12-23"))
        assertNull(Readiness.nextFreeDay((24..30).map { e(it) }, "2026-12-23"))
    }
}
