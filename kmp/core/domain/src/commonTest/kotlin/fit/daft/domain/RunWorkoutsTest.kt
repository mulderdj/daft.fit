package fit.daft.domain

import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.tests.FitnessTests
import fit.daft.domain.tests.TestLogEntry
import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.domain.voicecoach.CoachSnapshot
import fit.daft.domain.voicecoach.RunCoaching
import fit.daft.domain.voicecoach.VoiceCoach
import fit.daft.domain.voicecoach.describeRunInterval
import fit.daft.domain.watch.SessionWatch
import fit.daft.domain.watch.WatchEffect
import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.RunWorkouts
import fit.daft.domain.workouts.WorkoutFormats
import fit.daft.domain.workouts.ZwoWriter
import fit.daft.domain.workouts.isRun
import fit.daft.domain.workouts.runMeters
import fit.daft.domain.workouts.timedFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunWorkoutsTest {
    private fun run(vararg steps: WorkoutStep) = Workout(
        meta = WorkoutMeta(name = "Run", sportType = "run"),
        intervals = steps.map { WorkoutInterval(duration = it.duration, steps = listOf(it)) },
    )

    private fun watch(workout: Workout) = SessionWatch(ftp = 250.0).apply {
        configure(activityKind = ActivityKind.RUN_INDOOR, thresholdPaceSecPerKm = 240.0)
        loadWorkout(workout)
        startWorkout()
    }

    @Test
    fun theLibraryIsRunsWithinReach() {
        val all = RunWorkouts.all()
        assertEquals(16, all.size)
        assertEquals(all.size + BuiltInWorkouts.all().size, (all + BuiltInWorkouts.all()).map { it.meta.name }.toSet().size)
        for (w in all) {
            assertTrue(w.isRun, w.meta.name)
            assertTrue(w.intervals.isNotEmpty(), w.meta.name)
            assertTrue((w.timedFor(300.0).meta.duration ?: 0.0) in 900.0..9000.0, "${w.meta.name}: ${w.meta.duration}")
            for (s in w.intervals.flatMap { it.steps }) assertTrue((s.power ?: 1.0) in 0.5..1.6, "${w.meta.name}: ${s.power}")
        }
    }

    @Test
    fun theLibrarySurvivesAZwoFile() {
        for (w in RunWorkouts.all()) {
            val back = WorkoutFormats.parseToWorkout(ZwoWriter.write(w), "x.zwo")
            assertTrue(back.isRun, w.meta.name)
            assertEquals(w.runMeters(270.0), back.runMeters(270.0), 5.0, w.meta.name)
        }
    }

    @Test
    fun aDistanceIsTimedForTheRunner() {
        val w = run(WorkoutStep(duration = 1.0, power = 1.0, distance = 800.0)).timedFor(240.0)
        assertEquals(192.0, w.intervals.single().duration)
        assertEquals(192.0, w.meta.duration)
        assertEquals(800.0, w.runMeters(240.0))
    }

    @Test
    fun aStepByDistanceCountsDownInMetres() {
        val w = watch(run(WorkoutStep(duration = 100.0, power = 1.0, distance = 400.0), WorkoutStep(duration = 30.0, power = 0.7)))
        assertEquals(400.0, w.stepMetersLeft)
        repeat(39) { w.tick(10.0) }
        assertEquals(0, w.intervalIndex)
        assertEquals(10.0, w.stepMetersLeft!!, 0.001)
        // Standing still, the step waits.
        repeat(5) { w.tick(0.0) }
        assertEquals(10.0, w.stepMetersLeft!!, 0.001)
        w.tick(10.0)
        assertEquals(1, w.intervalIndex)
        assertNull(w.stepMetersLeft)
    }

    @Test
    fun withoutASpeedItRunsOnTheEstimate() {
        val w = watch(run(WorkoutStep(duration = 100.0, power = 1.0, distance = 400.0), WorkoutStep(duration = 30.0, power = 0.7)))
        repeat(99) { w.tick() }
        assertEquals(0, w.intervalIndex)
        w.tick()
        assertEquals(1, w.intervalIndex)
    }

    @Test
    fun theEndOfARunLetsGoOfTheBelt() {
        val w = watch(run(WorkoutStep(duration = 2.0, power = 1.0, slope = 3.0)))
        val effects = List(3) { w.tick() }.flatten()
        assertTrue(WatchEffect.SetSpeedTarget(0.0) in effects)
        assertTrue(WatchEffect.SetInclineTarget(0.0) in effects)
    }

    @Test
    fun theRunTestGivesAThresholdPace() {
        val w = FitnessTests.runThreshold()
        assertTrue(w.isRun)
        val at = w.intervals.indexOfFirst { iv -> iv.steps.any { it.effort != null } }
        fun log(seconds: Int, speed: Double?) = List(seconds) { TestLogEntry(at, 0, speed) }
        val ok = FitnessTests.testResult(FitnessTests.RUN_TEST, log(1800, 4.0), w)
        assertEquals(250, ok.values?.pace)
        assertFalse(FitnessTests.testResult(FitnessTests.RUN_TEST, emptyList(), w).ok)
        assertFalse(FitnessTests.testResult(FitnessTests.RUN_TEST, log(900, 4.0), w).ok)
        assertFalse(FitnessTests.testResult(FitnessTests.RUN_TEST, log(1800, null), w).ok)
    }

    @Test
    fun theCoachSpeaksInPaces() {
        val coaching = RunCoaching(240.0, 4.6)
        val steps = run(
            WorkoutStep(duration = 200.0, power = 0.7),
            WorkoutStep(duration = 192.0, power = 1.0, distance = 800.0),
            WorkoutStep(duration = 200.0, power = 0.7),
        ).intervals
        val info = describeRunInterval(steps[1], coaching)
        assertEquals("800 metres at 4 minutes per kilometre", info.desc)
        assertTrue(info.work)
        assertFalse(describeRunInterval(steps[0], coaching).work)

        val coach = VoiceCoach(chattiness = 3, tone = 3, rng = { 0.0 })
        fun snap(t: Int, i: Int, left: Double) = CoachSnapshot(t, i, left, steps, 250.0, 0.0, run = coaching)
        coach.tick(snap(0, 0, 200.0))
        coach.tick(snap(1, 0, 11.4))
        // The countdown of a distance can jump past the ten seconds.
        val next = coach.tick(snap(2, 0, 8.7)).single()
        assertEquals(CoachMoment.NEXT, next.moment)
        assertTrue("4 minutes" in next.text, next.text)
        var t = 3
        for (left in 192 downTo 1) coach.tick(snap(t++, 1, left.toDouble()))
        val recap = (0..20).flatMap { coach.tick(snap(t + it, 2, 200.0 - it)) }.firstOrNull { it.moment == CoachMoment.RECAP_OVER }
        assertTrue("watt" !in describeRunInterval(steps[0], coaching).desc)
        assertNotNull(recap)
    }
}
