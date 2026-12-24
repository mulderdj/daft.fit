package fit.daft.domain.fuelling

import fit.daft.domain.math.clamp
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.Workout
import kotlin.math.floor
import kotlin.math.max

data class IntakeRecommendation(
    val minGh: Int,
    val maxGh: Int,
    val targetGh: Int,
    val band: String,
    val bandLabel: String,
    val intakeGrams: Int,
)

data class FuellingEstimate(
    val workKj: Double,
    val burnedGrams: Int,
    val burnedGramsExact: Double,
    val burnRateGh: Int,
    val intensityFactor: Double,
    val minGh: Int,
    val maxGh: Int,
    val targetGh: Int,
    val band: String,
    val bandLabel: String,
    val intakeGrams: Int,
)

data class FuellingTick(
    val burnedGrams: Int,
    val burnedGramsExact: Double,
    val burnRateGh: Int,
    val workKj: Double,
    val elapsedSec: Double,
    val intake: IntakeRecommendation,
    val reminder: String?,
)

/**
 * In-ride carbohydrate fuelling calculator & reminder tracker ported from `src/fuelling.js`.
 */
object Fuelling {
    val REMINDER_INTERVALS: List<Int> = listOf(0, 15, 20, 30)

    fun formatReminderSetting(minutes: Int): String = when (minutes) {
        15 -> "15m"
        20 -> "20m"
        30 -> "30m"
        else -> "Off"
    }

    fun nextReminderSetting(current: Int): Int {
        val idx = REMINDER_INTERVALS.indexOf(current).let { if (it < 0) 0 else it }
        return REMINDER_INTERVALS[(idx + 1) % REMINDER_INTERVALS.size]
    }

    fun carbFraction(intensityFactor: Double): Double {
        if (!intensityFactor.isFinite() || intensityFactor <= 0.0) return 0.0
        return clamp(0.35, 1.0, intensityFactor - 0.05)
    }

    fun estimateBurnRateGh(powerWatts: Double, ftpWatts: Double = 200.0): Double {
        if (!powerWatts.isFinite() || powerWatts <= 0.0) return 0.0
        val safeFtp = if (ftpWatts.isFinite() && ftpWatts > 0.0) ftpWatts else 200.0
        return 0.9 * powerWatts * carbFraction(powerWatts / safeFtp)
    }

    fun recommendIntake(
        durationSec: Double = 0.0,
        plannedDurationSec: Double = 0.0,
        intensityFactor: Double = 0.0,
    ): IntakeRecommendation {
        val elapsedSec = max(0.0, durationSec)
        val effectiveSec = max(elapsedSec, max(0.0, plannedDurationSec))
        val durationMin = effectiveSec / 60.0
        val ifClamped = clamp(0.0, 1.5, if (intensityFactor.isFinite()) intensityFactor else 0.0)

        val minGh: Int
        val maxGh: Int
        val targetGh: Int
        val band: String
        when {
            durationMin < 60.0 && ifClamped < 0.85 -> {
                minGh = 0; maxGh = 30; band = "0–30"
                targetGh = if (durationMin < 45.0 && ifClamped < 0.70) {
                    0
                } else {
                    jsRoundInt(clamp(0.0, 30.0, (ifClamped - 0.50) * 60.0 + max(0.0, durationMin - 30.0) * 0.4))
                }
            }
            (durationMin > 120.0 && ifClamped >= 0.60) ||
                (durationMin >= 75.0 && ifClamped >= 0.85) ||
                (durationMin >= 60.0 && ifClamped >= 0.90) -> {
                minGh = 60; maxGh = 90; band = "60–90"
                targetGh = jsRoundInt(
                    clamp(
                        60.0,
                        90.0,
                        60.0 + max(0.0, ifClamped - 0.70) * 80.0 + max(0.0, (durationMin - 120.0) / 60.0) * 10.0,
                    ),
                )
            }
            else -> {
                minGh = 30; maxGh = 60; band = "30–60"
                targetGh = jsRoundInt(clamp(30.0, 60.0, 35.0 + max(0.0, ifClamped - 0.60) * 80.0))
            }
        }

        val intakeGrams = jsRoundInt(targetGh * (elapsedSec / 3600.0))
        return IntakeRecommendation(minGh, maxGh, targetGh, band, "$band g/h", intakeGrams)
    }

    fun estimateFuelling(
        workKj: Double = 0.0,
        power: Double = 0.0,
        avgPower: Double? = null,
        ftp: Double = 200.0,
        elapsedSec: Double = 0.0,
        plannedDurationSec: Double = 0.0,
    ): FuellingEstimate {
        val safeWork = max(0.0, workKj)
        val safePower = max(0.0, power)
        val safeFtp = if (ftp.isFinite() && ftp > 0.0) ftp else 200.0
        val safeElapsed = max(0.0, elapsedSec)
        val derivedAvgPower = if (avgPower != null && avgPower.isFinite()) {
            max(0.0, avgPower)
        } else if (safeElapsed > 0.0 && safeWork > 0.0) {
            (safeWork * 1000.0) / safeElapsed
        } else {
            safePower
        }
        val avgIf = if (derivedAvgPower > 0.0) derivedAvgPower / safeFtp else 0.0
        val currentIf = if (safePower > 0.0) safePower / safeFtp else 0.0
        val effectiveIf = if (avgIf > 0.0) avgIf else currentIf
        val burnedExact = if (safeWork > 0.0) (safeWork * carbFraction(if (avgIf > 0.0) avgIf else 0.65)) / 4.0 else 0.0
        val burnRateExact = estimateBurnRateGh(safePower, safeFtp)
        val intake = recommendIntake(safeElapsed, plannedDurationSec, effectiveIf)

        return FuellingEstimate(
            workKj = jsRoundDecimals(safeWork, 1),
            burnedGrams = jsRoundInt(burnedExact),
            burnedGramsExact = burnedExact,
            burnRateGh = jsRoundInt(burnRateExact),
            intensityFactor = jsRoundDecimals(effectiveIf, 2),
            minGh = intake.minGh,
            maxGh = intake.maxGh,
            targetGh = intake.targetGh,
            band = intake.band,
            bandLabel = intake.bandLabel,
            intakeGrams = intake.intakeGrams,
        )
    }

