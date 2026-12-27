package fit.daft.ai

import fit.daft.ai.coach.CoachError
import fit.daft.ai.coach.WorkoutDescriber
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RunDescriberTest {
    private fun build(steps: String) =
        WorkoutDescriber.buildWorkout(Json.parseToJsonElement("""{"name":"Reps","sport":"running","steps":[$steps]}"""), 240.0)

    @Test
    fun aRunByDistanceAndPace() {
        val w = build("""{"duration_s":600,"pace_pct":72},{"repeat":2,"steps":[{"distance_m":800,"pace_pct":100,"incline_pct":1},{"duration_s":120,"pace_pct":65}]}""")
        assertEquals("run", w.meta.sport)
        assertEquals(5, w.intervals.size)
        val rep = w.intervals[1].steps.single()
        assertEquals(800.0, rep.distance)
        assertEquals(192.0, rep.duration)
        assertEquals(1.0, rep.slope)
        assertEquals(1.0, rep.power)
    }

    @Test
    fun aRunHasNoPowerAndOneLength() {
        assertFailsWith<CoachError> { build("""{"duration_s":600,"power_pct":72}""") }
        assertFailsWith<CoachError> { build("""{"duration_s":600,"distance_m":800,"pace_pct":72}""") }
        assertFailsWith<CoachError> { build("""{"pace_pct":72}""") }
    }
}
