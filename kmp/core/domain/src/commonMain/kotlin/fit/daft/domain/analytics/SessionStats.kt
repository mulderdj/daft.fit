package fit.daft.domain.analytics

import fit.daft.domain.text.Words
import fit.daft.domain.text.EnglishWords
import fit.daft.domain.math.jsRoundInt
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure, incremental O(1)-per-sample training analytics ported directly from
 * `src/analytics.js` (GoldenCheetah formulas).
 *
 * Feed exactly one [TelemetrySample] per second via [push]. Missing sensor
 * readings are represented as `null` (never `0` for absent HR/cadence averages).
 */
object AnalyticsConstants {
    val DEFAULT_PERCENTAGES: DoubleArray = doubleArrayOf(0.54, 0.75, 0.87, 0.94, 1.05, 1.20)
    const val DEFAULT_WPRIME: Double = 20_000.0
    const val MATCH_SMOOTHING: Int = 25
    const val MATCH_MIN_JOULES: Double = 2_000.0
    const val XPOWER_WINDOW: Int = 25
    const val NP_WINDOW: Int = 30
    const val TARGET_TOLERANCE: Double = 0.05
    const val TARGET_TOLERANCE_MIN_WATTS: Double = 5.0

    // Skiba TISS coefficients (GoldenCheetah BikeScore.cpp)
    const val ATISS_A: Double = 0.663788683661645
    const val ATISS_B: Double = -7.5095428451195
    const val ATISS_C: Double = -0.86118031563782

    const val ANTISS_A: Double = 0.238923886004611
    const val ANTISS_B: Double = -61.849
    const val ANTISS_C: Double = -1.73549567522521

    val ZONES: List<ZoneDef> = listOf(
        ZoneDef("one", "Z1", "Recovery"),
        ZoneDef("two", "Z2", "Endurance"),
        ZoneDef("three", "Z3", "Tempo"),
        ZoneDef("four", "Z4", "Sweet Spot"),
        ZoneDef("five", "Z5", "Threshold"),
        ZoneDef("six", "Z6", "VO2 Max"),
        ZoneDef("seven", "Z7", "Anaerobic"),
    )

    val WBAL_ZONES: List<WbalZoneDef> = listOf(
        WbalZoneDef("w1", "W1", "Low fatigue", 0, 25),
        WbalZoneDef("w2", "W2", "Moderate fatigue", 25, 50),
        WbalZoneDef("w3", "W3", "Heavy fatigue", 50, 75),
        WbalZoneDef("w4", "W4", "Severe fatigue", 75, 100),
    )

    val BEST_WINDOWS: List<BestWindowDef> = listOf(
        BestWindowDef(5, "5s"),
        BestWindowDef(30, "30s"),
        BestWindowDef(60, "1min"),
        BestWindowDef(300, "5min"),
        BestWindowDef(600, "10min"),
        BestWindowDef(1200, "20min"),
        BestWindowDef(3600, "60min"),
    )

    fun zoneIndex(power: Double, ftp: Double, percentages: DoubleArray = DEFAULT_PERCENTAGES): Int {
        if (!(ftp > 0.0)) return 0
        for (i in percentages.indices) {
            if (power < ftp * percentages[i]) return i
        }
        return percentages.size
    }
}

data class ZoneDef(val key: String, val short: String, val name: String)
data class WbalZoneDef(val key: String, val short: String, val name: String, val lo: Int, val hi: Int)
data class BestWindowDef(val seconds: Int, val label: String)

data class TelemetrySample(
    val power: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speed: Double? = null,
    val speedTarget: Double? = null,
    val target: Double? = null,
    val interval: Int? = null,
)

data class MatchRecord(val start: Int, val stop: Int, val cost: Double)

data class ZoneSummary(
    val key: String,
    val short: String,
    val name: String,
    val seconds: Int,
    val fraction: Double,
)

data class WbalZoneSummary(
    val key: String,
    val short: String,
    val name: String,
    val lo: Int,
    val hi: Int,
    val seconds: Int,
    val fraction: Double,
)

data class BestEffortSummary(
    val seconds: Int,
    val label: String,
    val watts: Double,
    val wkg: Double,
    val available: Boolean,
)

