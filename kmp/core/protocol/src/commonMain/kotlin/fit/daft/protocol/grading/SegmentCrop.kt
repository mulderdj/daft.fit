package fit.daft.protocol.grading

import fit.daft.protocol.LatLon
import fit.daft.protocol.SharePrivacy

/**
 * Segment cropping from an activity's GPS fixes with hysteresis climb and elevation resampling.
 * Ported from `src/daft-backend/segment-crop.js`.
 */
data class CropSample(
    val t: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val altitude: Double? = null,
)

data class TrackPoint(
    val lat: Double,
    val lon: Double,
    val d: Double,
    val t: Double?,
    val alt: Double?,
)

data class CroppedTrack(
    val points: List<TrackPoint>,
    val lengthM: Int,
    val climbM: Int,
    val elapsedS: Int?,
)

object SegmentCrop {
    fun trackOf(samples: List<CropSample>): List<TrackPoint> {
        val out = ArrayList<TrackPoint>()
        for (i in samples.indices) {
            val s = samples[i]
            val lat = s.lat; val lon = s.lon
            if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite() || (lat == 0.0 && lon == 0.0)) continue
            val prev = out.lastOrNull()
            val d = if (prev != null) prev.d + SegmentMatcher.haversineM(LatLon(prev.lat, prev.lon), LatLon(lat, lon)) else 0.0
            val t = if (s.t != null && s.t.isFinite()) s.t else i.toDouble()
            val alt = s.altitude?.takeIf { it.isFinite() }
            out.add(TrackPoint(lat, lon, d, t, alt))
        }
        return out
    }

    private fun climbOf(pts: List<TrackPoint>): Int {
        var climb = 0.0
        var base: Double? = null
        for (p in pts) {
            val alt = p.alt ?: continue
            val b = base
            if (b == null || b - alt >= 3.0) {
                base = alt
            } else if (alt - b >= 3.0) {
                climb += alt - b
                base = alt
            }
        }
        return SharePrivacy.jsRound(climb).toInt()
    }

    fun cropTrack(track: List<TrackPoint>, fromM: Double, toM: Double): CroppedTrack {
        val total = track.lastOrNull()?.d ?: 0.0
        val a = fromM.coerceIn(0.0, total)
        val b = toM.coerceIn(a, total)
        val points = track.filter { it.d >= a && it.d <= b }
        val first = points.firstOrNull()
        val last = points.lastOrNull()
        return CroppedTrack(
            points = points,
            lengthM = if (first != null && last != null) SharePrivacy.jsRound(last.d - first.d).toInt() else 0,
            climbM = climbOf(points),
            elapsedS = if (first != null && last != null && first.t != null && last.t != null) {
                SharePrivacy.jsRound(last.t - first.t).toInt()
            } else null,
        )
    }

    fun elevationSamples(points: List<TrackPoint>, n: Int = 100): List<Int>? {
        val pts = points.filter { it.alt != null }
        if (pts.size < 2 || n < 2) return null
        val d0 = pts.first().d
        val len = pts.last().d - d0
        if (len <= 0.0) return null
        val out = ArrayList<Int>(n)
        var j = 0
        for (i in 0 until n) {
            val at = d0 + (len * i) / (n - 1)
            while (j < pts.size - 2 && pts[j + 1].d < at) j++
            val a = pts[j]; val b = pts[j + 1]
            val f = if (b.d > a.d) ((at - a.d) / (b.d - a.d)).coerceIn(0.0, 1.0) else 0.0
            out.add(SharePrivacy.jsRound(a.alt!! + f * (b.alt!! - a.alt)).toInt())
        }
        return out
    }
}