    fun workoutPlannedDurationSec(workout: Workout?): Double {
        var total = 0.0
        for (iv in workout?.intervals.orEmpty()) {
            if (iv.steps.isNotEmpty()) {
                val fallback = iv.duration ?: 0.0
                for (s in iv.steps) {
                    val d = s.duration?.takeIf { it > 0.0 } ?: fallback
                    if (d > 0.0) total += d
                }
            } else if ((iv.duration ?: 0.0) > 0.0) {
                total += iv.duration!!
            }
        }
        return total
    }

    fun formatFuelReminderToast(reminderMinutes: Int, elapsedSec: Double, targetGh: Int?): String {
        val remMin = max(1, reminderMinutes)
        val elapsedMin = max(1, jsRoundInt(elapsedSec / 60.0))
        val rate = if (targetGh != null && targetGh > 0) targetGh else 45
        val servingGrams = max(15, jsRoundInt((rate * remMin) / 60.0))
        return "Fuel check · ~$servingGrams g carbs ($elapsedMin min)"
    }
}

class FuellingTracker(
    ftp: Double = 200.0,
    reminderMinutes: Int = 0,
) {
    private var ftp: Double = if (ftp.isFinite() && ftp > 0.0) ftp else 200.0
    var reminderMinutes: Int = if (reminderMinutes in Fuelling.REMINDER_INTERVALS) reminderMinutes else 0
        private set
    private var workKj: Double = 0.0
    private var burnedExact: Double = 0.0
    private var elapsedSec: Double = 0.0
    private var plannedDurationSec: Double = 0.0
    private var lastPower: Double = 0.0
    private var lastReminderSlot: Int = 0

    fun reset() {
        workKj = 0.0
        burnedExact = 0.0
        elapsedSec = 0.0
        lastPower = 0.0
        lastReminderSlot = 0
    }

    fun setReminderMinutes(minutes: Int) {
        val clean = if (minutes in Fuelling.REMINDER_INTERVALS) minutes else 0
        if (clean == reminderMinutes) return
        reminderMinutes = clean
        lastReminderSlot = if (clean > 0) floor(elapsedSec / (clean * 60.0)).toInt() else 0
    }

    fun setFtp(nextFtp: Double) {
        if (nextFtp.isFinite() && nextFtp > 0.0) ftp = nextFtp
    }

    fun setPlannedDurationSec(seconds: Double) {
        plannedDurationSec = if (seconds.isFinite() && seconds > 0.0) seconds else 0.0
    }

    fun tick(
        power: Double = 0.0,
        elapsedSec: Double? = null,
        dt: Double = 1.0,
        ftp: Double? = null,
        plannedDurationSec: Double? = null,
    ): FuellingTick {
        if (ftp != null) setFtp(ftp)
        if (plannedDurationSec != null) setPlannedDurationSec(plannedDurationSec)

        val safeDt = if (dt.isFinite() && dt > 0.0) dt else 1.0
        val p = if (power.isFinite() && power > 0.0) power else 0.0
        lastPower = p

        if (p > 0.0) {
            val stepKj = (p * safeDt) / 1000.0
            workKj += stepKj
            burnedExact += (stepKj * Fuelling.carbFraction(p / this.ftp)) / 4.0
        }

        this.elapsedSec = if (elapsedSec != null && elapsedSec.isFinite()) max(0.0, elapsedSec) else this.elapsedSec + safeDt
        val avgPower = if (this.elapsedSec > 0.0) (workKj * 1000.0) / this.elapsedSec else p
        val avgIf = if (avgPower > 0.0) avgPower / this.ftp else if (p > 0.0) p / this.ftp else 0.0
        val burnRateGh = jsRoundInt(Fuelling.estimateBurnRateGh(p, this.ftp))
        val intake = Fuelling.recommendIntake(this.elapsedSec, this.plannedDurationSec, avgIf)

        var reminder: String? = null
        if (reminderMinutes > 0 && this.elapsedSec >= reminderMinutes * 60.0) {
            val slot = floor(this.elapsedSec / (reminderMinutes * 60.0)).toInt()
            if (slot > lastReminderSlot) {
                lastReminderSlot = slot
                reminder = Fuelling.formatFuelReminderToast(reminderMinutes, slot * reminderMinutes * 60.0, intake.targetGh)
            }
        }

        return FuellingTick(
            burnedGrams = jsRoundInt(burnedExact),
            burnedGramsExact = burnedExact,
            burnRateGh = burnRateGh,
            workKj = jsRoundDecimals(workKj, 1),
            elapsedSec = this.elapsedSec,
            intake = intake,
            reminder = reminder,
        )
    }
}
