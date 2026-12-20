package fit.daft.domain.tests

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.TextCue
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import kotlin.math.floor
import kotlin.math.max

data class TestLogEntry(val i: Int, val s: Int, val power: Double?)

data class TestEffort(val i: Int, val s: Int, val effort: String, val duration: Double)

data class TestResultValues(
    val p3: Int? = null,
    val p12: Int? = null,
    val cp: Int? = null,
    val wprime: Int? = null,
    val best60: Int? = null,
    val p20: Int? = null,
    val p8a: Int? = null,
    val p8b: Int? = null,
    val ftp: Int? = null,
    val peak: Int? = null,
    val best5: Int? = null,
    val sprints: Int? = null,
    val peakWkg: Double? = null,
    val best5Wkg: Double? = null,
)

data class TestResult(
    val ok: Boolean,
    val values: TestResultValues? = null,
    val reason: String? = null,
)

enum class TestTickAction { LAP }

/**
 * Built-in fitness test protocols, scoring math, and session runner ported from
 * `src/tests/protocols.js`, `src/tests/results.js`, and `src/tests/session.js`.
 */
object FitnessTests {
    const val COVER: Double = 0.9
    val TEST_IDS: Map<String, String> = mapOf(
        "3-12" to "builtin-test-3-12",
        "ramp" to "builtin-test-ramp",
        "20min" to "builtin-test-20min",
        "2x8" to "builtin-test-2x8",
        "sprint" to "builtin-test-sprint",
    )

    private fun fmt(seconds: Int): String =
        if (seconds >= 60) {
            val m = seconds / 60
            val r = seconds % 60
            if (r > 0) "$m min $r s" else "$m min"
        } else {
            "$seconds s"
        }

    private fun cues(duration: Double, start: String, end: String? = null): List<TextCue> {
        val out = mutableListOf(TextCue(0.0, start))
        if (end != null && duration > 20.0) out.add(TextCue(duration - 10.0, end))
        return out
    }

    private fun erg(duration: Double, power: Double, start: String? = null, end: String? = null) =
        WorkoutStep(duration = duration, power = power, messages = cues(duration, start ?: "Easy ${fmt(duration.toInt())}", end))

    private fun allOut(duration: Double, effort: String? = null, start: String? = null, end: String? = null) =
        WorkoutStep(
            duration = duration,
            slope = 1.0,
            effort = effort,
            messages = cues(duration, start ?: "All out ${fmt(duration.toInt())}", end ?: "Empty the tank"),
        )

    private fun single(step: WorkoutStep) = WorkoutInterval(duration = step.duration, steps = listOf(step))

    private fun buildWorkout(test: String, name: String, sub: String, desc: String, intervals: List<WorkoutInterval>) =
        Workout(
            id = "builtin-test-$test",
            meta = WorkoutMeta(
                name = name,
                category = "Test",
                subcategory = sub,
                author = "DAFT.fit",
                description = desc,
                sportType = "bike",
                test = test,
                duration = intervals.sumOf { it.duration ?: 0.0 },
            ),
            intervals = intervals,
        )

    private fun warmup() = erg(600.0, 0.55, "Warm up ${fmt(600)}", "Warm-up ending")
    private fun primers(): List<WorkoutInterval> = (1..3).flatMap { n ->
        listOf(single(erg(60.0, 1.0, "Primer $n")), single(erg(60.0, 0.5)))
    }

    fun threeTwelve(): Workout = buildWorkout(
        test = "3-12",
        name = "3 + 12 min Test",
        sub = "CP and W′",
        desc = "Two all-out efforts, 3 and 12 minutes, 30 minutes apart: CP and W′ from one session.",
        intervals = buildList {
            add(single(warmup()))
            for (n in 1..2) {
                add(single(allOut(10.0, null, "Opener $n")))
                add(single(erg(170.0, 0.5, "Easy", if (n == 2) "Next: 3 min steady" else "Next: opener 2")))
            }
            add(single(erg(180.0, 0.6, "3 min steady", "Next: 3 min all out")))
            add(single(allOut(180.0, "p3", "3 min all out: start hard, hold on", "10 s left: everything")))
            add(single(erg(1800.0, 0.5, "30 min easy recovery", "Next: 12 min all out")))
            add(single(allOut(720.0, "p12", "12 min all out: start a little below your limit, build", "10 s left: everything")))
            add(single(erg(600.0, 0.45, "Cool down ${fmt(600)}")))
        },
    )