data class IntervalStatsSummary(
    val id: Int?,
    val seconds: Int,
    val avgPower: Double,
    val avgHR: Double,
    val avgCadence: Double,
    val avgTarget: Double,
    val adherence: Double?,
)

enum class CueLevel { GOOD, INFO, WARN }

data class PacingCue(val level: CueLevel, val code: String, val text: String)

data class SessionSummary(
    val seconds: Int,
    val ftp: Double,
    val weight: Double,
    val avgPower: Double,
    val maxPower: Double,
    val np: Double,
    val intensity: Double,
    val tss: Double,
    val vi: Double,
    val kj: Double,
    val wkg: Double,
    val npWkg: Double,
    val avgHR: Double,
    val maxHR: Double,
    val ef: Double,
    val decoupling: Double?,
    val avgCadence: Double,
    val xpower: Double,
    val ri: Double,
    val bikescore: Double,
    val skibaVI: Double,
    val aTISS: Double,
    val anTISS: Double,
    val aerobicity: Double?,
    val wprime: Double,
    val wbal: Double,
    val wbalPct: Double,
    val wbalMin: Double,
    val wExpendedMax: Double,
    val aboveCPkj: Double,
    val matches: Int,
    val inMatch: Boolean,
    val timeToEmpty: Double?,
    val wbalZones: List<WbalZoneSummary>,
    val zones: List<ZoneSummary>,
    val best: List<BestEffortSummary>,
    val adherence: Double?,
    val interval: IntervalStatsSummary,
)

private class RollingMax(val seconds: Int) {
    var sum: Double = 0.0
        private set
    var best: Double = 0.0
        private set

    fun reset() {
        sum = 0.0
        best = 0.0
    }

    fun push(series: List<Double>, index: Int) {
        sum += series[index]
        if (index >= seconds) sum -= series[index - seconds]
        if (index + 1 >= seconds) {
            val avg = sum / seconds
            if (avg > best) best = avg
        }
    }
}

private class MutableIntervalStats(var id: Int?) {
    var count: Int = 0
    var sumPower: Double = 0.0
    var sumHR: Double = 0.0
    var countHR: Int = 0
    var sumCadence: Double = 0.0
    var countCadence: Int = 0
    var sumTarget: Double = 0.0
    var targetSeconds: Int = 0
    var onTargetSeconds: Int = 0
}

