package fit.daft.protocol.grading

import fit.daft.protocol.Challenges
import fit.daft.protocol.LatLon
import fit.daft.protocol.SharePrivacy
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure GPS segment matching and Douglas-Peucker simplification.
 * Ported from `src/daft-backend/segment-matcher.js`.
 */
data class TrackSample(
    val t: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

data class SegmentPass(
    val elapsedS: Double,
    val startOffsetS: Double,
    val finishOffsetS: Double,
    val coveragePct: Int,
)

data class SegmentMetadata(
    val points: List<LatLon>,
    val polyline: String,
    val inline: Boolean,
    val assetBytes: ByteArray?,
    val lengthM: Int,
    val startBearingDeg: Int,
    val finishBearingDeg: Int,
    val gateM: Int,
    val corridorM: Int,
    val minCoveragePct: Int,
)

data class SegmentInput(
    val points: List<LatLon>? = null,
    val polyline: String? = null,
    val startBearingDeg: Int? = null,
    val finishBearingDeg: Int? = null,
    val gateM: Int = 25,
    val corridorM: Int = 40,
    val minCoveragePct: Int = 90,
)

data class SegmentMatchResult(
    val matched: Boolean,
    val best: SegmentPass?,
    val passes: List<SegmentPass>,
    val reason: String?,
    val coveragePct: Int? = null,
    val leftAtM: Int? = null,
)

object SegmentMatcher {
    private const val EARTH_R = 6371008.8
    private const val RAD = PI / 180.0
    private const val REF_STEP_M = 10.0
    private const val TRACK_STEP_M = 5.0
    private const val EDGE_EXTRAPOLATE_MAX_S = 5.0
    private const val GAP_FILL_MAX_M = 200.0
    private const val GAP_FILL_MAX_S = 20.0
    private const val GAP_FILL_MAX_MPS = 25.0

    private fun round1(x: Double): Double = SharePrivacy.jsRound(x * 10.0) / 10.0

    fun haversineM(a: LatLon, b: LatLon): Double {
        val dLat = (b.lat - a.lat) * RAD
        val dLon = (b.lon - a.lon) * RAD
        val s1 = sin(dLat / 2.0)
        val s2 = sin(dLon / 2.0)
        val s = s1 * s1 + cos(a.lat * RAD) * cos(b.lat * RAD) * s2 * s2
        return 2.0 * EARTH_R * asin(min(1.0, sqrt(s)))
    }

    fun polylineLengthM(points: List<LatLon>): Int {
        var sum = 0.0
        for (i in 1 until points.size) sum += haversineM(points[i - 1], points[i])
        return SharePrivacy.jsRound(sum).toInt()
    }

    fun simplifyTrack(points: List<LatLon>, toleranceM: Double = 2.5): List<LatLon> {
        if (points.size <= 2) return points.toList()
        val mid = points[points.size / 2]
        val cos0 = cos(mid.lat * RAD)
        val xs = DoubleArray(points.size) { (points[it].lon - mid.lon) * RAD * EARTH_R * cos0 }
        val ys = DoubleArray(points.size) { (points[it].lat - mid.lat) * RAD * EARTH_R }
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.size - 1)
        val tol2 = toleranceM * toleranceM
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a <= 1) continue
            val ax = xs[a]; val ay = ys[a]
            val dx = xs[b] - ax; val dy = ys[b] - ay
            val len2 = dx * dx + dy * dy
            var bestD2 = -1.0
            var bestIdx = -1
            for (i in a + 1 until b) {
                val px = xs[i] - ax; val py = ys[i] - ay
                val u = if (len2 > 0.0) ((px * dx + py * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val ex = px - u * dx; val ey = py - u * dy
                val d2 = ex * ex + ey * ey
                if (d2 > bestD2) { bestD2 = d2; bestIdx = i }
            }
            if (bestD2 > tol2 && bestIdx > a) {
                keep[bestIdx] = true
                stack.addLast(a to bestIdx)
                stack.addLast(bestIdx to b)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    fun segmentFromTrack(
        rawPoints: List<LatLon>,
        gateM: Int = 25,
        corridorM: Int = 40,
        minCoveragePct: Int = 90,
    ): SegmentMetadata {
        val valid = rawPoints.filter { p ->
            p.lat.isFinite() && p.lon.isFinite() && kotlin.math.abs(p.lat) <= 90.0 && kotlin.math.abs(p.lon) <= 180.0 && !(p.lat == 0.0 && p.lon == 0.0)
        }
        require(valid.size >= 2) { "Segment needs at least 2 GPS points" }
        val lengthM = polylineLengthM(valid)
        require(lengthM >= 50) { "Segment must be at least 50 m long" }

        var secondIdx = 1
        while (secondIdx < valid.size - 1 && haversineM(valid[0], valid[secondIdx]) < 15.0) secondIdx++
        var preLastIdx = valid.size - 2
        while (preLastIdx > 0 && haversineM(valid[preLastIdx], valid[valid.size - 1]) < 15.0) preLastIdx--

        val startBearingDeg = Challenges.bearingDeg(valid[0], valid[secondIdx])
        val finishBearingDeg = Challenges.bearingDeg(valid[preLastIdx], valid[valid.size - 1])

        var simplified = simplifyTrack(valid, 2.5)
        var polyline = Challenges.encodePolyline(simplified)
        if (polyline.encodeToByteArray().size > Challenges.INLINE_ASSET_MAX_BYTES) {
            simplified = simplifyTrack(valid, 6.0)
            polyline = Challenges.encodePolyline(simplified)
        }
        val utf8 = polyline.encodeToByteArray()
        val inline = utf8.size <= Challenges.INLINE_ASSET_MAX_BYTES
        return SegmentMetadata(
            points = simplified,
            polyline = polyline,
            inline = inline,
            assetBytes = if (inline) null else utf8,
            lengthM = lengthM,
            startBearingDeg = startBearingDeg,
            finishBearingDeg = finishBearingDeg,
            gateM = gateM,
            corridorM = corridorM,
            minCoveragePct = minCoveragePct,
        )
    }

    private data class EnuRef(val x: Double, val y: Double, val s: Double)
    private data class EnuPt(val x: Double, val y: Double, val t: Double)
    private data class Crossing(val t: Double, val alpha: Double, val x: Double, val y: Double)

    private fun resampleEnu(pts: List<Pair<Double, Double>>): Pair<List<EnuRef>, Double> {
        val out = ArrayList<EnuRef>()
        out.add(EnuRef(pts[0].first, pts[0].second, 0.0))
        var total = 0.0
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val segLen = hypot(b.first - a.first, b.second - a.second)
            if (segLen <= 0.0) continue
            val steps = maxOf(1, ceil(segLen / REF_STEP_M).toInt())
            for (k in 1..steps) {
                val f = k.toDouble() / steps
                out.add(EnuRef(a.first + f * (b.first - a.first), a.second + f * (b.second - a.second), total + f * segLen))
            }
            total += segLen
        }
        return out to total
    }

    private fun gateCrossing(
        a: EnuPt,
        b: EnuPt,
        gate: EnuRef,
        ux: Double,
        uy: Double,
        gateM: Double,
        edgeMode: String,
    ): Crossing? {
        val moveDot = (b.x - a.x) * ux + (b.y - a.y) * uy
        if (moveDot <= 0.0) return null
        val pA = (a.x - gate.x) * ux + (a.y - gate.y) * uy
        val pB = (b.x - gate.x) * ux + (b.y - gate.y) * uy
        if (pA <= 0.0 && pB >= 0.0 && pB > pA) {
            val alpha = (-pA / (pB - pA)).coerceIn(0.0, 1.0)
            val cx = a.x + alpha * (b.x - a.x)
            val cy = a.y + alpha * (b.y - a.y)
            if (hypot(cx - gate.x, cy - gate.y) <= gateM) {
                return Crossing(a.t + alpha * (b.t - a.t), alpha, cx, cy)
            }
        }
        val dt = b.t - a.t
        val v = if (dt > 0.0) moveDot / dt else 0.0
        if (edgeMode == "start-edge" && pA > 0.0 && pA <= gateM * 0.6 && hypot(a.x - gate.x, a.y - gate.y) <= gateM && v >= 0.5) {
            val backS = min(EDGE_EXTRAPOLATE_MAX_S, pA / v)
            return Crossing(a.t - backS, 0.0, a.x, a.y)
        }
        if (edgeMode == "finish-edge" && pB < 0.0 && pB >= -gateM * 0.6 && hypot(b.x - gate.x, b.y - gate.y) <= gateM && v >= 0.5) {
            val fwdS = min(EDGE_EXTRAPOLATE_MAX_S, -pB / v)
            return Crossing(b.t + fwdS, 1.0, b.x, b.y)
        }
        return null
    }

    private fun firstOut(covered: BooleanArray): Int? {
        val idx = covered.indexOfFirst { !it }
        return if (idx < 0) null else idx * REF_STEP_M.toInt()
    }

    fun matchSegment(segment: SegmentInput, samples: List<TrackSample>): SegmentMatchResult {
        val segPts = segment.points ?: segment.polyline?.let {
            try { Challenges.decodePolyline(it) } catch (_: Throwable) { null }
        }
        if (segPts == null || segPts.size < 2) {
            return SegmentMatchResult(false, null, emptyList(), "bad-segment")
        }
        data class Fix(val lat: Double, val lon: Double, val t: Double)
        val fixes = ArrayList<Fix>()
        for (i in samples.indices) {
            val s = samples[i]
            val lat = s.lat; val lon = s.lon
            if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite() || (lat == 0.0 && lon == 0.0)) continue
            val t = if (s.t != null && s.t.isFinite()) s.t else i.toDouble()
            fixes.add(Fix(lat, lon, t))
        }
        if (fixes.size < 2) return SegmentMatchResult(false, null, emptyList(), "no-gps")

        val gateM = segment.gateM.toDouble()
        val corridorM = segment.corridorM.toDouble()
        val minCoveragePct = segment.minCoveragePct

        val mid = segPts[segPts.size / 2]
        val cos0 = cos(mid.lat * RAD)
        fun toXY(p: LatLon): Pair<Double, Double> =
            ((p.lon - mid.lon) * RAD * EARTH_R * cos0) to ((p.lat - mid.lat) * RAD * EARTH_R)

        val (ref, totalLen) = resampleEnu(segPts.map(::toXY))
        if (ref.size < 2 || totalLen < 20.0) return SegmentMatchResult(false, null, emptyList(), "bad-segment")

        val startDeg = segment.startBearingDeg ?: Challenges.bearingDeg(segPts[0], segPts[1])
        val finishDeg = segment.finishBearingDeg ?: Challenges.bearingDeg(segPts[segPts.size - 2], segPts[segPts.size - 1])
        val uStartX = sin(startDeg * RAD); val uStartY = cos(startDeg * RAD)
        val uFinishX = sin(finishDeg * RAD); val uFinishY = cos(finishDeg * RAD)
        val startGate = ref.first()
        val finishGate = ref.last()

        val trackXY = fixes.map { f -> val (x, y) = toXY(LatLon(f.lat, f.lon)); EnuPt(x, y, f.t) }
        val corridor2 = corridorM * corridorM
        val maxJumpSteps = maxOf(
            ceil((corridorM * 2.5) / REF_STEP_M).toInt(),
            ceil(min(200.0, totalLen * 0.14) / REF_STEP_M).toInt(),
        )
        val finishReadyIdx = maxOf(0, ref.size - 1 - maxJumpSteps)

        val passes = ArrayList<SegmentPass>()
        var sawStart = false
        var bestCoverageFailed = 0
        var leftAtM: Int? = null

        var k = 0
        while (k < trackXY.size - 1) {
            val startHit = gateCrossing(trackXY[k], trackXY[k + 1], startGate, uStartX, uStartY, gateM, if (k == 0) "start-edge" else "normal")
            if (startHit == null) { k++; continue }
            sawStart = true

            val covered = BooleanArray(ref.size)
            covered[0] = true
            var cursor = 0
            var completedThisPass = false
            var lastInT = startHit.t
            var riddenSince = 0.0
            var prevX = startHit.x
            var prevY = startHit.y

            fun stepPoint(px: Double, py: Double, t: Double) {
                riddenSince += hypot(px - prevX, py - prevY)
                prevX = px; prevY = py
                val hi = minOf(ref.size - 1, cursor + maxJumpSteps)
                val lo = maxOf(0, cursor - 3)
                fun d2(r: Int): Double {
                    val dx = px - ref[r].x; val dy = py - ref[r].y
                    return dx * dx + dy * dy
                }
                var hitMax = -1
                var nearest = Double.POSITIVE_INFINITY
                for (r in lo..hi) {
                    val d = d2(r)
                    if (d <= corridor2 && d < nearest) { nearest = d; hitMax = r }
                }
                if (hitMax >= 0) {
                    var r = hitMax
                    while (r >= lo && d2(r) <= corridor2) { covered[r] = true; r-- }
                    r = hitMax + 1
                    while (r <= hi && d2(r) <= corridor2) { covered[r] = true; r++ }
                } else {
                    val far = minOf(ref.size - 1, hi + ceil((riddenSince * 1.25) / REF_STEP_M).toInt())
                    for (r in hi + 1..far) {
                        if (d2(r) <= corridor2) { covered[r] = true; hitMax = r; break }
                    }
                }
                if (hitMax < 0) return
                if (hitMax > cursor + 1) {
                    val alongM = (hitMax - cursor) * REF_STEP_M
                    val dt = maxOf(1.0, t - lastInT)
                    if (alongM <= GAP_FILL_MAX_M && dt <= GAP_FILL_MAX_S && alongM / dt <= GAP_FILL_MAX_MPS) {
                        for (r in cursor..hitMax) covered[r] = true
                    }
                }
                cursor = maxOf(cursor, hitMax)
                lastInT = t
                riddenSince = 0.0
            }

            for (j in k until trackXY.size - 1) {
                val p0 = if (j == k) EnuPt(startHit.x, startHit.y, startHit.t) else trackXY[j]
                val p1 = trackXY[j + 1]
                val finishHit = if (cursor >= finishReadyIdx) {
                    gateCrossing(p0, p1, finishGate, uFinishX, uFinishY, gateM, if (j == trackXY.size - 2) "finish-edge" else "normal")
                } else null

                val endX = finishHit?.x ?: p1.x
                val endY = finishHit?.y ?: p1.y
                val endT = finishHit?.t ?: p1.t
                val segDist = hypot(endX - p0.x, endY - p0.y)
                val subSteps = if (segDist > corridorM * 1.5) 1 else maxOf(1, ceil(segDist / TRACK_STEP_M).toInt())
                for (s in 1..subSteps) {
                    val f = s.toDouble() / subSteps
                    stepPoint(p0.x + f * (endX - p0.x), p0.y + f * (endY - p0.y), p0.t + f * (endT - p0.t))
                }
                if (finishHit != null && finishHit.t > startHit.t) {
                    covered[ref.size - 1] = true
                    val covCount = covered.count { it }
                    val covPct = SharePrivacy.jsRound((covCount.toDouble() / ref.size) * 100.0).toInt()
                    if (covPct >= minCoveragePct) {
                        val startOffsetS = maxOf(0.0, round1(startHit.t))
                        val finishOffsetS = round1(finishHit.t)
                        val elapsedS = round1(finishHit.t - startHit.t)
                        if (elapsedS >= 1.0) {
                            passes.add(SegmentPass(elapsedS, startOffsetS, finishOffsetS, covPct))
                            completedThisPass = true
                            k = maxOf(k + 1, j + 1)
                        }
                    } else if (covPct > bestCoverageFailed) {
                        bestCoverageFailed = covPct
                        leftAtM = firstOut(covered)
                    }
                    break
                }
                if (j > k + 2 && cursor < ref.size * 0.5) {
                    if (gateCrossing(trackXY[j], trackXY[j + 1], startGate, uStartX, uStartY, gateM, "normal") != null) break
                }
            }

            if (!completedThisPass) {
                val covPct = SharePrivacy.jsRound((covered.count { it }.toDouble() / ref.size) * 100.0).toInt()
                if (covPct > bestCoverageFailed) {
                    bestCoverageFailed = covPct
                    leftAtM = firstOut(covered)
                }
                k++
            }
        }

        if (passes.isEmpty()) {
            val reason = when {
                !sawStart -> "missed-start"
                bestCoverageFailed in 1 until minCoveragePct -> "off-course"
                else -> "missed-finish"
            }
            return SegmentMatchResult(
                matched = false,
                best = null,
                passes = emptyList(),
                reason = reason,
                coveragePct = if (sawStart) bestCoverageFailed else null,
                leftAtM = if (sawStart) leftAtM else null,
            )
        }
        val sorted = passes.sortedWith(compareBy<SegmentPass> { it.elapsedS }.thenByDescending { it.coveragePct }.thenBy { it.startOffsetS })
        return SegmentMatchResult(true, sorted.first(), sorted, null)
    }
}
