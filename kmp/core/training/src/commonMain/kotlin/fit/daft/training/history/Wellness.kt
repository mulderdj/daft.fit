package fit.daft.training.history

import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.training.model.WellnessDay
import kotlin.math.sqrt

/**
 * Pure-Kotlin port of `src/training/wellness.js` and the pure normalization/merge
 * rules from `src/connectors/wellness-store.js`.
 *
 * Precedence invariant: `manual > garmin > coros, polar > healthconnect > intervals`.
 */
object Wellness {
    val SOURCE_PRECEDENCE: Map<String, Int> = mapOf(
        "manual" to 5,
        "garmin" to 4,
        "coros" to 3,
        "polar" to 3,
        "healthconnect" to 2,
        "intervals" to 1,
    )

    val METRIC_FIELDS: List<String> = listOf(
        "hrv", "rhr", "sleepSeconds", "sleepScore", "bodyBattery", "stress",
        "weight", "vo2max", "readiness", "soreness", "fatigue", "mood",
        "motivation", "hydration", "steps", "spo2", "respiration",
        "sleepDeep", "sleepRem", "sleepLight", "bodyFat", "skinTempDelta",
    )

    data class HrvRange(
        val low: Double,
        val high: Double,
        val mean: Double,
        val sd: Double,
        val count: Int,
    )

    data class HrvState(
        val state: String,
        val hrv: Double,
        val range: HrvRange,
        val streak: Int,
    )

    data class RestingTrend(
        val latest: Double,
        val mean: Double,
        val diff: Double,
        val count: Int,
    )

    fun wellnessRecordId(rider: String, day: String): String =
        "${rider.ifBlank { "default" }}::$day"

    private fun pos(v: Double?): Double? = if (v != null && v.isFinite() && v > 0.0) v else null

    /**
     * Normalize raw wellness metrics:
     * - `sleep <= 24` is treated as hours and multiplied by `3600` into `sleepSeconds`.
     * - Syncs `rhr` ↔ `restingHR` and `sleepSeconds` ↔ `sleep` aliases.
     */
    fun normalizeWellnessMetrics(raw: WellnessDay): WellnessDay {
        val rhr = pos(raw.rhr) ?: pos(raw.restingHR)
        val rawSleep = pos(raw.sleepSeconds) ?: pos(raw.sleep)
        val sleepSeconds = rawSleep?.let { if (it <= 24.0) it * 3600.0 else it }
        return raw.copy(
            hrv = pos(raw.hrv),
            rhr = rhr,
            restingHR = rhr,
            sleepSeconds = sleepSeconds,
            sleep = sleepSeconds,
            sleepScore = pos(raw.sleepScore),
            bodyBattery = pos(raw.bodyBattery),
            stress = raw.stress?.takeIf { it.isFinite() && it >= 0.0 },
            weight = pos(raw.weight),
            vo2max = pos(raw.vo2max),
            readiness = pos(raw.readiness),
            soreness = pos(raw.soreness),
            fatigue = pos(raw.fatigue),
            mood = pos(raw.mood),
            motivation = pos(raw.motivation),
            hydration = pos(raw.hydration),
            steps = raw.steps?.takeIf { it.isFinite() && it >= 0.0 },
            spo2 = pos(raw.spo2),
            respiration = pos(raw.respiration),
            sleepDeep = pos(raw.sleepDeep),
            sleepRem = pos(raw.sleepRem),
            sleepLight = pos(raw.sleepLight),
            bodyFat = pos(raw.bodyFat),
            skinTempDelta = raw.skinTempDelta?.takeIf { it.isFinite() },
        )
    }

    private fun getMetric(w: WellnessDay, field: String): Double? = when (field) {
        "hrv" -> w.hrv
        "rhr" -> w.rhr
        "sleepSeconds" -> w.sleepSeconds
        "sleepScore" -> w.sleepScore
        "bodyBattery" -> w.bodyBattery
        "stress" -> w.stress
        "weight" -> w.weight
        "vo2max" -> w.vo2max
        "readiness" -> w.readiness
        "soreness" -> w.soreness
        "fatigue" -> w.fatigue
        "mood" -> w.mood
        "motivation" -> w.motivation
        "hydration" -> w.hydration
        "steps" -> w.steps
        "spo2" -> w.spo2
        "respiration" -> w.respiration
        "sleepDeep" -> w.sleepDeep
        "sleepRem" -> w.sleepRem
        "sleepLight" -> w.sleepLight
        "bodyFat" -> w.bodyFat
        "skinTempDelta" -> w.skinTempDelta
        else -> null
    }

