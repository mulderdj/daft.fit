package fit.daft.training.analysis

import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/analysis/run-intervals.js`.
 */
object RunIntervals {
    val AUTO: Set<String> = setOf("time", "distance", "position_start", "position_lap", "position_waypoint", "position_marked")
    private const val SMOOTH = 30
    private const val BASE_PCT = 0.5
    private const val FASTER = 1.2
    private const val CONTRAST = 1.15
    private const val AROUND = 90
    private const val MIN_WORK = 30
    private const val MIN_REP_SPEED = 2.2
    private const val MIN_REP_MOVING = 1.8
    private const val MERGE_GAP = 15
    private const val MIN_REST = 10
    private const val MIN_REPS = 3
    private const val MIN_BLOCK = 480
    private const val REST_LIKE = 0.5
    private const val REST_MAX = 3.0
    private const val REST_MAX_S = 300
    private const val HR_RISE = 4.0
    private const val HR_AFTER = 60
    private val AUTO_LENGTHS = doubleArrayOf(1000.0, 1609.34, 5000.0, 8046.7, 10_000.0)
    private const val AUTO_NEAR = 0.03
    private const val AUTO_SHARE = 0.75
    private const val LIKE = 0.25
    private const val EASY_PCT = 0.25

    data class RepSet(
        val reps: Int,
        val distanceM: Int?,
        val durationS: Int,
        val restS: Int?,
        val avgSpeed: Double?,
        val start: Int,
        val end: Int,
    )

    private fun isAuto(lap: LapRange): Boolean = lap.trigger != null && AUTO.contains(lap.trigger)

    private fun looksAutomatic(laps: List<LapRange>, samples: List<RideSample>): Boolean {
        if (laps.size < 3 || samples.isEmpty()) return false
        val dists = ArrayList<Double>()
        for (i in 0 until laps.size - 1) {
            val l = laps[i]
            val d0 = samples.getOrNull(l.start)?.distance ?: continue
            val d1 = samples.getOrNull(min(samples.size - 1, l.end - 1))?.distance ?: continue
            if (d1 > d0) dists.add(d1 - d0)
        }
        if (dists.size < 3) return false
        return AUTO_LENGTHS.any { target ->
            val near = dists.count { abs(it - target) / target <= AUTO_NEAR }
            near.toDouble() / dists.size >= AUTO_SHARE
        }
    }

    fun pressedLaps(laps: List<LapRange>, samples: List<RideSample> = emptyList()): List<LapRange> {
        if (laps.isEmpty()) return emptyList()
        val hasTriggers = laps.any { it.trigger != null }
        if (hasTriggers) return laps.filter { !isAuto(it) }
        return if (looksAutomatic(laps, samples)) emptyList() else laps
    }

    private fun inPause(t: Int, pauses: List<PauseRange>): Boolean =
        pauses.any { t >= it.start && t < it.end }

    private fun smooth(gap: List<Double?>, pauses: List<PauseRange>): List<Double?> {
        val n = gap.size
        val half = SMOOTH / 2
        val out = MutableList<Double?>(n) { null }
        for (t in 0 until n) {
            if (inPause(t, pauses)) continue
            val lo = max(0, t - half)
            val hi = min(n - 1, t + half)
            var sum = 0.0
            var count = 0
            for (k in lo..hi) {
                val v = gap[k]
                if (v == null || !v.isFinite() || inPause(k, pauses)) continue
                sum += v
                count++
            }
            if (count >= 3) out[t] = sum / count
        }
        return out
    }

    private fun meanSpeed(xs: List<Double?>, a: Int, b: Int): Double? {
        var sum = 0.0
        var n = 0
        for (t in max(0, a) until min(xs.size, b)) {
            val v = xs[t]
            if (v != null && v.isFinite() && v > 0.0) {
                sum += v
                n++
            }
        }
        return if (n > 0) sum / n else null
    }

    private fun percentile(xs: List<Double>, p: Double): Double? {
        val s = xs.filter { it.isFinite() }.sorted()
        if (s.isEmpty()) return null
        val idx = min(s.size - 1, floor(p * s.size).toInt())
        return s[idx]
    }

    fun detectRunIntervals(
        gap: List<Double?>,
        pauses: List<PauseRange> = emptyList(),
        hr: List<Double?> = emptyList(),
        speed: List<Double?> = emptyList(),
    ): List<Intervals.RawInterval> {
        val sm = smooth(gap, pauses)
        val moving = sm.filterNotNull().filter { it > 0.5 }
        if (moving.size < 120) return emptyList()
        val line = (percentile(moving, BASE_PCT) ?: return emptyList()) * FASTER

        val efforts = ArrayList<Pair<Int, Int>>()
        var s: Int? = null
        for (t in 0..sm.size) {
            val v = if (t < sm.size) sm[t] else null
            val on = v != null && v >= line
            if (on && s == null) {
                s = t
            } else if (!on && s != null) {
                efforts.add(s to t)
                s = null
            }
        }

        val merged = ArrayList<Pair<Int, Int>>()
        for (e in efforts) {
            val last = merged.lastOrNull()
            if (last != null && e.first - last.second <= MERGE_GAP && Intervals.pausedIn(last.second, e.first, pauses) == 0) {
                merged[merged.lastIndex] = last.first to e.second
            } else {
                merged.add(e)
            }
        }

        val long = merged.filter { it.second - it.first >= MIN_WORK }

        fun around(e: Pair<Int, Int>): Double? {
            val xs = ArrayList<Double>()
            for (t in max(0, e.first - AROUND) until e.first) {
                val v = sm[t]
                if (v != null && long.none { t >= it.first && t < it.second }) xs.add(v)
            }
            for (t in e.second until min(sm.size, e.second + AROUND)) {
                val v = sm[t]
                if (v != null && long.none { t >= it.first && t < it.second }) xs.add(v)
            }
            return if (xs.size >= 20) xs.sum() / xs.size else null
        }

        val work = long.filter { e ->
            val v = meanSpeed(sm, e.first, e.second) ?: return@filter false
            val base = around(e)
            val ground = if (speed.isNotEmpty()) meanSpeed(speed, e.first, e.second) else null
            v >= MIN_REP_SPEED && (ground == null || ground >= MIN_REP_MOVING) && (base == null || v >= base * CONTRAST)
        }

        fun hrAt(t: Int, before: Boolean = true): Double? {
            val xs = ArrayList<Double>()
            val lo = if (before) t - 5 else t
            val hi = if (before) t else t + 5
            for (k in lo until hi) {
                val v = hr.getOrNull(k)
                if (v != null && v.isFinite() && v > 0.0) xs.add(v)
            }
            return if (xs.size >= 3) xs.sum() / xs.size else null
        }

        fun effort(g: List<Pair<Int, Int>>): Boolean {
            val moves = ArrayList<Double>()
            for ((i, w) in g.withIndex()) {
                val end = hrAt(w.second, before = true)
                val start = hrAt(w.first, before = false)
                val nextStart = g.getOrNull(i + 1)?.first ?: Int.MAX_VALUE
                val after = hrAt(min(nextStart, w.second + HR_AFTER), before = true)
                val rise = if (end != null && start != null) end - start else null
                val fall = if (end != null && after != null) end - after else null
                val m = when {
                    rise == null && fall == null -> null
                    else -> max(rise ?: Double.NEGATIVE_INFINITY, fall ?: Double.NEGATIVE_INFINITY)
                }
                if (m != null) moves.add(m)
            }
            if (moves.size < g.size / 2.0) return true
            return moves.sum() / moves.size >= HR_RISE
        }

        val keep = HashSet<Pair<Int, Int>>()
        var group = ArrayList<Pair<Int, Int>>()
        fun close() {
            if (group.size >= MIN_REPS && effort(group)) keep.addAll(group)
            group = ArrayList()
        }

        for (w in work) {
            val first = group.firstOrNull()
            val prev = group.lastOrNull()
            val len = w.second - w.first
            val alikeLen = first != null && abs(len - (first.second - first.first)) <= LIKE * (first.second - first.first)
            val gapSec = if (prev != null) w.first - prev.second else null
            val firstGap = if (group.size >= 2) group[1].first - group[0].second else null
            val shortRest = gapSec == null || gapSec <= max(REST_MAX * len, REST_MAX_S.toDouble())
            val alikeRest = firstGap == null || gapSec == null || abs(gapSec - firstGap) <= REST_LIKE * max(firstGap, 30)

            if (first == null || (alikeLen && shortRest && alikeRest)) {
                group.add(w)
            } else {
                close()
                group.add(w)
            }
        }
        close()

        // Also keep long tempo blocks standing on their own
        for (w in work) {
            val len = w.second - w.first
            if (len >= MIN_BLOCK && len < 0.7 * moving.size) keep.add(w)
        }

        val kept = work.filter { keep.contains(it) }
        if (kept.isEmpty()) return emptyList()

        val out = ArrayList<Intervals.RawInterval>()
        for ((i, w) in kept.withIndex()) {
            out.add(Intervals.RawInterval(start = w.first, end = w.second, kind = "work", rep = i + 1, paused = Intervals.pausedIn(w.first, w.second, pauses)))
            val next = kept.getOrNull(i + 1)
            if (next != null && next.first - w.second >= MIN_REST) {
                out.add(Intervals.RawInterval(start = w.second, end = next.first, kind = "rest", paused = Intervals.pausedIn(w.second, next.first, pauses)))
            }
        }
        return out
    }

    fun classifyLaps(intervals: List<LapRange>, gap: List<Double?>): List<Intervals.RawInterval> {
        if (intervals.isEmpty()) return emptyList()
        val speeds = intervals.map { meanSpeed(gap, it.start, it.end) }
        val valid = speeds.filterNotNull()
        val easy = percentile(valid, EASY_PCT) ?: return intervals.mapIndexed { i, l ->
            Intervals.RawInterval(l.start, l.end, "lap", lap = i + 1)
        }
        val line = easy * FASTER
        var rep = 0
        return intervals.mapIndexed { i, l ->
            val v = speeds[i]
            val kind = if (v != null && v >= line && l.end - l.start >= MIN_WORK) "work" else "rest"
            Intervals.RawInterval(
                start = l.start,
                end = l.end,
                kind = kind,
                rep = if (kind == "work") ++rep else null,
                lap = i + 1,
            )
        }
    }

    fun groupSets(intervals: List<Intervals.RawInterval>, samples: List<RideSample> = emptyList()): List<RepSet> {
        val work = intervals.filter { it.kind == "work" && it.start != null && it.end != null }
        if (work.isEmpty()) return emptyList()

        val groups = ArrayList<MutableList<Intervals.RawInterval>>()
        for (w in work) {
            val g = groups.lastOrNull()
            if (g == null) {
                groups.add(mutableListOf(w))
                continue
            }
            val first = g.first()
            val lenFirst = first.end!! - first.start!!
            val lenCur = w.end!! - w.start!!
            if (abs(lenCur - lenFirst) <= LIKE * max(1, lenFirst)) {
                g.add(w)
            } else {
                groups.add(mutableListOf(w))
            }
        }

        return groups.filter { it.size >= 2 }.map { g ->
            val durs = g.map { it.end!! - it.start!! }
            val rests = ArrayList<Int>()
            for (i in 1 until g.size) {
                val r = g[i].start!! - g[i - 1].end!!
                if (r > 0) rests.add(r)
            }
            val dists = g.mapNotNull { w ->
                val d0 = samples.getOrNull(w.start!!)?.distance
                val d1 = samples.getOrNull(min(samples.size - 1, w.end!! - 1))?.distance
                if (d0 != null && d1 != null && d1 > d0) d1 - d0 else null
            }
            val avgSpeed = g.mapNotNull { w ->
                val d0 = samples.getOrNull(w.start!!)?.distance
                val d1 = samples.getOrNull(min(samples.size - 1, w.end!! - 1))?.distance
                val dur = w.end - w.start
                if (d0 != null && d1 != null && dur > 0) (d1 - d0) / dur else null
            }.takeIf { it.isNotEmpty() }?.average()

            RepSet(
                reps = g.size,
                distanceM = dists.takeIf { it.isNotEmpty() }?.let { jsRoundInt(it.average()) },
                durationS = jsRoundInt(durs.average()),
                restS = rests.takeIf { it.isNotEmpty() }?.let { jsRoundInt(it.average()) },
                avgSpeed = avgSpeed,
                start = g.first().start!!,
                end = g.last().end!!,
            )
        }
    }
}