    fun ramp(): Workout {
        val steps = (0..25).map { k ->
            val p = jsRoundDecimals(0.52 + 0.06 * k, 2)
            WorkoutStep(duration = 60.0, power = p, messages = listOf(TextCue(0.0, "Step ${k + 1}: ${jsRoundInt(p * 100.0)}%")))
        }
        return buildWorkout(
            test = "ramp",
            name = "Ramp Test",
            sub = "FTP",
            desc = "A 1-minute step up of 6 % FTP until you can't hold the target. FTP = 75 % of your best minute.",
            intervals = listOf(
                single(erg(300.0, 0.46, "Warm up ${fmt(300)}", "Ramp starts")),
                WorkoutInterval(duration = steps.sumOf { it.duration ?: 0.0 }, ramp = true, steps = steps),
                single(erg(600.0, 0.4, "Cool down ${fmt(600)}")),
            ),
        )
    }

    fun twentyMin(): Workout = buildWorkout(
        test = "20min",
        name = "20 min Test",
        sub = "FTP",
        desc = "A 5 min effort to open up, then 20 minutes all out. FTP = 95 % of the 20 min average.",
        intervals = buildList {
            add(single(warmup()))
            addAll(primers())
            add(single(erg(300.0, 0.5, null, "Next: 5 min hard")))
            add(single(allOut(300.0, null, "5 min hard: opens you up", "10 s left")))
            add(single(erg(600.0, 0.5, null, "Next: 20 min all out")))
            add(single(allOut(1200.0, "p20", "20 min all out: pace evenly", "10 s left: everything")))
            add(single(erg(600.0, 0.45, "Cool down ${fmt(600)}")))
        },
    )

    fun twoEight(): Workout = buildWorkout(
        test = "2x8",
        name = "2 × 8 min Test",
        sub = "FTP",
        desc = "Two 8-minute all-out efforts with 10 minutes between. FTP = 90 % of the mean of the two.",
        intervals = buildList {
            add(single(warmup()))
            addAll(primers())
            add(single(erg(300.0, 0.5, null, "Next: 8 min all out")))
            add(single(allOut(480.0, "p8a", "Effort 1", "10 s left")))
            add(single(erg(600.0, 0.5, null, "Next: effort 2")))
            add(single(allOut(480.0, "p8b", "Effort 2", "10 s left: everything")))
            add(single(erg(600.0, 0.45, "Cool down ${fmt(600)}")))
        },
    )

    fun sprint(): Workout = buildWorkout(
        test = "sprint",
        name = "Sprint Test",
        sub = "Peak power",
        desc = "Three 10-second sprints with 3 minutes between, in sim mode at 1 %.",
        intervals = buildList {
            add(single(warmup()))
            for (n in 1..3) {
                add(single(allOut(10.0, "sprint", "Sprint $n")))
                add(single(erg(180.0, 0.45, null, if (n < 3) "Next: sprint ${n + 1}" else null)))
            }
            add(single(erg(300.0, 0.45, "Cool down ${fmt(300)}")))
        },
    )

    fun protocols(): List<Workout> = listOf(threeTwelve(), ramp(), twentyMin(), twoEight(), sprint())

    fun protocol(test: String): Workout? = when (test) {
        "3-12" -> threeTwelve()
        "ramp" -> ramp()
        "20min" -> twentyMin()
        "2x8" -> twoEight()
        "sprint" -> sprint()
        else -> null
    }

    fun efforts(workout: Workout?): List<TestEffort> {
        val out = ArrayList<TestEffort>()
        workout?.intervals?.forEachIndexed { i, iv ->
            iv.steps.forEachIndexed { s, step ->
                val eff = step.effort
                if (eff != null) out.add(TestEffort(i, s, eff, step.duration ?: 0.0))
            }
        }
        return out
    }

    private fun rampIndex(workout: Workout?): Int =
        workout?.intervals?.indexOfFirst { it.ramp } ?: -1

    private fun hasPower(p: Double?): Boolean = p != null && p.isFinite() && p > 0.0
    private fun validPower(p: Double?): Boolean = p != null && p.isFinite() && p >= 0.0

