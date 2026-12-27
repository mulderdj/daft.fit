package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.training.model.TrainingStrings
import fit.daft.training.model.WellnessDay
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/training/readiness.js`.
 */
object Readiness {
    private const val RHR_UP: Int = 3
    private const val RHR_WAY_UP: Int = 5
    private const val SLEEP_SHORT: Double = 6.0 * 3600.0
    private const val SLEEP_VERY_SHORT: Double = 5.0 * 3600.0
    private const val BATTERY_LOW: Double = 30.0
    private const val FORM_TIRED: Int = -30
    private const val HARD_DAY_TSS: Int = 100
    private const val REST_AVERAGE_DAYS: Int = 30

    data class ReadinessSignals(
        val tsb: Double?,
        val hrvState: String?,
        val hrvStreak: Int,
        val rhrDiff: Double?,
        val sleepSeconds: Double?,
        val bodyBattery: Double?,
    )

    /** One reason: a text key with its values, so a screen can say it in the rider's language. */
    data class Reason(val key: String, val params: Map<String, Any?> = emptyMap()) {
        /** In English. */
        val text: String get() = TrainingStrings.get(key, params)
    }

    /** [state] is `ready`, `take-care` or `rest`; the reasons that weigh most come first. */
    data class ReadinessVerdict(
        val state: String,
        val reasons: List<Reason>,
        val signals: ReadinessSignals,
        val basis: String,
    )

    private fun pos(v: Double?): Double? = v?.takeIf { it.isFinite() && it > 0.0 }

    private fun plain(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()

    private fun signed(n: Int): String = (if (n > 0) "+" else if (n < 0) "\u2212" else "\u00b1") + abs(n)

    private fun hoursMinutes(seconds: Double): String {
        val m = jsRoundInt(seconds / 60.0)
        return "${m / 60}:${(m % 60).toString().padStart(2, '0')}"
    }

    private fun ordinal(n: Int): String = when {
        n % 100 in 11..13 -> "${n}th"
        n % 10 == 1 -> "${n}st"
        n % 10 == 2 -> "${n}nd"
        n % 10 == 3 -> "${n}rd"
        else -> "${n}th"
    }

    private fun restingHr(d: WellnessDay): Double? = pos(d.rhr) ?: pos(d.restingHR)

    private fun slept(d: WellnessDay): Double? = pos(d.sleepSeconds) ?: pos(d.sleep)?.let { if (it <= 24.0) it * 3600.0 else it }

    /**
     * Today's verdict from last night's health data and the training load:
     * - rest: HRV below its range 2+ nights running; or HRV below and resting HR +5 bpm or more; or
     *   under 5 h of sleep after a hard day (100 TSS or more);
     * - take care, one of: HRV below range; resting HR +3 bpm or more; under 6 h of sleep; Body
     *   Battery under 30; form under -30;
     * - ready otherwise.
     *
     * [summaries] carry their effective load in `tss` ([CountedRides.withLoad]).
     */
    fun readiness(
        today: String,
        days: List<WellnessDay>,
        summaries: List<RideSummary>,
    ): ReadinessVerdict {
        val list = Wellness.sortedDays(days)
        // last night: filed under the morning's date; a day behind still counts
        val night = listOf(today, LocalDates.addDays(today, -1))
            .map { d -> list.firstOrNull { it.day == d } }
            .firstOrNull { it != null && listOf(pos(it.hrv), restingHr(it), slept(it), pos(it.bodyBattery)).any { v -> v != null } }

        val countable = Merge.countable(summaries)
        val tssByDay = Load.dailyTss(countable)
        val first = countable.map { it.day }.filter { it.isNotEmpty() }.minOrNull()?.let { minOf(it, today) } ?: today
        val tsb = Load.pmc(tssByDay, first, today).lastOrNull()?.tsb
        val form = tsb?.let { jsRoundInt(it) } ?: 0
        val yesterday = jsRoundInt(tssByDay[LocalDates.addDays(today, -1)] ?: 0.0)

        val rest = ArrayList<Reason>()
        val care = ArrayList<Reason>()
        val fine = ArrayList<Reason>()
        val formReason = mapOf("form" to signed(form))
        if (form < FORM_TIRED) care.add(Reason("rd.tired", formReason))
        val formFine = if (form < FORM_TIRED) emptyList() else listOf(Reason("rd.form", formReason))

        if (night == null) {
            return ReadinessVerdict(
                state = if (care.isNotEmpty()) "take-care" else "ready",
                reasons = care + Reason("rd.noNight") + formFine,
                signals = ReadinessSignals(tsb, null, 0, null, null, null),
                basis = "form",
            )
        }

        // HRV against that night's range, and nights below in a row
        val hrv = pos(night.hrv)
        val range = if (hrv != null) Wellness.hrvRangeOn(list, night.day) else null
        var below = 0
        var hrvState: String? = null
        var hrvCare: Reason? = null // moved to `rest` when resting HR is way up too
        if (hrv != null && range != null) {
            val values = mapOf("hrv" to plain(hrv), "span" to "${plain(range.low)}\u2013${plain(range.high)}")
            var d = night.day
            while (true) {
                val h = pos(list.firstOrNull { it.day == d }?.hrv) ?: break
                val r = Wellness.hrvRangeOn(list, d) ?: break
                if (h >= r.low) break
                below += 1
                d = LocalDates.addDays(d, -1)
            }
            hrvState = if (below > 0) "below" else if (hrv > range.high) "above" else "normal"
            when {
                below >= 2 -> rest.add(Reason("rd.hrvNights", values + ("nth" to ordinal(below))))
                below == 1 -> care.add(Reason("rd.hrvBelow", values).also { hrvCare = it })
                hrvState == "above" -> fine.add(Reason("rd.hrvAbove", values))
                else -> fine.add(Reason("rd.hrvIn", values))
            }
        }

        // resting HR against its 30-day average before that night (at least 7 nights)
        val rhr = restingHr(night)
        var rhrDiff: Int? = null
        if (rhr != null) {
            val from = LocalDates.addDays(night.day, -REST_AVERAGE_DAYS)
            val before = list.filter { it.day >= from && it.day < night.day }.mapNotNull(::restingHr)
            if (before.size >= 7) {
                val diff = jsRoundInt(rhr - before.sum() / before.size)
                rhrDiff = diff
                if (diff >= RHR_UP) care.add(Reason("rd.rhrUp", mapOf("diff" to signed(diff)))) else fine.add(Reason("rd.rhrUsual", mapOf("bpm" to plain(rhr))))
                val low = hrvCare
                if (diff >= RHR_WAY_UP && low != null && rest.isEmpty()) {
                    care.remove(low)
                    rest.add(low)
                }
            }
        }

        // sleep and Body Battery
        val sleep = slept(night)
        if (sleep != null) {
            val time = hoursMinutes(sleep)
            when {
                sleep < SLEEP_VERY_SHORT && yesterday >= HARD_DAY_TSS -> rest.add(Reason("rd.shortHard", mapOf("slept" to time, "tss" to yesterday)))
                sleep < SLEEP_SHORT -> care.add(Reason("rd.short", mapOf("slept" to time)))
                else -> fine.add(Reason("rd.slept", mapOf("slept" to time)))
            }
        }
        val battery = pos(night.bodyBattery)
        if (battery != null) {
            val n = mapOf("n" to plain(battery))
            if (battery < BATTERY_LOW) care.add(Reason("rd.batteryLow", n)) else fine.add(Reason("rd.battery", n))
        }

        return ReadinessVerdict(
            state = if (rest.isNotEmpty()) "rest" else if (care.isNotEmpty()) "take-care" else "ready",
            reasons = rest + care + fine + formFine,
            signals = ReadinessSignals(tsb, hrvState, below, rhrDiff?.toDouble(), sleep, battery),
            basis = "health",
        )
    }

    // --- hard workouts and easier versions ---

    /** 10 and up is watts, below is relative to FTP. */
    private const val WATTS_FROM: Double = 10.0
    private const val EASIER_CAP: Double = 0.85

    private fun has(v: Double?): Boolean = v != null && v.isFinite() && v > 0.0

    /** 10 minutes at 88 % of FTP or more, or 3 minutes above 105 %. */
    fun isHard(workout: SimpleWorkout?, ftp: Double): Boolean {
        var at = 0.0
        var above = 0.0
        for (iv in workout?.intervals.orEmpty()) {
            val steps = iv.steps.ifEmpty { listOf(SimpleWorkoutStep(duration = iv.duration ?: 0.0, power = iv.power)) }
            for (s in steps) {
                val p = s.power?.takeIf { has(it) } ?: continue
                val f = if (p >= WATTS_FROM) (if (ftp > 0.0) p / ftp else 0.0) else p
                val sec = s.duration ?: iv.duration ?: 0.0
                if (f >= 0.88) at += sec
                if (f > 1.05) above += sec
            }
        }
        return at >= 600.0 || above >= 180.0
    }

    /** The same workout, every step above 85 % of FTP brought down to 85 % (units kept). */
    fun easier(workout: SimpleWorkout, ftp: Double): SimpleWorkout {
        fun cap(p: Double?): Double? = when {
            p == null || !has(p) -> p
            p >= WATTS_FROM -> if (ftp > 0.0 && p / ftp > EASIER_CAP) jsRoundInt(EASIER_CAP * ftp).toDouble() else p
            else -> minOf(p, EASIER_CAP)
        }
        return workout.copy(
            id = "${workout.id ?: "workout"}-easier",
            meta = workout.meta.copy(name = "${workout.meta.name} (easier)"),
            intervals = workout.intervals.map { iv ->
                iv.copy(
                    power = cap(iv.power),
                    powerStart = cap(iv.powerStart),
                    powerEnd = cap(iv.powerEnd),
                    steps = iv.steps.map { it.copy(power = cap(it.power), powerStart = cap(it.powerStart), powerEnd = cap(it.powerEnd)) },
                )
            },
        )
    }

    /** The easy run in the place of a hard one on a rest day. */
    fun recoveryRun(): SimpleWorkout = SimpleWorkout(
        id = "readiness-recovery-run",
        meta = SimpleWorkoutMeta(name = "Recovery run", sport = "run"),
        intervals = listOf(300.0 to 0.65, 900.0 to 0.7, 300.0 to 0.65).map { (sec, share) ->
            SimpleWorkoutInterval(duration = sec, steps = listOf(SimpleWorkoutStep(duration = sec, power = share)))
        },
    )

    fun recoverySpin(): SimpleWorkout {
        fun iv(sec: Double, power: Double) = SimpleWorkoutInterval(duration = sec, steps = listOf(SimpleWorkoutStep(duration = sec, power = power)))
        return SimpleWorkout(
            id = "readiness-recovery-spin",
            meta = SimpleWorkoutMeta(name = "Recovery spin"),
            intervals = listOf(iv(300.0, 0.45), iv(1200.0, 0.52), iv(300.0, 0.45)),
        )
    }

    /** The first day in the next week with nothing planned, or null. */
    fun nextFreeDay(plan: List<PlanEntry>, today: String): String? {
        val taken = plan.filterNot { it.deleted }.map { it.day }.toSet()
        return (1..7).map { LocalDates.addDays(today, it) }.firstOrNull { it !in taken }
    }
}
