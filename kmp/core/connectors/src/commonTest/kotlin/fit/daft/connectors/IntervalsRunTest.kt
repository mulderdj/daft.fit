package fit.daft.connectors

import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class IntervalsRunTest {
    private fun iv(vararg s: SimpleWorkoutStep) = SimpleWorkoutInterval(duration = s.sumOf { it.duration }, steps = s.toList())

    private val run = SimpleWorkout(
        id = "w",
        meta = SimpleWorkoutMeta(name = "Reps", description = "- Relax\nyour arms", sport = "run"),
        intervals = listOf(
            iv(SimpleWorkoutStep(duration = 630.0, power = 0.72)),
            iv(SimpleWorkoutStep(duration = 180.0, power = 1.07, slope = 1.0, distance = 800.0)),
            SimpleWorkoutInterval(duration = 300.0, steps = List(30) { SimpleWorkoutStep(duration = 10.0, power = 0.7 + 0.2 * it / 29) }),
            iv(SimpleWorkoutStep(duration = 60.0, power = null)),
        ),
    )

    @Test
    fun aRunGoesUpAsText() {
        val body = IntervalsMappers.buildEventBody("e", "2026-04-06", run, "Reps", null, "<zwo/>")
        assertEquals("Run", body["type"]?.jsonPrimitive?.content)
        assertNull(body["file_contents"])
        assertEquals("Relax your arms\n\n- 10m30s 72% Pace\n- 800mtr 107% Pace\n- 5m ramp 70%-90% Pace\n- 1m", body["description"]?.jsonPrimitive?.content)
    }

    @Test
    fun aRunComesBackFromItsDocument() {
        val doc = Json.parseToJsonElement(
            """{"threshold_pace":4.0,"steps":[
              {"duration":600,"pace":{"units":"%pace","value":72}},
              {"reps":2,"steps":[{"distance":800,"duration":200,"pace":{"units":"%pace","start":98,"end":102}},{"duration":60,"freeride":true}]},
              {"duration":300,"pace":{"units":"mins/km","value":5.0}}]}""",
        ).jsonObject
        val w = assertNotNull(IntervalsMappers.parseRunDoc(doc, "id", "Reps"))
        assertEquals("run", w.meta.sport)
        assertEquals(6, w.intervals.size)
        assertEquals(800.0, w.intervals[1].steps.single().distance)
        assertEquals(1.0, w.intervals[1].steps.single().power)
        assertEquals(1000.0 / 300 / 4.0, w.intervals.last().steps.single().power!!, 0.001)
        assertNull(IntervalsMappers.parseRunDoc(null, "id", "Reps"))
    }

    @Test
    fun aRunFileKeepsDistanceAndIncline() {
        val back = IntervalsMappers.parseZwoLite(assertNotNull(IntervalsMappers.writeZwoLite(run)), id = "w", fallbackName = "x")
        val rep = assertNotNull(back).intervals[1].steps.single()
        assertEquals("run", back.meta.sport)
        assertEquals(800.0, rep.distance)
        assertEquals(1.0, rep.slope)
    }
}