    private fun bestAverage(powers: List<Double>, window: Int): Double? {
        if (powers.size < window) return null
        var sum = 0.0
        var best = 0.0
        for (k in powers.indices) {
            sum += powers[k]
            if (k >= window) sum -= powers[k - window]
            if (k >= window - 1) {
                val avg = sum / window
                if (avg > best) best = avg
            }
        }
        return best
    }

    private data class MeasuredEffort(val avg: Double = 0.0, val samples: List<Double> = emptyList(), val reason: String? = null, val missing: Boolean = false)

    private fun measure(effort: TestEffort, log: List<TestLogEntry>): MeasuredEffort {
        val entries = log.filter { it.i == effort.i && it.s == effort.s }
        if (entries.isEmpty()) return MeasuredEffort(reason = "Stopped before ${effort.effort}", missing = true)
        val validEntries = entries.mapNotNull { e -> e.power?.takeIf { validPower(it) } }
        val hasPositive = validEntries.any { it > 0.0 }
        val last = log.last()
        val stoppedIn = last.i == effort.i && last.s == effort.s && entries.size < effort.duration * COVER
        if (stoppedIn) return MeasuredEffort(reason = "Stopped during ${effort.effort}")
        if (validEntries.size < effort.duration * COVER || !hasPositive) return MeasuredEffort(reason = "No power data")
        return MeasuredEffort(
            avg = validEntries.average(),
            samples = entries.map { e -> e.power?.takeIf { validPower(it) } ?: 0.0 },
        )
    }

    private fun cpTest(log: List<TestLogEntry>, workout: Workout): TestResult {
        val effs = efforts(workout)
        val e3 = effs.first { it.effort == "p3" }
        val e12 = effs.first { it.effort == "p12" }
        val m3 = measure(e3, log); if (m3.reason != null) return TestResult(false, reason = m3.reason)
        val m12 = measure(e12, log); if (m12.reason != null) return TestResult(false, reason = m12.reason)
        val p3 = jsRoundInt(m3.avg)
        val p12 = jsRoundInt(m12.avg)
        if (p3 <= p12) return TestResult(false, TestResultValues(p3 = p3, p12 = p12), "3 min power must exceed 12 min power")
        val cp = (m12.avg * 720.0 - m3.avg * 180.0) / 540.0
        val wprime = (m3.avg - cp) * 180.0
        val values = TestResultValues(p3 = p3, p12 = p12, cp = jsRoundInt(cp), wprime = jsRoundInt(wprime / 10.0) * 10)
        return when {
            !(cp > 0.0) -> TestResult(false, values, "Efforts were too uneven")
            wprime < 5_000.0 -> TestResult(false, values, "W′ too low (${jsRoundDecimals(wprime / 1000.0, 1)} kJ)")
            wprime > 60_000.0 -> TestResult(false, values, "W′ too high (${jsRoundDecimals(wprime / 1000.0, 1)} kJ)")
            else -> TestResult(true, values)
        }
    }

    private fun rampTest(log: List<TestLogEntry>, workout: Workout): TestResult {
        val r = rampIndex(workout)
        val entries = log.filter { it.i == r }
        if (entries.isEmpty()) return TestResult(false, reason = "Stopped before the ramp")
        if (entries.count { hasPower(it.power) } < entries.size * COVER) return TestResult(false, reason = "No power data")
        val best = bestAverage(entries.map { e -> e.power?.takeIf { hasPower(it) } ?: 0.0 }, 60)
            ?: return TestResult(false, reason = "Ramp too short")
        return TestResult(true, TestResultValues(best60 = jsRoundInt(best), ftp = jsRoundInt(best * 0.75)))
    }

    private fun ftpTest(names: List<String>, factor: Double, log: List<TestLogEntry>, workout: Workout): TestResult {
        val all = efforts(workout)
        val avgs = LinkedHashMap<String, Int>()
        for (name in names) {
            val m = measure(all.first { it.effort == name }, log)
            if (m.reason != null) return TestResult(false, reason = m.reason)
            avgs[name] = jsRoundInt(m.avg)
        }
        val mean = avgs.values.average()
        return TestResult(
            ok = true,
            values = TestResultValues(
                p20 = avgs["p20"],
                p8a = avgs["p8a"],
                p8b = avgs["p8b"],
                ftp = jsRoundInt(mean * factor),
            ),
        )
    }

