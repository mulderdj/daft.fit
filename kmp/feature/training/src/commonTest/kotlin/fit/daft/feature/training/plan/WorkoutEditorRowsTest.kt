package fit.daft.feature.training.plan

import fit.daft.domain.model.TextCue
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.WorkoutFormats
import fit.daft.domain.workouts.ZwoWriter
import fit.daft.feature.training.TrainingConverters
import fit.daft.ui.designsystem.DaftUnits
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkoutEditorRowsTest {
    @Test
    fun rampIsWrittenInStepsAndReadBackAsOneRow() {
        val row = EditorRow(durationSec = 300, power = 0.5, ramp = 0.8, slope = 1.5, cadence = 90.0)
        val interval = row.toInterval()
        assertEquals(30, interval.steps.size)
        assertEquals(0.5, interval.steps.first().power)
        assertEquals(0.8, interval.steps.last().power)
        assertEquals(row, EditorRow.fromInterval(interval).single().copy(source = null))
    }

    @Test
    fun unchangedRowKeepsItsCues() {
        val interval = WorkoutInterval(duration = 60.0, steps = listOf(WorkoutStep(duration = 60.0, power = 0.9, messages = listOf(TextCue(offset = 5.0, message = "Go")))))
        val row = EditorRow.fromInterval(interval).single()
        assertEquals(interval, row.toInterval())
        assertEquals(1.0, row.copy(power = 1.0).toInterval().steps.single().power)
    }

    @Test
    fun durations() {
        assertEquals(90, EditorRow.parseDuration("1:30"))
        assertEquals(600, EditorRow.parseDuration("10"))
        assertEquals(3661, EditorRow.parseDuration("1:01:01"))
        assertEquals(null, EditorRow.parseDuration("x"))
        assertEquals("75:05", EditorRow.durationText(4505))
    }

    @Test
    fun aRunRowByDistance() {
        val row = EditorRow(power = 1.0, slope = 1.0, distance = 800.0).timed(240.0)
        assertEquals(192, row.durationSec)
        assertEquals(row, EditorRow.fromInterval(row.toInterval()).single().copy(source = null))
        val ramp = EditorRow(power = 0.7, ramp = 0.9, distance = 2000.0).timed(240.0)
        val back = EditorRow.fromInterval(ramp.toInterval()).single()
        assertEquals(2000.0, back.distance!!, 0.01)
        assertEquals(0.9, back.ramp)
    }

    @Test
    fun distancesAndPacesAsTyped() {
        assertEquals(800.0, EditorRow.parseDistance("800 m"))
        assertEquals(1200.0, EditorRow.parseDistance("1,2km"))
        assertEquals(null, EditorRow.parseDistance("5:00"))
        assertEquals("800 m", EditorRow.distanceText(800.0, DaftUnits.METRIC))
        assertEquals("1.2 km", EditorRow.distanceText(1200.0, DaftUnits.METRIC))
        assertEquals("1 mi", EditorRow.distanceText(EditorRow.parseDistance("1 mi")!!, DaftUnits.IMPERIAL))
        assertEquals("4:00", EditorRow.paceText(1.0, 240.0, DaftUnits.METRIC))
        assertEquals(0.8, EditorRow.parsePace("5:00", 240.0, DaftUnits.METRIC))
        assertEquals(null, EditorRow.parsePace("fast", 240.0, DaftUnits.METRIC))
    }

    @Test
    fun zwoRoundTrip() {
        val workout = Workout(
            meta = WorkoutMeta(name = "Ups & downs", author = "DJ", category = "Custom", description = "<easy>"),
            intervals = listOf(
                EditorRow(300, 0.4, 0.7).toInterval(),
                EditorRow(120, 1.05, cadence = 95.0, slope = 2.0).toInterval(),
                EditorRow(300, 0.7, 0.4).toInterval(),
            ),
        )
        val back = WorkoutFormats.parseToWorkout(ZwoWriter.write(workout), "x.zwo")
        assertEquals("Ups & downs", back.meta.name)
        assertEquals("<easy>", back.meta.description)
        assertEquals(720, TrainingConverters.workoutDurationSec(back))
        assertEquals(EditorRow.fromWorkout(workout).map { it.copy(source = null) }, EditorRow.fromWorkout(back).map { it.copy(source = null) })
    }

    @Test
    fun everyBuiltInWorkoutKeepsItsLengthThroughTheEditorAndZwo() {
        for (w in BuiltInWorkouts.all()) {
            val seconds = TrainingConverters.workoutDurationSec(w)
            val edited = w.copy(intervals = EditorRow.fromWorkout(w).map { it.copy(source = null).toInterval() })
            assertEquals(seconds, TrainingConverters.workoutDurationSec(edited), w.meta.name)
            assertEquals(seconds, TrainingConverters.workoutDurationSec(WorkoutFormats.parseToWorkout(ZwoWriter.write(w), "x.zwo")), w.meta.name)
        }
    }
}