    private fun setMetric(w: WellnessDay, field: String, value: Double?): WellnessDay = when (field) {
        "hrv" -> w.copy(hrv = value)
        "rhr" -> w.copy(rhr = value, restingHR = value)
        "sleepSeconds" -> w.copy(sleepSeconds = value, sleep = value)
        "sleepScore" -> w.copy(sleepScore = value)
        "bodyBattery" -> w.copy(bodyBattery = value)
        "stress" -> w.copy(stress = value)
        "weight" -> w.copy(weight = value)
        "vo2max" -> w.copy(vo2max = value)
        "readiness" -> w.copy(readiness = value)
        "soreness" -> w.copy(soreness = value)
        "fatigue" -> w.copy(fatigue = value)
        "mood" -> w.copy(mood = value)
        "motivation" -> w.copy(motivation = value)
        "hydration" -> w.copy(hydration = value)
        "steps" -> w.copy(steps = value)
        "spo2" -> w.copy(spo2 = value)
        "respiration" -> w.copy(respiration = value)
        "sleepDeep" -> w.copy(sleepDeep = value)
        "sleepRem" -> w.copy(sleepRem = value)
        "sleepLight" -> w.copy(sleepLight = value)
        "bodyFat" -> w.copy(bodyFat = value)
        "skinTempDelta" -> w.copy(skinTempDelta = value)
        else -> w
    }

    /**
     * Per-metric precedence merge: incoming value wins iff the field is currently missing,
     * OR `incomingRank >= existingRank` (`manual(3) > garmin(2) > intervals(1)`).
     */
    fun mergeWellnessRecord(
        existing: WellnessDay?,
        rider: String = "default",
        day: String,
        source: String,
        metrics: WellnessDay,
        now: Long = 0L,
    ): WellnessDay {
        val norm = normalizeWellnessMetrics(metrics)
        val r = rider.ifBlank { "default" }
        val inRank = SOURCE_PRECEDENCE[source] ?: 0
        var out = existing?.let { normalizeWellnessMetrics(it) } ?: WellnessDay(
            id = wellnessRecordId(r, day),
            rider = r,
            day = day,
            source = source,
            updatedAt = now,
        )
        val sources = out.fieldSources.toMutableMap()

        for (field in METRIC_FIELDS) {
            val incoming = getMetric(norm, field) ?: continue
            val current = getMetric(out, field)
            val curSource = sources[field] ?: out.source
            val curRank = SOURCE_PRECEDENCE[curSource] ?: 0
            if (current == null || inRank >= curRank) {
                out = setMetric(out, field, incoming)
                if (field == "hrv") out = out.copy(hrvBaselineLow = pos(norm.hrvBaselineLow), hrvBaselineHigh = pos(norm.hrvBaselineHigh))
                sources[field] = source
            }
        }
        val bestSource = sources.values.maxByOrNull { SOURCE_PRECEDENCE[it] ?: 0 } ?: source
        return out.copy(
            id = wellnessRecordId(r, day),
            rider = r,
            day = day,
            source = bestSource,
            fieldSources = sources,
            updatedAt = maxOf(out.updatedAt, now),
        )
    }

    fun sortedDays(days: List<WellnessDay>): List<WellnessDay> =
        days.sortedBy { it.day }

