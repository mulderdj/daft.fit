package fit.daft.training.model

import fit.daft.domain.math.jsRoundInt

/**
 * Standalone Google encoded polyline codec (1e-5 degree delta encoding),
 * keeping `:core:training` independent of `:core:protocol`.
 * Mirrors `encodePolyline`/`decodePolyline` in `src/daft-protocol/challenges.ts`.
 */
object PolylineCodec {
    private fun encodeSigned(value: Int, out: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else value shl 1
        while (v >= 0x20) {
            out.append(((0x20 or (v and 0x1F)) + 63).toChar())
            v = v ushr 5
        }
        out.append((v + 63).toChar())
    }

    fun encode(points: List<TrackCoord>): String {
        val sb = StringBuilder(points.size * 4)
        var prevLat = 0
        var prevLon = 0
        for (p in points) {
            if (!p.lat.isFinite() || !p.lon.isFinite()) continue
            val lat = jsRoundInt(p.lat * 1e5)
            val lon = jsRoundInt(p.lon * 1e5)
            encodeSigned(lat - prevLat, sb)
            encodeSigned(lon - prevLon, sb)
            prevLat = lat
            prevLon = lon
        }
        return sb.toString()
    }

    fun decode(encoded: String): List<TrackCoord> {
        val out = ArrayList<TrackCoord>()
        var index = 0
        var lat = 0
        var lon = 0
        val len = encoded.length
        while (index < len) {
            val dLat = decodeNext(encoded, index) ?: break
            lat += dLat.first
            index = dLat.second
            val dLon = decodeNext(encoded, index) ?: break
            lon += dLon.first
            index = dLon.second
            out.add(TrackCoord(lat = lat / 1e5, lon = lon / 1e5))
        }
        return out
    }

    private fun decodeNext(s: String, start: Int): Pair<Int, Int>? {
        var result = 0
        var shift = 0
        var i = start
        while (i < s.length) {
            val b = s[i++].code - 63
            if (b < 0) return null
            result = result or ((b and 0x1F) shl shift)
            shift += 5
            if (b < 0x20) {
                val delta = if ((result and 1) != 0) (result shr 1).inv() else result shr 1
                return delta to i
            }
        }
        return null
    }
}
