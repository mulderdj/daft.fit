package fit.daft.training.analysis

import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/analysis/intervals.js`.
 */
object Intervals {
    const val WORK: Double = 0.88
    private const val SMOOTH: Int = 30
    private const val MIN_EFFORT: Int = 30
    private const val MERGE_GAP: Int = 20
    private const val LAP_FIT: Double = 0.25
    private const val MIN_GAP_REST: Int = 10

    data class RawInterval(
        val start: Int?,
        val end: Int?,
        val kind: String,
        val target: Double? = null,
        val planned: Int? = null,
        val rep: Int? = null,
        val lap: Int? = null,
        val paused: Int? = null,
    )

    data class IntervalResult(
        val source: String,
        val intervals: List<RawInterval>,
    )

    private fun inPause(t: Int, pauses: List<PauseRange>): Boolean =
        pauses.any { t >= it.start && t < it.end }

    fun pausedIn(a: Int, b: Int, pauses: List<PauseRange>): Int {
        var total = 0
        for (p in pauses) {
            total += max(0, min(b, p.end) - max(a, p.start))
        }
        return total
    }

    private fun lapOffset(workout: SimpleWorkout?, laps: List<LapRange>, pauses: List<PauseRange>): Int? {
        val planned = workout?.intervals?.map { it.duration ?: 0.0 }.orEmpty()
        if (laps.size < 2 || planned.size < 2) return null
        var bestK: Int? = null
        var bestScore = Double.POSITIVE_INFINITY
        for (k in 0..2) {
            val n = min(laps.size - k, planned.size) - 1
            if (n < 2) continue
            val diffs = ArrayList<Double>(n)
            for (i in 0 until n) {
                val lap = laps[k + i]
                val ridden = (lap.end - lap.start - pausedIn(lap.start, lap.end, pauses)).toDouble()
                diffs.add(abs(ridden - planned[i]) / max(1.0, planned[i]))
            }
            diffs.sort()
            val score = diffs[diffs.size / 2]
            if (score < bestScore) {
                bestScore = score
                bestK = k
            }
        }
        return if (bestK != null && bestScore <= LAP_FIT) bestK else null
    }

    private fun intervalTargetWatts(iv: SimpleWorkoutInterval, ftp: Double): Double? {
        if (!(ftp > 0.0)) return null
        val steps = iv.steps
        if (steps.isEmpty()) {
            val p = iv.power ?: return null
            return p * ftp
        }
        var sum = 0.0
        var dur = 0.0
        for (st in steps) {
            val d = if (st.duration > 0.0) st.duration else continue
            val p = when {
                st.power != null && st.power.isFinite() -> st.power
                st.powerStart != null && st.powerEnd != null -> (st.powerStart + st.powerEnd) / 2.0
                else -> continue
            }
            sum += p * d
            dur += d
        }
        return if (dur > 0.0) (sum / dur) * ftp else null
    }

    fun intervalsFromSteps(
        workout: SimpleWorkout?,
        samples: List<RideSample>,
        ftp: Double = 0.0,
        pauses: List<PauseRange> = emptyList(),
        laps: List<LapRange> = emptyList(),
    ): List<RawInterval> {
        val wIntervals = workout?.intervals.orEmpty()
        if (wIntervals.isEmpty() || samples.isEmpty()) return emptyList()

        val offset = lapOffset(workout, laps, pauses)
        val out = ArrayList<RawInterval>()
        var cursor = if (offset != null) laps[offset].start else 0
        var rep = 0
        val effectiveFtp = if (ftp > 0.0) ftp else 0.0

        for ((idx, iv) in wIntervals.withIndex()) {
            val plannedDur = jsRoundInt(iv.duration ?: 0.0)
            if (plannedDur <= 0) continue

            // Target watts may be fraction of FTP (<= 3.0) or already absolute watts in synthetic workouts
            val rawTarget = intervalTargetWatts(iv, effectiveFtp)
            val isAbsolute = iv.steps.any { (it.power ?: 0.0) > 5.0 || (it.powerStart ?: 0.0) > 5.0 }
            val targetWatts = when {
                isAbsolute -> {
                    val steps = iv.steps
                    var s = 0.0; var d = 0.0
                    for (st in steps) {
                        val p = st.power ?: if (st.powerStart != null && st.powerEnd != null) (st.powerStart + st.powerEnd) / 2.0 else continue
                        s += p * st.duration; d += st.duration
                    }
                    if (d > 0.0) s / d else null
                }
                else -> rawTarget
            }
            val frac = if (targetWatts != null && effectiveFtp > 0.0) targetWatts / effectiveFtp else 0.0
            val kind = if (frac >= WORK) "work" else "rest"
            val repNum = if (kind == "work") ++rep else null

            val lapIdx = if (offset != null) offset + idx else null
            if (lapIdx != null && lapIdx < laps.size) {
                val lap = laps[lapIdx]
                val s = lap.start.coerceIn(0, samples.size)
                val e = lap.end.coerceIn(s, samples.size)
                val paused = pausedIn(s, e, pauses)
                out.add(
                    RawInterval(
                        start = s,
                        end = e,
                        kind = kind,
                        target = targetWatts?.let { jsRoundInt(it).toDouble() },
                        planned = plannedDur,
                        rep = repNum,
                        lap = lapIdx + 1,
                        paused = paused,
                    ),
                )
                cursor = e
                continue
            }

            // Walk ride timeline advancing only on unpaused seconds
            while (cursor < samples.size && inPause(cursor, pauses)) cursor++
            if (cursor >= samples.size) {
                out.add(
                    RawInterval(
                        start = null,
                        end = null,
                        kind = kind,
                        target = targetWatts?.let { jsRoundInt(it).toDouble() },
                        planned = plannedDur,
                        rep = repNum,
                    ),
                )
                continue
            }
            val start = cursor
            var ridden = 0
            while (cursor < samples.size && ridden < plannedDur) {
                if (!inPause(cursor, pauses)) ridden++
                cursor++
            }
            val end = cursor
            out.add(
                RawInterval(
                    start = start,
                    end = end,
                    kind = kind,
                    target = targetWatts?.let { jsRoundInt(it).toDouble() },
                    planned = plannedDur,
                    rep = repNum,
                    paused = pausedIn(start, end, pauses),
                ),
            )
        }
        return out
    }

    fun intervalsFromLaps(
        allLaps: List<LapRange>,
        pauses: List<PauseRange> = emptyList(),
        samples: List<RideSample> = emptyList(),
    ): List<RawInterval> {
        val laps = RunIntervals.pressedLaps(allLaps, samples)
        if (laps.size < 2) return emptyList()
        return laps.mapIndexed { i, lap ->
            val s = max(0, lap.start)
            val e = if (samples.isNotEmpty()) min(samples.size, lap.end) else lap.end
            RawInterval(
                start = s,
                end = e,
                kind = "lap",
                lap = i + 1,
                paused = pausedIn(s, e, pauses),
            )
        }
    }

    fun detectIntervals(
        samples: List<RideSample>,
        ftp: Double,
        pauses: List<PauseRange> = emptyList(),
    ): List<RawInterval> {
        if (!(ftp > 0.0) || samples.isEmpty()) return emptyList()
        val n = samples.size
        val power = DoubleArray(n) { i -> samples[i].power?.takeIf { it.isFinite() } ?: 0.0 }
        val half = SMOOTH / 2
        val threshold = ftp * WORK

        // Centred rolling mean over unpaused seconds (matches src/analysis/intervals.js)
        val smooth = DoubleArray(n)
        for (t in 0 until n) {
            if (inPause(t, pauses)) {
                smooth[t] = 0.0
                continue
            }
            val lo = max(0, t - half)
            val hi = min(n - 1, t + half)
            var sum = 0.0
            var count = 0
            for (k in lo..hi) {
                if (inPause(k, pauses)) continue
                sum += power[k]
                count++
            }
            smooth[t] = if (count > 0) sum / count else 0.0
        }

        val efforts = ArrayList<Pair<Int, Int>>()
        var s: Int? = null
        for (t in 0..n) {
            val on = t < n && !inPause(t, pauses) && smooth[t] >= threshold
            if (on && s == null) {
                s = t
            } else if (!on && s != null) {
                efforts.add(s to t)
                s = null
            }
        }
        if (efforts.isEmpty()) return emptyList()

        val merged = ArrayList<Pair<Int, Int>>()
        for (e in efforts) {
            val last = merged.lastOrNull()
            if (last != null && e.first - last.second < MERGE_GAP && Intervals.pausedIn(last.second, e.first, pauses) == 0) {
                merged[merged.lastIndex] = last.first to e.second
            } else {
                merged.add(e)
            }
        }

        return merged
            .filter { (a, b) -> b - a >= MIN_EFFORT }
            .mapIndexed { i, w ->
                RawInterval(
                    start = w.first,
                    end = w.second,
                    kind = "work",
                    rep = i + 1,
                    paused = pausedIn(w.first, w.second, pauses),
                )
            }
    }

    /** The rider's choice for one ride: how to find its intervals (`laps`, `found`, `km`, `mile`, `none`) or their own (`mine`). */
    data class IntervalChoice(val mode: String, val intervals: List<LapRange> = emptyList())

    private fun found(
        samples: List<RideSample>,
        ftp: Double,
        gap: List<Double?>?,
        pauses: List<PauseRange>,
    ): IntervalResult {
        val list = if (gap != null) {
            RunIntervals.detectRunIntervals(gap, pauses, samples.map { it.heartRate }, samples.map { it.speed })
        } else {
            detectIntervals(samples, ftp, pauses)
        }
        val source = if (list.isEmpty()) "none" else if (gap != null) "detected-pace" else "detected"
        return IntervalResult(source, withPaused(list, pauses))
    }

    private fun withPaused(list: List<RawInterval>, pauses: List<PauseRange>): List<RawInterval> = list.map { iv ->
        if (iv.start == null || iv.end == null || iv.paused != null) iv else iv.copy(paused = pausedIn(iv.start, iv.end, pauses).takeIf { it > 0 })
    }

    private fun chosenIntervals(
        choice: IntervalChoice,
        laps: List<LapRange>,
        samples: List<RideSample>,
        pauses: List<PauseRange>,
        ftp: Double,
        gap: List<Double?>?,
    ): IntervalResult? = when (choice.mode) {
        "none" -> IntervalResult("none", emptyList())
        "laps" -> {
            val all = if (laps.size >= 2) {
                laps.mapIndexed { i, l -> RawInterval(max(0, l.start), if (samples.isEmpty()) l.end else min(samples.size, l.end), "lap", lap = i + 1) }
            } else {
                emptyList()
            }
            IntervalResult(if (all.isEmpty()) "none" else "laps", withPaused(all, pauses))
        }
        "km", "mile" -> {
            val splits = distanceSplits(samples, if (choice.mode == "km") 1000.0 else 1609.34)
            IntervalResult(if (splits.isEmpty()) "none" else "splits", withPaused(splits, pauses))
        }
        "found" -> found(samples, ftp, gap, pauses)
        "mine" -> IntervalResult("mine", withPaused(markedIntervals(choice.intervals), pauses))
        else -> null
    }

    /** [gap]: a run's grade-adjusted speed per sample. [choice]: the rider's, else the workout's steps, the laps, or what the file shows. */
    fun pickIntervals(
        workout: SimpleWorkout? = null,
        laps: List<LapRange> = emptyList(),
        samples: List<RideSample> = emptyList(),
        pauses: List<PauseRange> = emptyList(),
        ftp: Double = 0.0,
        gap: List<Double?>? = null,
        choice: IntervalChoice? = null,
    ): IntervalResult {
        choice?.let { chosenIntervals(it, laps, samples, pauses, ftp, gap) }?.let { return it }
        val fromSteps = if (workout != null) intervalsFromSteps(workout, samples, ftp, pauses, laps) else emptyList()
        if (fromSteps.isNotEmpty()) return IntervalResult("workout", fromSteps)
        val fromLaps = intervalsFromLaps(laps, pauses, samples)
        if (fromLaps.isNotEmpty()) {
            // A run: a set found in the pace beats a few pressed laps around it.
            if (gap != null) {
                val fromPace = found(samples, ftp, gap, pauses)
                val reps = fromPace.intervals.count { it.kind == "work" }
                if (reps >= 3 && fromLaps.size < reps) return fromPace
            }
            return IntervalResult("laps", fromLaps)
        }
        return found(samples, ftp, gap, pauses)
    }

    /** Every [stepM] as a lap, from the distance; at least two, or none. */
    fun distanceSplits(samples: List<RideSample>, stepM: Double = 1000.0): List<RawInterval> {
        if (!(stepM > 0.0)) return emptyList()
        val out = ArrayList<RawInterval>()
        var start = 0
        var next = stepM
        samples.forEachIndexed { i, s ->
            val d = s.distance?.takeIf { it.isFinite() } ?: return@forEachIndexed
            if (d >= next) {
                out.add(RawInterval(start = start, end = i, kind = "lap", lap = out.size + 1))
                start = i
                while (d >= next) next += stepM
            }
        }
        if (samples.size - start >= 30) out.add(RawInterval(start = start, end = samples.size, kind = "lap", lap = out.size + 1))
        return if (out.size >= 2) out else emptyList()
    }

    /** The rider's own: work, numbered, with the recoveries between them. */
    fun markedIntervals(marked: List<LapRange>): List<RawInterval> {
        val list = marked.filter { it.end > it.start }.sortedBy { it.start }
        val out = ArrayList<RawInterval>()
        list.forEachIndexed { i, m ->
            out.add(RawInterval(start = m.start, end = m.end, kind = "work", rep = i + 1))
            val next = list.getOrNull(i + 1)
            // Shorter between two marked intervals is no recovery.
            if (next != null && next.start - m.end >= MIN_GAP_REST) out.add(RawInterval(start = m.end, end = next.start, kind = "rest"))
        }
        return out
    }
}
