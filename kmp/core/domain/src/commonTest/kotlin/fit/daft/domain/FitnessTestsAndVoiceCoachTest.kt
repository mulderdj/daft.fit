package fit.daft.domain

import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.tests.FitnessTests
import fit.daft.domain.tests.TestLogEntry
import fit.daft.domain.tests.TestSession
import fit.daft.domain.tests.TestTickAction
import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.domain.voicecoach.CoachPriority
import fit.daft.domain.voicecoach.CoachSnapshot
import fit.daft.domain.voicecoach.EnglishPhraseProvider
import fit.daft.domain.voicecoach.VoiceCoach
import fit.daft.domain.voicecoach.VoiceCoachPhrases
import fit.daft.domain.voicecoach.cleanChattiness
import fit.daft.domain.voicecoach.describeInterval
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FitnessTestsAndVoiceCoachTest {
    @Test
    fun allFiveFitnessTestProtocolsAndScoringWork() {
        val all = FitnessTests.protocols()
        assertEquals(5, all.size)
        assertEquals(
            setOf("3-12", "ramp", "20min", "2x8", "sprint"),
            all.mapNotNull { it.meta.test }.toSet(),
        )

        // 3-12 scoring
        val threeTwelve = FitnessTests.threeTwelve()
        val log312 = buildList {
            threeTwelve.intervals.forEachIndexed { idx, iv ->
                val eff = iv.steps.firstOrNull()?.effort
                if (eff == "p3") {
                    repeat(180) { s -> add(TestLogEntry(idx, 0, 400.0 + s * 0.0)) }
                } else if (eff == "p12") {
                    repeat(720) { s -> add(TestLogEntry(idx, 0, 300.0 + s * 0.0)) }
                }
            }
        }
        val res312 = FitnessTests.testResult("3-12", log312, threeTwelve)
        assertTrue(res312.ok, "3-12 failed: ${res312.reason}")
        assertNotNull(res312.values?.cp)
        assertNotNull(res312.values.wprime)

        // 20min scoring
        val twenty = FitnessTests.twentyMin()
        val log20 = buildList {
            twenty.intervals.forEachIndexed { idx, iv ->
                if (iv.steps.firstOrNull()?.effort == "p20") {
                    repeat(1200) { add(TestLogEntry(idx, 0, 280.0)) }
                }
            }
        }
        val res20 = FitnessTests.testResult("20min", log20, twenty)
        assertTrue(res20.ok, "20min failed: ${res20.reason}")
        assertEquals(266, res20.values?.ftp)

        // 2x8 scoring
        val twoEight = FitnessTests.twoEight()
        val log2x8 = buildList {
            twoEight.intervals.forEachIndexed { idx, iv ->
                val eff = iv.steps.firstOrNull()?.effort
                if (eff == "p8a" || eff == "p8b") {
                    repeat(480) { add(TestLogEntry(idx, 0, 300.0)) }
                }
            }
        }
        val res2x8 = FitnessTests.testResult("2x8", log2x8, twoEight)
        assertTrue(res2x8.ok, "2x8 failed: ${res2x8.reason}")
        assertEquals(270, res2x8.values?.ftp)

        // Sprint scoring
        val sprint = FitnessTests.sprint()
        val logSprint = buildList {
            sprint.intervals.forEachIndexed { idx, iv ->
                if (iv.steps.firstOrNull()?.effort != null) {
                    repeat(10) { add(TestLogEntry(idx, 0, 1000.0)) }
                }
            }
        }
        val resSprint = FitnessTests.testResult("sprint", logSprint, sprint, weight = 75.0)
        assertTrue(resSprint.ok, "sprint failed: ${resSprint.reason}")
        assertEquals(1000, resSprint.values?.peak)

        // Ramp auto-end after 10 s well below target + step rewind trims log
        val ramp = FitnessTests.ramp()
        val rampSession = TestSession(ramp)
        val rampIdx = ramp.intervals.indexOfFirst { it.ramp }
        assertTrue(rampIdx >= 0)
        var action: TestTickAction? = null
        for (s in 0 until 12) {
            action = rampSession.tick(i = rampIdx, s = s, power = 10.0, ftp = 250.0)
            if (action == TestTickAction.LAP) break
        }
        assertEquals(TestTickAction.LAP, action)

        // Rewinding back to step 0 trims later ramp steps (so ramp has < 60s and finish reports too short)
        rampSession.tick(i = rampIdx, s = 0, power = 100.0, ftp = 250.0)
        val rewound = rampSession.finish(stopped = true)
        assertNotNull(rewound)
        assertFalse(rewound.ok)
        assertEquals("The ramp lasted less than a minute: not enough for a result.", rewound.reason)
        // Calling finish a second time returns null (shown once)
        assertNull(rampSession.finish(stopped = true))
    }

    @Test
    fun voiceCoachCoversAllTonesChattinessAndNoImmediateRepeats() {
        // All 5 tones x 12 moments populated
        for (t in 1..5) {
            assertEquals(t, VoiceCoachPhrases.cleanTone(t))
            for (m in CoachMoment.entries) {
                val variants = EnglishPhraseProvider.variants(t, m)
                assertTrue(variants.size >= 4, "Tone $t moment $m has ${variants.size} variants")
            }
        }
        assertEquals(3, VoiceCoachPhrases.cleanTone(99))
        assertEquals(0, cleanChattiness(99))

        // No immediate repeat with fixed RNG
        val last = HashMap<String, Int>()
        val first = VoiceCoachPhrases.phrase(3, CoachMoment.GO, rng = { 0.0 }, last = last)
        val second = VoiceCoachPhrases.phrase(3, CoachMoment.GO, rng = { 0.0 }, last = last)
        assertNotEquals(first, second)

        val workIv = WorkoutInterval(duration = 180.0, steps = listOf(WorkoutStep(duration = 180.0, power = 0.9)))
        val easyIv = WorkoutInterval(duration = 60.0, steps = listOf(WorkoutStep(duration = 60.0, power = 0.55)))
        val intervals = listOf(easyIv, workIv)

        val info = describeInterval(workIv, ftp = 250.0)
        assertTrue(info.work)
        assertEquals(225, info.target)

        // Chattiness 0 says nothing
        val silent = VoiceCoach(chattiness = 0, tone = 3, rng = { 0.0 })
        assertTrue(silent.tick(CoachSnapshot(0, 0, 60.0, intervals, 250.0, 130.0)).isEmpty())
        assertTrue(silent.done().isEmpty())

        // Chattiness 3 announces start, upcoming work at 10s, GO, halfway, lastMinute, and done
        val coach = VoiceCoach(chattiness = 3, tone = 4, rng = { 0.0 })
        val start = coach.tick(CoachSnapshot(0, 0, 60.0, intervals, 250.0, 130.0))
        assertEquals(CoachMoment.NEXT_EASY, start.single().moment)
        assertEquals(CoachPriority.HIGH, start.single().priority)

        val announce = coach.tick(CoachSnapshot(50, 0, 10.0, intervals, 250.0, 130.0))
        assertEquals(CoachMoment.NEXT, announce.single().moment)

        val go = coach.tick(CoachSnapshot(60, 1, 180.0, intervals, 250.0, 225.0))
        assertEquals(CoachMoment.GO, go.single().moment)

        val halfway = coach.tick(CoachSnapshot(150, 1, 90.0, intervals, 250.0, 225.0))
        assertEquals(CoachMoment.HALFWAY, halfway.single().moment)

        val lastMin = coach.tick(CoachSnapshot(180, 1, 60.0, intervals, 250.0, 225.0))
        assertEquals(CoachMoment.LAST_MINUTE, lastMin.single().moment)

        val done = coach.done()
        assertFalse(done.isEmpty())
        assertEquals(CoachMoment.DONE, done.last().moment)
    }
}
