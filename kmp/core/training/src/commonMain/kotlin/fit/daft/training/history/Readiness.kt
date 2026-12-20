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
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/training/readiness.js`.
 */
object Readiness {
    private const val SHORT_SLEEP_S: Double = 6.0 * 3600.0
    private const val HARD_DAY_TSS: Double = 100.0
    private const val LOW_BATTERY: Double = 35.0
    private const val RHR_HIGH_DIFF: Double = 4.0
    private const val FATIGUED_TSB: Double = -25.0

    data class ReadinessSignals(
        val tsb: Double?,
        val hrvState: String?,
        val hrvStreak: Int,
        val rhrDiff: Double?,
        val sleepSeconds: Double?,
        val bodyBattery: Double?,
    )

    data class ReadinessVerdict(
        val state: String,
        val reasons: List<String>,
        val signals: ReadinessSignals,
        val basis: String,
    )

    private fun formatHoursMins(seconds: Double): String {
        val totalMin = jsRoundInt(seconds / 60.0)
        val h = totalMin / 60
        val m = totalMin % 60
        return if (m == 0) "${h}h" else "${h}h ${m}m"
    }

    private fun ordinal(n: Int): String = when {
        n % 100 in 11..13 -> "${n}th"
        n % 10 == 1 -> "${n}st"
        n % 10 == 2 -> "${n}nd"
        n % 10 == 3 -> "${n}rd"
        else -> "${n}th"
    }

    fun readiness(
        today: String,
        days: List<WellnessDay>,
        summaries: List<RideSummary>,
        ftp: Double = 200.0,
    ): ReadinessVerdict {
        val countable = Merge.countable(summaries)
        val tssMap = Load.dailyTss(countable)
        val start = LocalDates.addDays(today, -90)
        val pmcRows = Load.pmc(tssMap, start, today)
        val tsb = pmcRows.lastOrNull()?.tsb
        val yesterdayTss = tssMap[LocalDates.addDays(today, -1)] ?: 0.0

        val night = Wellness.latestNight(days, today)
        val hrv = Wellness.hrvState(days, today)
        val rhr = Wellness.restingTrend(days, today)
        val sleep = night?.sleepSeconds ?: night?.sleep
        val bb = night?.bodyBattery

        val hasHealth = hrv != null || rhr != null || sleep != null || bb != null
        val reasons = ArrayList<String>()
        var flags = 0

        if (tsb != null && tsb <= FATIGUED_TSB) {
            flags += 1
            reasons.add(TrainingStrings.get("rd.tired", mapOf("form" to jsRoundInt(tsb))))
        } else if (tsb != null) {
            reasons.add(TrainingStrings.get("rd.form", mapOf("form" to jsRoundInt(tsb))))
        }

        if (!hasHealth) {
            reasons.add(TrainingStrings.get("rd.noNight"))
        } else {
            if (hrv != null) {
                val span = "${jsRoundInt(hrv.range.low)}\u2013${jsRoundInt(hrv.range.high)}"
                when (hrv.state) {
                    "below" -> {
                        flags += if (hrv.streak >= 2) 2 else 1
                        reasons.add(
                            if (hrv.streak >= 2) {
                                TrainingStrings.get(
                                    "rd.hrvNights",
                                    mapOf("hrv" to jsRoundInt(hrv.hrv), "span" to span, "nth" to ordinal(hrv.streak)),
                                )
                            } else {
                                TrainingStrings.get("rd.hrvBelow", mapOf("hrv" to jsRoundInt(hrv.hrv), "span" to span))
                            },
                        )
                    }
                    "above" -> reasons.add(TrainingStrings.get("rd.hrvAbove", mapOf("hrv" to jsRoundInt(hrv.hrv), "span" to span)))
                    else -> reasons.add(TrainingStrings.get("rd.hrvIn", mapOf("hrv" to jsRoundInt(hrv.hrv), "span" to span)))
                }
            }
            if (rhr != null) {
                if (rhr.diff >= RHR_HIGH_DIFF) {
                    flags += 1
                    val diffStr = "+${jsRoundInt(rhr.diff)}"
                    reasons.add(TrainingStrings.get("rd.rhrUp", mapOf("diff" to diffStr)))
                } else {
                    reasons.add(TrainingStrings.get("rd.rhrUsual", mapOf("bpm" to jsRoundInt(rhr.latest))))
                }
            }
            if (sleep != null) {
                val slept = formatHoursMins(sleep)
                if (sleep < SHORT_SLEEP_S) {
                    flags += if (yesterdayTss >= HARD_DAY_TSS) 2 else 1
                    reasons.add(
                        if (yesterdayTss >= HARD_DAY_TSS) {
                            TrainingStrings.get("rd.shortHard", mapOf("slept" to slept, "tss" to jsRoundInt(yesterdayTss)))
                        } else {
                            TrainingStrings.get("rd.short", mapOf("slept" to slept))
                        },
                    )
                } else {
                    reasons.add(TrainingStrings.get("rd.slept", mapOf("slept" to slept)))
                }
            }
            if (bb != null) {
                if (bb <= LOW_BATTERY) {
                    flags += 1
                    reasons.add(TrainingStrings.get("rd.batteryLow", mapOf("n" to jsRoundInt(bb))))
                } else {
                    reasons.add(TrainingStrings.get("rd.battery", mapOf("n" to jsRoundInt(bb))))
                }
            }
        }

        val state = when {
            flags >= 2 -> "take-care"
            flags == 1 -> "easy"
            else -> "ready"
        }

        return ReadinessVerdict(
            state = state,
            reasons = reasons,
            signals = ReadinessSignals(
                tsb = tsb,
                hrvState = hrv?.state,
                hrvStreak = hrv?.streak ?: 0,
                rhrDiff = rhr?.diff,
                sleepSeconds = sleep,
                bodyBattery = bb,
            ),
            basis = if (hasHealth) "health" else "form",
        )
    }

    fun isHard(workout: SimpleWorkout?, ftp: Double): Boolean {
        if (workout == null) return false
        val tss = Plan.plannedTss(workout, ftp) ?: 0.0
        if (tss >= 80.0) return true
        val steps = Plan.workoutSteps(workout)
        return steps.any { (it.power ?: 0.0) >= 0.9 }
    }

    fun easier(workout: SimpleWorkout, factor: Double = 0.85): SimpleWorkout {
        return workout.copy(
            meta = workout.meta.copy(name = "${workout.meta.name} (Easier)"),
            intervals = workout.intervals.map { iv ->
                iv.copy(
                    power = iv.power?.let { it * factor },
                    powerStart = iv.powerStart?.let { it * factor },
                    powerEnd = iv.powerEnd?.let { it * factor },
                    steps = iv.steps.map { st ->
                        st.copy(
                            power = st.power?.let { it * factor },
                            powerStart = st.powerStart?.let { it * factor },
                            powerEnd = st.powerEnd?.let { it * factor },
                        )
                    },
                )
            },
        )
    }

    fun recoverySpin(minutes: Int = 30): SimpleWorkout {
        val dur = max(600, minutes * 60).toDouble()
        return SimpleWorkout(
            meta = SimpleWorkoutMeta(name = "Recovery Spin"),
            intervals = listOf(
                SimpleWorkoutInterval(
                    duration = dur,
                    steps = listOf(SimpleWorkoutStep(duration = dur, power = 0.55)),
                ),
            ),
        )
    }

    fun nextFreeDay(plan: List<PlanEntry>, fromDay: String, maxDays: Int = 14): String {
        val busy = plan.filter { !it.deleted && (it.workout != null || Season.isGoalEvent(it)) }.map { it.day }.toSet()
        for (i in 1..maxDays) {
            val d = LocalDates.addDays(fromDay, i)
            if (!busy.contains(d)) return d
        }
        return LocalDates.addDays(fromDay, 1)
    }
}
