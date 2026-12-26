package fit.daft.training

import fit.daft.fit.FitWriter
import fit.daft.fit.FitMesgNum
import fit.daft.training.fit.FitWorkout
import fit.daft.training.history.Plan
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutMeta
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RunPlanTest {
    @Test
    fun aRunDoesNotDoAPlannedRide() {
        fun entry(id: String, sport: String?) = PlanEntry(id = id, day = "2026-04-06", workout = SimpleWorkout(id = "w", meta = SimpleWorkoutMeta(name = "x", sport = sport)))
        val run = RideSummary(id = "r", day = "2026-04-06", duration = 1800.0, sport = "running")
        val ride = RideSummary(id = "b", day = "2026-04-06", duration = 1800.0)
        val plan = listOf(entry("bike", "bike"), entry("run", "run"))
        assertEquals("run", Plan.matchRide(run, plan)?.id)
        assertEquals("bike", Plan.matchRide(ride, plan)?.id)
        assertNull(Plan.matchRide(run, plan.take(1)))
        assertEquals("any", Plan.matchRide(run, listOf(entry("any", null)))?.id)
    }

    @Test
    fun aFitRunKeepsItsPacesAndDistances() {
        val enc = FitWriter()
        enc.onMesg(FitMesgNum.FILE_ID, mapOf("type" to "workout"))
        enc.onMesg(FitMesgNum.WORKOUT, mapOf("sport" to "running", "num_valid_steps" to 2, "wkt_name" to "Reps"))
        enc.onMesg(FitMesgNum.WORKOUT_STEP, mapOf("message_index" to 0, "duration_type" to "time", "duration_value" to 600_000, "target_type" to "open"))
        enc.onMesg(
            FitMesgNum.WORKOUT_STEP,
            mapOf("message_index" to 1, "duration_type" to "distance", "duration_value" to 80_000, "target_type" to "speed", "target_value" to 0, "custom_target_value_low" to 3900, "custom_target_value_high" to 4100),
        )
        val w = assertNotNull(FitWorkout.workoutFromFit(enc.close(), thresholdPaceSecPerKm = 250.0))
        assertEquals("running", w.meta.sport)
        val rep = w.intervals.last().steps.single()
        assertEquals(800.0, rep.distance)
        assertEquals(1.0, rep.power)
        assertEquals(200.0, rep.duration)
    }
}
