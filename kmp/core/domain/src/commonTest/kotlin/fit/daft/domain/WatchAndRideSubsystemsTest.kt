package fit.daft.domain

import fit.daft.domain.course.CourseBuilder
import fit.daft.domain.course.CourseEffect
import fit.daft.domain.course.CourseFollower
import fit.daft.domain.fuelling.Fuelling
import fit.daft.domain.fuelling.FuellingTracker
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.TrackPointInput
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.partner.PartnerCurve
import fit.daft.domain.partner.PartnerMode
import fit.daft.domain.partner.PartnerTracker
import fit.daft.domain.spindown.SpinDown
import fit.daft.domain.watch.AutoPause
import fit.daft.domain.watch.AutoPauseAction
import fit.daft.domain.watch.AutoPauseMode
import fit.daft.domain.watch.SessionWatch
import fit.daft.domain.watch.WatchEffect
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchAndRideSubsystemsTest {
    @Test
    fun autoPauseRespectsAllModes() {
        val powerPause = AutoPause(mode = AutoPauseMode.POWER)
        var action: AutoPauseAction? = null
        repeat(4) { action = powerPause.tick(watts = 0.0, started = true, paused = false, enabled = true) }
        assertEquals(AutoPauseAction.Pause, action)
        assertEquals(
            AutoPauseAction.Resume,
            powerPause.tick(watts = 45.0, started = false, paused = true, enabled = true),
        )

        val cadPause = AutoPause(mode = AutoPauseMode.CADENCE)
        cadPause.onCadence(0.0)
        var cadAction: AutoPauseAction? = null
        repeat(4) { cadAction = cadPause.tick(watts = 150.0, started = true, paused = false, enabled = true) }
        assertEquals(AutoPauseAction.Pause, cadAction)

        val autoPause = AutoPause(mode = AutoPauseMode.AUTO)
        assertNull(autoPause.tick(watts = 0.0, started = true, paused = false, enabled = true))
        autoPause.onSpeed(2.0)
        assertEquals(AutoPauseMode.SPEED, autoPause.activeSignal())

        // Manual pause must never auto-resume
        powerPause.manual()
        assertNull(powerPause.tick(watts = 200.0, started = false, paused = true, enabled = true))
    }

    @Test
    fun sessionWatchRunsWorkoutAndEmitsTypedEffects() {
        val workout = Workout(
            meta = WorkoutMeta(name = "Short", duration = 20.0),
            intervals = listOf(
                WorkoutInterval(duration = 10.0, steps = listOf(WorkoutStep(duration = 10.0, power = 0.6))),
                WorkoutInterval(duration = 10.0, steps = listOf(WorkoutStep(duration = 10.0, power = 0.9))),
            ),
        )
        val watch = SessionWatch(ftp = 250.0)
        watch.loadWorkout(workout)
        val startEffects = watch.startWorkout()
        assertTrue(startEffects.any { it is WatchEffect.WorkoutStarted })
        assertTrue(watch.workoutRan)

        var finished = false
        repeat(25) {
            val effects = watch.tick()
            if (effects.any { it is WatchEffect.WorkoutDone }) finished = true
        }
        assertTrue(finished)
    }

    @Test
    fun courseFollowerAndPartnerCurveTrackProgress() {
        val track = listOf(
            TrackPointInput(lat = 45.0, lon = 6.0, alt = 500.0),
            TrackPointInput(lat = 45.005, lon = 6.0, alt = 540.0),
            TrackPointInput(lat = 45.010, lon = 6.0, alt = 590.0),
        )
        val course = CourseBuilder.fromTrack(track, name = "Test Climb")
        assertTrue(course.meta.distance!! > 1000.0)

        val courseWorkout = Workout(
            meta = course.meta,
            points = course.points,
            pointsSimplified = course.pointsSimplified,
        )
        val follower = CourseFollower()
        val loadEffects = follower.loadWorkout(courseWorkout)
        assertTrue(loadEffects.any { it is CourseEffect.InitialAltitude })
        val startEffects = follower.start()
        assertTrue(startEffects.any { it is CourseEffect.SlopeChanged })
        val moveEffects = follower.onDistance(200.0)
        assertTrue(moveEffects.any { it is CourseEffect.PositionChanged })

        val curve = PartnerCurve.steady(speedKmh = 30.0, total = 10_000.0)
        assertTrue(abs(curve.distanceAt(120.0) - 1_000.0) <= 1e-6)
        assertTrue(abs(curve.timeAt(1_000.0) - 120.0) <= 1e-6)

        val tracker = PartnerTracker(mode = PartnerMode.STEADY, speedKmh = 30.0)
        tracker.loadWorkout(courseWorkout)
        assertNotNull(tracker.start(0.0))
        tracker.onProgress(distance = 100.0, elapsedSec = 12.0)
        val upd = tracker.onElapsed(12.0)
        assertNotNull(upd)
        assertTrue(abs(upd.gap) <= 1e-6)
    }

    @Test
    fun fuellingSpinDownAndActivityKindInvariantsHold() {
        assertEquals(0.0, Fuelling.carbFraction(0.0))
        assertTrue(Fuelling.carbFraction(1.0) > Fuelling.carbFraction(0.6))
        val est = Fuelling.estimateFuelling(workKj = 1200.0, power = 200.0, ftp = 250.0, elapsedSec = 7200.0)
        assertTrue(est.targetGh > 0)
        assertTrue(est.burnedGrams > 0)

        val tracker = FuellingTracker(ftp = 250.0, reminderMinutes = 15)
        assertNull(tracker.tick(power = 180.0, elapsedSec = 600.0).reminder)
        assertNotNull(tracker.tick(power = 180.0, elapsedSec = 900.0).reminder)
        assertNull(tracker.tick(power = 180.0, elapsedSec = 901.0).reminder)

        assertTrue(SpinDown.needsSpinDown("Wahoo KICKR"))
        assertFalse(SpinDown.needsSpinDown("Tacx Neo 2T"))
        assertEquals(10, SpinDown.nextSetting(5))

        assertEquals("running" to "treadmill", ActivityKind.fitSportOf(ActivityKind.RUN_INDOOR))
        assertEquals(null to null, ActivityKind.fitSportOf(ActivityKind.RIDE_INDOOR))
        val runWorkout = Workout(meta = WorkoutMeta(sportType = "run"))
        assertEquals(ActivityKind.RUN_INDOOR, ActivityKind.kindForWorkout(runWorkout, ActivityKind.RIDE_INDOOR))
        val targets = ActivityKind.runStepTargets(WorkoutStep(power = 1.0, slope = 2.0), 300.0)
        assertTrue(abs(targets.speed - (1000.0 / 300.0)) <= 1e-9)
        assertEquals(2.0, targets.incline)
    }
}