    /**
     * The HRV normal range on a day: Garmin's baseline for that night when it is known, else
     * mean ± SD of the 60 days before it, from 14 nights.
     */
    fun hrvRangeOn(days: List<WellnessDay>, day: String, windowDays: Int = 60, minPoints: Int = 14): HrvRange? {
        val from = LocalDates.addDays(day, -windowDays)
        val vals = days
            .filter { it.day >= from && it.day < day && it.hrv != null && it.hrv > 0.0 }
            .map { it.hrv!! }
        val mean = if (vals.isEmpty()) 0.0 else vals.sum() / vals.size
        val sd = if (vals.isEmpty()) 0.0 else sqrt(vals.sumOf { (it - mean) * (it - mean) } / vals.size)
        val night = days.firstOrNull { it.day == day }
        val low = pos(night?.hrvBaselineLow)
        val high = pos(night?.hrvBaselineHigh)
        if (low != null && high != null) {
            return HrvRange(low, high, jsRoundDecimals((low + high) / 2.0, 1), jsRoundDecimals((high - low) / 2.0, 1), vals.size)
        }
        if (vals.size < minPoints) return null
        return HrvRange(
            low = jsRoundDecimals(mean - sd, 0),
            high = jsRoundDecimals(mean + sd, 0),
            mean = jsRoundDecimals(mean, 1),
            sd = jsRoundDecimals(sd, 1),
            count = vals.size,
        )
    }

    /** How many days the health trend lines average over, by the days they span (Capacitor's healthSmoothDays). */
    fun smoothDays(spanDays: Int): Int = when {
        spanDays <= 31 -> 1
        spanDays <= 180 -> 7
        else -> 14
    }

    /**
     * Trailing calendar-day mean of a nightly value for each of [days]; missing nights are bridged by
     * the readings the window does hold. A window of 1 keeps the nights as they are.
     */
    fun rolling(byDay: Map<String, WellnessDay>, days: List<String>, windowDays: Int, value: (WellnessDay) -> Double?): List<Double?> =
        days.map { day ->
            if (windowDays <= 1) return@map byDay[day]?.let(value)?.let(::pos)
            val vals = (0 until windowDays).mapNotNull { back -> byDay[LocalDates.addDays(day, -back)]?.let(value)?.let(::pos) }
            if (vals.isEmpty()) null else jsRoundDecimals(vals.sum() / vals.size, 1)
        }

    fun hrvRange(days: List<WellnessDay>, today: String): HrvRange? =
        hrvRangeOn(days, today)

    fun latestNight(days: List<WellnessDay>, today: String): WellnessDay? {
        val list = sortedDays(days)
        for (i in list.lastIndex downTo 0) {
            val d = list[i]
            if (d.day > today) continue
            if (pos(d.hrv) != null || pos(d.rhr) != null || pos(d.restingHR) != null ||
                pos(d.sleepSeconds) != null || pos(d.sleep) != null || pos(d.bodyBattery) != null
            ) {
                return d
            }
        }
        return null
    }

    fun hrvState(days: List<WellnessDay>, today: String): HrvState? {
        val night = latestNight(days, today) ?: return null
        val hrv = night.hrv?.takeIf { it > 0.0 } ?: return null
        val range = hrvRangeOn(days, today) ?: return null
        val state = when {
            hrv < range.low -> "below"
            hrv > range.high -> "above"
            else -> "in"
        }
        var streak = 0
        if (state == "below") {
            var d = today
            while (true) {
                val n = days.firstOrNull { it.day == d } ?: break
                val v = n.hrv ?: break
                val r = hrvRangeOn(days, d) ?: break
                if (v < r.low) {
                    streak++
                    d = LocalDates.addDays(d, -1)
                } else {
                    break
                }
            }
        }
        return HrvState(state, hrv, range, streak)
    }

    fun restingTrend(days: List<WellnessDay>, today: String, windowDays: Int = 30, minPoints: Int = 7): RestingTrend? {
        val night = latestNight(days, today) ?: return null
        val latest = pos(night.rhr) ?: pos(night.restingHR) ?: return null
        val from = LocalDates.addDays(today, -windowDays)
        val vals = days
            .filter { it.day >= from && it.day < today }
            .mapNotNull { pos(it.rhr) ?: pos(it.restingHR) }
        if (vals.size < minPoints) return null
        val mean = vals.sum() / vals.size
        return RestingTrend(
            latest = latest,
            mean = jsRoundDecimals(mean, 1),
            diff = jsRoundDecimals(latest - mean, 1),
            count = vals.size,
        )
    }
}
