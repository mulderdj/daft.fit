package fit.daft.sync

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.Challenges
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.protocol.grading.GradeTotalsEntry
import fit.daft.protocol.grading.PlannedWorkout
import fit.daft.protocol.grading.PlannedWorkoutInterval
import fit.daft.sync.social.ChallengeGraderAdapters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ChallengeGraderWiringTest {

    @Test
    fun workoutChallengeUsesIntervalsAndPlannedVsActual() {
        val ftp = 250.0
        val steps = listOf(
            WorkoutStepV2(d = 60, from = 60.0, unit = "pct"),
            WorkoutStepV2(d = 120, from = 100.0, unit = "pct"),
            WorkoutStepV2(d = 60, from = 50.0, unit = "pct"),
        )
        val expected = PlannedWorkout(
            name = "Test",
            description = "",
            intervals = listOf(
                PlannedWorkoutInterval(60, listOf(60 to 150)),
                PlannedWorkoutInterval(120, listOf(120 to 250)),
                PlannedWorkoutInterval(60, listOf(60 to 125)),
            ),
        )
        // Ride matches targets closely (150 W, 250 W, 125 W).
        val samples = (0 until 240).map { t ->
            val p = when {
                t < 60 -> 150.0
                t < 180 -> 250.0
                else -> 125.0
            }
            GradeSample(t = t.toDouble(), power = p, heartRate = 145.0)
        }
        val ride = GradeRideInput(
            samples = samples,
            startMs = 1_700_000_000_000L,
            sport = "cycling",
            ftp = ftp,
            workoutIntervalDurations = listOf(60, 120, 60),
        )
        val spec = ChallengeSpecV2(
            block = BlockSpec.Workout(
                scale = "personal",
                targetType = "power",
                steps = steps,
                workoutSha256 = Challenges.workoutStepsSha256(steps),
                medals = MedalThresholds(bronze = 70.0, silver = 85.0, gold = 95.0),
                minCompletedPct = 85,
            ),
        )

        val graded = ChallengeGraderAdapters.gradeRideV2(
            ride = ride,
            fitBytes = byteArrayOf(1, 2, 3, 4),
            sport = "cycling",
            spec = spec,
            athlete = GradeAthlete(ftp = ftp),
        )
        assertTrue(graded.pass, "Expected pass, reasons=${graded.reasons}")
        assertEquals("gold", graded.medal)
        assertEquals(100, graded.proof?.compliancePct)
        assertEquals(100, graded.proof?.completedPct)
    }

    @Test
    fun runningGapAndPaceWorkoutUseRunAnalysis() {
        val thresholdPaceSpk = 250.0 // 4:10 /km => 4.0 m/s
        val samples = (0 until 600).map { t ->
            GradeSample(
                t = t.toDouble(),
                speed = 4.0,
                distance = t * 4.0,
                altitude = 100.0 + (t * 0.01),
                heartRate = 160.0,
            )
        }
        val ride = GradeRideInput(
            samples = samples,
            startMs = 1_700_000_000_000L,
            sport = "running",
        )
        val steps = listOf(
            WorkoutStepV2(d = 120, from = 75.0, unit = "pct"),
            WorkoutStepV2(d = 300, from = 100.0, unit = "pct"),
            WorkoutStepV2(d = 120, from = 75.0, unit = "pct"),
        )
        val spec = ChallengeSpecV2(
            block = BlockSpec.Workout(
                scale = "personal",
                targetType = "pace",
                steps = steps,
                workoutSha256 = Challenges.workoutStepsSha256(steps),
                medals = MedalThresholds(bronze = 70.0, silver = 85.0, gold = 95.0),
                minCompletedPct = 85,
            ),
        )

        val graded = ChallengeGraderAdapters.gradeRideV2(
            ride = ride,
            fitBytes = byteArrayOf(5, 6, 7, 8),
            sport = "running",
            spec = spec,
            athlete = GradeAthlete(runningPace = thresholdPaceSpk),
        )
        assertTrue(graded.pass, "Expected running pace pass, reasons=${graded.reasons}")
        assertNotNull(graded.proof?.compliancePct)
        assertEquals("gold", graded.medal)
    }

    @Test
    fun totalsTssChallengeUsesLoadSources() {
        val samples = (0 until 3600).map { t ->
            GradeSample(t = t.toDouble(), speed = 4.0, distance = t * 4.0, heartRate = 155.0)
        }
        val entry = GradeTotalsEntry(
            rideId = "run-1",
            ride = GradeRideInput(samples = samples, startMs = 1_700_000_000_000L, sport = "running"),
            fitBytes = byteArrayOf(9, 10, 11),
            athlete = GradeAthlete(runningPace = 250.0, lthr = 165.0),
        )
        val spec = ChallengeSpecV2(
            block = BlockSpec.Totals(
                metric = "tss",
                medals = MedalThresholds(bronze = 50.0, silver = 80.0, gold = 100.0),
            ),
        )
        val graded = ChallengeGraderAdapters.gradeTotalsV2(
            sport = "running",
            spec = spec,
            entries = listOf(entry),
        )
        assertTrue(graded.pass, "Expected totals TSS pass, reasons=${graded.reasons}")
        assertEquals("gold", graded.medal)
        assertNotNull(graded.value)
        assertTrue(graded.value!! >= 95.0)
    }
}
