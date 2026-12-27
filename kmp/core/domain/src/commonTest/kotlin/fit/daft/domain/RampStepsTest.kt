package fit.daft.domain

import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.withRampSteps
import kotlin.test.Test
import kotlin.test.assertEquals

class RampStepsTest {
    @Test
    fun aRampWithoutAPowerGetsOnePerStep() {
        val steps = Workout(intervals = listOf(WorkoutInterval(duration = 60.0, steps = listOf(WorkoutStep(duration = 60.0, powerStart = 0.5, powerEnd = 1.0, cadence = 90.0, ramp = true)))))
            .withRampSteps().intervals.single().steps
        assertEquals(6, steps.size)
        assertEquals(60.0, steps.sumOf { it.duration!! })
        assertEquals(listOf(0.5, 0.6, 0.7, 0.8, 0.9, 1.0), steps.map { kotlin.math.round(it.power!! * 100) / 100 })
        assertEquals(90.0, steps.last().cadence)
    }

    @Test
    fun otherWorkoutsStayAsTheyAre() {
        for (w in BuiltInWorkouts.all()) assertEquals(w, w.withRampSteps())
    }
}