    private fun sprintTest(log: List<TestLogEntry>, workout: Workout, weight: Double?): TestResult {
        val done = efforts(workout).map { e -> e to measure(e, log) }.filter { !it.second.missing }
        if (done.isEmpty()) return TestResult(false, reason = "Stopped before sprint")
        val usable = done.filter { it.second.reason == null }
        if (usable.isEmpty()) return TestResult(false, reason = done.first().second.reason)
        val peak = jsRoundInt(usable.flatMap { it.second.samples }.maxOrNull() ?: 0.0)
        val best5 = jsRoundInt(usable.map { bestAverage(it.second.samples, 5) ?: 0.0 }.maxOrNull() ?: 0.0)
        val peakWkg = if (weight != null && weight > 0.0) jsRoundDecimals(peak / weight, 1) else null
        val best5Wkg = if (weight != null && weight > 0.0) jsRoundDecimals(best5 / weight, 1) else null
        return TestResult(true, TestResultValues(peak = peak, best5 = best5, sprints = usable.size, peakWkg = peakWkg, best5Wkg = best5Wkg))
    }

    fun testResult(test: String, log: List<TestLogEntry>, workout: Workout, weight: Double? = null): TestResult {
        if (log.isEmpty()) return TestResult(false, reason = "Stopped before start")
        return when (test) {
            "3-12" -> cpTest(log, workout)
            "ramp" -> rampTest(log, workout)
            "20min" -> ftpTest(listOf("p20"), 0.95, log, workout)
            "2x8" -> ftpTest(listOf("p8a", "p8b"), 0.90, log, workout)
            "sprint" -> sprintTest(log, workout, weight)
            else -> TestResult(false, reason = "Not a test workout")
        }
    }

    fun reachedEffort(test: String, log: List<TestLogEntry>, workout: Workout): Boolean {
        if (test == "ramp") {
            val r = rampIndex(workout)
            return log.any { it.i == r }
        }
        val first = efforts(workout).firstOrNull() ?: return false
        return log.any { it.i > first.i || (it.i == first.i && it.s >= first.s) }
    }

    fun rampEnded(powers: List<Double>, targets: List<Double>): Boolean {
        if (powers.size < 10 || targets.size < 10) return false
        val p = powers.takeLast(10)
        val t = targets.takeLast(10)
        return p.indices.all { k -> t[k] > 0.0 && !(p[k] >= t[k] / 2.0) }
    }
}

class TestSession(
    private val workout: Workout,
    private val weight: Double? = null,
) {
    val test: String? = workout.meta.test
    private val log = ArrayList<TestLogEntry>()
    private val rampPowers = ArrayList<Double>()
    private val rampTargets = ArrayList<Double>()
    private var rampEndedFlag: Boolean = false
    private var shown: Boolean = false

    fun tick(i: Int, s: Int, power: Double?, ftp: Double): TestTickAction? {
        if (test == null) return null
        val last = log.lastOrNull()
        if (last != null && (i < last.i || (i == last.i && s < last.s))) {
            log.removeAll { it.i > i || (it.i == i && it.s >= s) }
        }
        log.add(TestLogEntry(i, s, power))
        if (test != "ramp" || rampEndedFlag) return null
        val interval = workout.intervals.getOrNull(i) ?: return null
        if (!interval.ramp) return null
        val target = (interval.steps.getOrNull(s)?.power ?: 0.0) * ftp
        rampPowers.add(power ?: 0.0)
        rampTargets.add(target)
        if (rampPowers.size > 10) {
            rampPowers.removeAt(0)
            rampTargets.removeAt(0)
        }
        if (FitnessTests.rampEnded(rampPowers, rampTargets)) {
            rampEndedFlag = true
            return TestTickAction.LAP
        }
        return null
    }

    fun finish(stopped: Boolean = false, overrideWeight: Double? = null): TestResult? {
        val activeTest = test ?: return null
        if (shown) return null
        if (stopped && !FitnessTests.reachedEffort(activeTest, log, workout)) return null
        shown = true
        return FitnessTests.testResult(activeTest, log, workout, overrideWeight ?: weight)
    }
}