class SessionStats(
    ftp: Double = 200.0,
    weight: Double = 75.0,
    val percentages: DoubleArray = AnalyticsConstants.DEFAULT_PERCENTAGES,
    wprime: Double = AnalyticsConstants.DEFAULT_WPRIME,
    cp: Double? = null,
) {
    var ftp: Double = ftp
        private set
    var weight: Double = weight
        private set
    var wprime: Double = if (wprime > 0.0) wprime else AnalyticsConstants.DEFAULT_WPRIME
        private set
    var cp: Double? = if (cp != null && cp > 0.0) cp else null
        private set

    private val _power = ArrayList<Double>()
    private val _hr = ArrayList<Double>()
    private val _cadence = ArrayList<Double>()
    private val _target = ArrayList<Double>()
    private val _speed = ArrayList<Double>()
    private val _speedTarget = ArrayList<Double>()
    private val _wbalSeries = ArrayList<Double>()

    val powerSeries: List<Double> get() = _power
    val hrSeries: List<Double> get() = _hr
    val cadenceSeries: List<Double> get() = _cadence
    val targetSeries: List<Double> get() = _target
    val wbalSeries: List<Double> get() = _wbalSeries

    var count: Int = 0
        private set
    private var sumPower: Double = 0.0
    private var maxPower: Double = 0.0
    private var sumHR: Double = 0.0
    private var countHR: Int = 0
    private var maxHR: Double = 0.0
    private var sumCadence: Double = 0.0
    private var countCadence: Int = 0

    private var rollSum: Double = 0.0
    private var np4Sum: Double = 0.0
    private var npCount: Int = 0

    private val prefixPowerWithHR = ArrayList<Double>()
    private val prefixHR = ArrayList<Double>()
    private val prefixCountHR = ArrayList<Int>()

    private var zoneSeconds = IntArray(AnalyticsConstants.ZONES.size)
    private var bestTrackers = AnalyticsConstants.BEST_WINDOWS.map { RollingMax(it.seconds) }

    var wbal: Double = this.wprime
        private set
    var wbalMin: Double = this.wprime
        private set
    private var wbalZoneSeconds = IntArray(AnalyticsConstants.WBAL_ZONES.size)
    private var aboveCPWork: Double = 0.0

    private var matchSmoothSum: Double = 0.0
    var inMatch: Boolean = false
        private set
    var matchStartW: Double = 0.0
        private set
    var matchMinW: Double = 0.0
        private set
    var matchStart: Int = 0
        private set
    private val _matches = ArrayList<MatchRecord>()
    val matches: List<MatchRecord> get() = _matches

    private var xWeighted: Double = 0.0
    private var x4Sum: Double = 0.0
    private var aTISS: Double = 0.0
    private var anTISS: Double = 0.0

    private var targetSeconds: Int = 0
    private var onTargetSeconds: Int = 0

    private var interval = MutableIntervalStats(null)

    init {
        reset()
    }

    fun reset() {
        _power.clear()
        _hr.clear()
        _cadence.clear()
        _target.clear()
        _speed.clear()
        _speedTarget.clear()
        _wbalSeries.clear()

        count = 0
        sumPower = 0.0
        maxPower = 0.0
        sumHR = 0.0
        countHR = 0
        maxHR = 0.0
        sumCadence = 0.0
        countCadence = 0

        rollSum = 0.0
        np4Sum = 0.0
        npCount = 0

        prefixPowerWithHR.clear(); prefixPowerWithHR.add(0.0)
        prefixHR.clear(); prefixHR.add(0.0)
        prefixCountHR.clear(); prefixCountHR.add(0)

        zoneSeconds = IntArray(AnalyticsConstants.ZONES.size)
        bestTrackers = AnalyticsConstants.BEST_WINDOWS.map { RollingMax(it.seconds) }

        wbal = wprime
        wbalMin = wprime
        wbalZoneSeconds = IntArray(AnalyticsConstants.WBAL_ZONES.size)
        aboveCPWork = 0.0

        matchSmoothSum = 0.0
        inMatch = false
        matchStartW = 0.0
        matchMinW = 0.0
        matchStart = 0
        _matches.clear()

        xWeighted = 0.0
        x4Sum = 0.0
        aTISS = 0.0
        anTISS = 0.0

        targetSeconds = 0
        onTargetSeconds = 0
        interval = MutableIntervalStats(null)
    }

    fun rebuildFrom(samples: Iterable<TelemetrySample>): SessionSummary {
        reset()
        for (sample in samples) push(sample)
        return summary()
    }

    fun setFtp(nextFtp: Double) {
        if (nextFtp > 0.0) ftp = nextFtp
    }

    fun setCp(nextCp: Double?) {
        cp = if (nextCp != null && nextCp > 0.0) nextCp else null
    }

    fun setWeight(nextWeight: Double) {
        if (nextWeight > 0.0) weight = nextWeight
    }

    /** Changing W' rescales current balance & recorded matches proportionally. */
    fun setWprime(nextWprime: Double) {
        if (!(nextWprime > 0.0) || nextWprime == wprime) return
        val k = nextWprime / wprime
        wbal *= k
        wbalMin *= k
        matchStartW *= k
        matchMinW *= k
        for (i in _matches.indices) {
            val m = _matches[i]
            _matches[i] = m.copy(cost = m.cost * k)
        }
        for (i in _wbalSeries.indices) {
            _wbalSeries[i] = _wbalSeries[i] * k
        }
        wprime = nextWprime
    }

    private fun wbalCp(): Double = cp?.takeIf { it > 0.0 } ?: ftp

    fun push(sample: TelemetrySample) {
        val power = sample.power?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val hr = sample.heartRate?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val cadence = sample.cadence?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val speed = sample.speed?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val speedTarget = sample.speedTarget?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val target = sample.target?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0

        if (sample.interval != interval.id) {
            interval = MutableIntervalStats(sample.interval)
        }

        val i = count
        _power.add(power)
        _hr.add(hr)
        _cadence.add(cadence)
        _target.add(target)
        _speed.add(speed)
        _speedTarget.add(speedTarget)
        count += 1

        sumPower += power
        if (power > maxPower) maxPower = power

        // Normalized Power: 30 s rolling average raised to the 4th power
        rollSum += power
        if (i >= AnalyticsConstants.NP_WINDOW) rollSum -= _power[i - AnalyticsConstants.NP_WINDOW]
        if (i + 1 >= AnalyticsConstants.NP_WINDOW) {
            np4Sum += (rollSum / AnalyticsConstants.NP_WINDOW).pow(4)
            npCount += 1
        }

        // Peak power rolling windows
        for (tracker in bestTrackers) tracker.push(_power, i)

        // Heart rate & decoupling prefix sums (only samples with hr > 0)
        if (hr > 0.0) {
            sumHR += hr
            countHR += 1
            if (hr > maxHR) maxHR = hr
        }
        prefixPowerWithHR.add(prefixPowerWithHR[i] + if (hr > 0.0) power else 0.0)
        prefixHR.add(prefixHR[i] + hr)
        prefixCountHR.add(prefixCountHR[i] + if (hr > 0.0) 1 else 0)

        // Cadence (coasting excluded)
        if (cadence > 0.0) {
            sumCadence += cadence
            countCadence += 1
        }

        // W'bal differential model (Skiba 2015 / Froncioni-Clarke)
        val curCp = wbalCp()
        val w0 = wprime
        if (power < curCp) {
            wbal += (curCp - power) * min(1.0, (w0 - wbal) / w0)
        } else {
            wbal -= (power - curCp)
            aboveCPWork += power - curCp
        }
        _wbalSeries.add(wbal)
        if (wbal < wbalMin) wbalMin = wbal
        val used = min(99.999, max(0.0, (1.0 - wbal / w0) * 100.0))
        wbalZoneSeconds[floor(used / 25.0).toInt()] += 1

        // Matches: start when raw or 25s-smoothed >= CP, end when both < CP
        matchSmoothSum += power
        if (i >= AnalyticsConstants.MATCH_SMOOTHING) {
            matchSmoothSum -= _power[i - AnalyticsConstants.MATCH_SMOOTHING]
        }
        val smooth = matchSmoothSum / min(i + 1, AnalyticsConstants.MATCH_SMOOTHING)
        if (!inMatch && (power >= curCp || smooth >= curCp)) {
            inMatch = true
            matchStartW = if (i > 0) _wbalSeries[i - 1] else w0
            matchMinW = wbal
            matchStart = i
        } else if (inMatch) {
            if (wbal < matchMinW) matchMinW = wbal
            if (power < curCp && smooth < curCp) {
                inMatch = false
                val cost = matchStartW - matchMinW
                if (cost >= AnalyticsConstants.MATCH_MIN_JOULES) {
                    _matches.add(MatchRecord(matchStart, i, cost))
                }
            }
        }

        // Skiba xPower: 25 s EWMA, 4th-power mean
        xWeighted = xWeighted * (AnalyticsConstants.XPOWER_WINDOW.toDouble() / (AnalyticsConstants.XPOWER_WINDOW + 1)) +
            power * (1.0 / (AnalyticsConstants.XPOWER_WINDOW + 1))
        x4Sum += xWeighted.pow(4)

        // Skiba aerobic / anaerobic TISS
        if (ftp > 0.0 && power > 0.0) {
            val f = power / ftp
            aTISS += AnalyticsConstants.ATISS_A * exp(AnalyticsConstants.ATISS_B * exp(AnalyticsConstants.ATISS_C * f))
            anTISS += AnalyticsConstants.ANTISS_A * exp(AnalyticsConstants.ANTISS_B * exp(AnalyticsConstants.ANTISS_C * f))
        }

        // Zones (coasting counts as Z1)
        zoneSeconds[AnalyticsConstants.zoneIndex(power, ftp, percentages)] += 1

        // Target adherence
        val onTarget = target > 0.0 &&
            abs(power - target) <= max(target * AnalyticsConstants.TARGET_TOLERANCE, AnalyticsConstants.TARGET_TOLERANCE_MIN_WATTS)
        if (target > 0.0) {
            targetSeconds += 1
            if (onTarget) onTargetSeconds += 1
        }

        // Current interval stats
        val iv = interval
        iv.count += 1
        iv.sumPower += power
        if (hr > 0.0) { iv.sumHR += hr; iv.countHR += 1 }
        if (cadence > 0.0) { iv.sumCadence += cadence; iv.countCadence += 1 }
        if (target > 0.0) {
            iv.sumTarget += target
            iv.targetSeconds += 1
            if (onTarget) iv.onTargetSeconds += 1
        }
    }

    fun recentPower(n: Int): Double {
        val len = min(n, count)
        if (len <= 0) return 0.0
        var s = 0.0
        for (i in (count - len) until count) s += _power[i]
        return s / len
    }

    fun recentCadence(n: Int): Double {
        val len = min(n, count)
        var s = 0.0
        var c = 0
        for (i in (count - len) until count) {
            if (_cadence[i] > 0.0) {
                s += _cadence[i]
                c += 1
            }
        }
        return if (c > 0) s / c else 0.0
    }

    fun xpower(): Double = if (count == 0) 0.0 else (x4Sum / count).pow(0.25)

    fun np(): Double = if (npCount == 0) 0.0 else (np4Sum / npCount).pow(0.25)

    fun timeToEmpty(): Double? {
        val p = recentPower(10)
        val curCp = wbalCp()
        if (p <= curCp || wbal <= 0.0) return null
        return wbal / (p - curCp)
    }

    fun decoupling(): Double? {
        val n = count
        if (n < 600) return null
        val half = n / 2
        fun ef(a: Int, b: Int): Double? {
            val c = prefixCountHR[b] - prefixCountHR[a]
            if (c < 60) return null
            val p = (prefixPowerWithHR[b] - prefixPowerWithHR[a]) / c
            val h = (prefixHR[b] - prefixHR[a]) / c
            return if (h > 0.0) p / h else null
        }
        val ef1 = ef(0, half) ?: return null
        val ef2 = ef(half, n) ?: return null
        if (ef1 == 0.0 || ef2 == 0.0) return null
        return (ef1 - ef2) / ef1 * 100.0
    }

    fun summary(): SessionSummary {
        val n = count
        val avgPower = if (n > 0) sumPower / n else 0.0
        val npVal = np()
        val intensity = if (ftp > 0.0) npVal / ftp else 0.0
        val tss = if (ftp > 0.0) (n * npVal * intensity) / (ftp * 3600.0) * 100.0 else 0.0
        val avgHR = if (countHR > 0) sumHR / countHR else 0.0
        val xp = xpower()
        val ri = if (ftp > 0.0) xp / ftp else 0.0
        val w0 = wprime
        val matchesNow = _matches.size +
            if (inMatch && matchStartW - matchMinW >= AnalyticsConstants.MATCH_MIN_JOULES) 1 else 0
        val iv = interval

        return SessionSummary(
            seconds = n,
            ftp = ftp,
            weight = weight,
            avgPower = avgPower,
            maxPower = maxPower,
            np = npVal,
            intensity = intensity,
            tss = tss,
            vi = if (avgPower > 0.0 && npVal > 0.0) npVal / avgPower else 0.0,
            kj = sumPower / 1000.0,
            wkg = if (weight > 0.0) avgPower / weight else 0.0,
            npWkg = if (weight > 0.0) npVal / weight else 0.0,
            avgHR = avgHR,
            maxHR = maxHR,
            ef = if (avgHR > 0.0) npVal / avgHR else 0.0,
            decoupling = decoupling(),
            avgCadence = if (countCadence > 0) sumCadence / countCadence else 0.0,
            xpower = xp,
            ri = ri,
            bikescore = if (ftp > 0.0) (n * xp * ri) / (ftp * 3600.0) * 100.0 else 0.0,
            skibaVI = if (avgPower > 0.0 && xp > 0.0) xp / avgPower else 0.0,
            aTISS = aTISS,
            anTISS = anTISS,
            aerobicity = if (aTISS + anTISS > 0.0) aTISS / (aTISS + anTISS) else null,
            wprime = w0,
            wbal = wbal,
            wbalPct = if (w0 > 0.0) wbal / w0 else 1.0,
            wbalMin = wbalMin,
            wExpendedMax = max(0.0, w0 - wbalMin),
            aboveCPkj = aboveCPWork / 1000.0,
            matches = matchesNow,
            inMatch = inMatch,
            timeToEmpty = timeToEmpty(),
            wbalZones = AnalyticsConstants.WBAL_ZONES.mapIndexed { idx, z ->
                WbalZoneSummary(
                    key = z.key,
                    short = z.short,
                    name = z.name,
                    lo = z.lo,
                    hi = z.hi,
                    seconds = wbalZoneSeconds[idx],
                    fraction = if (n > 0) wbalZoneSeconds[idx].toDouble() / n else 0.0,
                )
            },
            zones = AnalyticsConstants.ZONES.mapIndexed { idx, z ->
                ZoneSummary(
                    key = z.key,
                    short = z.short,
                    name = z.name,
                    seconds = zoneSeconds[idx],
                    fraction = if (n > 0) zoneSeconds[idx].toDouble() / n else 0.0,
                )
            },
            best = AnalyticsConstants.BEST_WINDOWS.mapIndexed { idx, w ->
                BestEffortSummary(
                    seconds = w.seconds,
                    label = w.label,
                    watts = bestTrackers[idx].best,
                    wkg = if (weight > 0.0) bestTrackers[idx].best / weight else 0.0,
                    available = n >= w.seconds,
                )
            },
            adherence = if (targetSeconds > 0) onTargetSeconds.toDouble() / targetSeconds else null,
            interval = IntervalStatsSummary(
                id = iv.id,
                seconds = iv.count,
                avgPower = if (iv.count > 0) iv.sumPower / iv.count else 0.0,
                avgHR = if (iv.countHR > 0) iv.sumHR / iv.countHR else 0.0,
                avgCadence = if (iv.countCadence > 0) iv.sumCadence / iv.countCadence else 0.0,
                avgTarget = if (iv.targetSeconds > 0) iv.sumTarget / iv.targetSeconds else 0.0,
                adherence = if (iv.targetSeconds > 0) iv.onTargetSeconds.toDouble() / iv.targetSeconds else null,
            ),
        )
    }

    fun cues(target: Double = 0.0, say: Words = EnglishWords): List<PacingCue> {
        val out = ArrayList<PacingCue>()
        val n = count
        if (n < 10) return out

        if (target > 0.0) {
            val p10 = recentPower(10)
            val diff = p10 - target
            val tol = max(target * 0.08, 10.0)
            when {
                diff > tol -> out.add(PacingCue(CueLevel.WARN, "above", say("cue.above", mapOf("w" to jsRoundInt(diff)))))
                diff < -tol -> out.add(PacingCue(CueLevel.WARN, "below", say("cue.below", mapOf("w" to jsRoundInt(-diff)))))
                else -> out.add(PacingCue(CueLevel.GOOD, "on", say("cue.on", emptyMap())))
            }
        }

        val w0 = wprime
        if (wbalMin < -w0 * 0.05) {
            val what = if (cp != null && cp!! > 0.0) "CP" else "FTP"
            out.add(PacingCue(CueLevel.INFO, "wNegative", say("cue.wNegative", mapOf("what" to what))))
        }
        val tte = timeToEmpty()
        if (tte != null && tte < 600.0) {
            val m = floor(tte / 60.0).toInt()
            val sec = floor(tte % 60.0).toInt()
            val formatted = "$m:${sec.toString().padStart(2, '0')}"
            out.add(
                PacingCue(
                    level = if (tte < 60.0) CueLevel.WARN else CueLevel.INFO,
                    code = "wEmpty",
                    text = say("cue.wEmpty", mapOf("time" to formatted)),
                ),
            )
        } else if (wbal < w0 * 0.25 && recentPower(10) < wbalCp()) {
            val pct = jsRoundInt(wbal / w0 * 100.0)
            out.add(PacingCue(CueLevel.INFO, "wRecover", say("cue.wRecover", mapOf("pct" to pct))))
        }

        val cad30 = recentCadence(30)
        if (cad30 > 0.0 && cad30 < 75.0 && recentPower(30) > ftp * 0.75) {
            out.add(PacingCue(CueLevel.INFO, "cadence", say("cue.cadence", mapOf("n" to jsRoundInt(cad30)))))
        }

        val dec = decoupling()
        if (dec != null && n >= 1200 && dec > 5.0) {
            val tenths = jsRoundInt(dec * 10.0)
            val pct = "${tenths / 10}.${abs(tenths % 10)}"
            out.add(PacingCue(CueLevel.WARN, "drift", say("cue.drift", mapOf("pct" to pct))))
        }
        return out
    }
}
