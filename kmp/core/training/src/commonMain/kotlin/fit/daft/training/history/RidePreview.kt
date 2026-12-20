package fit.daft.training.history

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.model.RideSample
import kotlin.math.ceil
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/training/ride-preview.js`.
 * Produces compact thumbnail geometry (power, HR, altitude, GPS track) for ride cards.
 */
object RidePreview {
    data class RidePreviewData(
        val power: List<Int?>,
        val heartRate: List<Int?>,
        val altitude: List<Double?>,
        val track: List<Pair<Double, Double>>,
        val sampleCount: Int,
    )

    private fun downsampleMean(values: List<Double?>, maxPoints: Int): List<Double?> {
        if (values.isEmpty() || maxPoints <= 0) return emptyList()
        if (values.size <= maxPoints) return values
        val out = ArrayList<Double?>(maxPoints)
        for (i in 0 until maxPoints) {
            val from = (i * values.size) / maxPoints
            val to = max(from + 1, ((i + 1) * values.size) / maxPoints).coerceAtMost(values.size)
            var sum = 0.0
            var n = 0
            for (k in from until to) {
                val v = values[k]
                if (v != null && v.isFinite()) {
                    sum += v
                    n++
                }
            }
            out.add(if (n > 0) sum / n else null)
        }
        return out
    }

    fun ridePreview(
        samples: List<RideSample>,
        points: Int = 120,
        trackPoints: Int = 200,
    ): RidePreviewData {
        if (samples.isEmpty()) {
            return RidePreviewData(emptyList(), emptyList(), emptyList(), emptyList(), 0)
        }
        val p = downsampleMean(samples.map { it.power }, points).map { it?.let { v -> jsRoundInt(v) } }
        val hr = downsampleMean(samples.map { it.heartRate?.takeIf { h -> h > 0.0 } }, points).map { it?.let { v -> jsRoundInt(v) } }
        val alt = downsampleMean(samples.map { it.altitude }, points).map { it?.let { v -> jsRoundDecimals(v, 1) } }

        val coords = samples.mapNotNull { s ->
            val lat = s.lat
            val lon = s.lon
            if (lat != null && lat.isFinite() && lon != null && lon.isFinite() && !(lat == 0.0 && lon == 0.0)) {
                lat to lon
            } else {
                null
            }
        }
        val track = if (coords.size <= trackPoints || trackPoints <= 0) {
            coords
        } else {
            val step = max(1, ceil(coords.size.toDouble() / trackPoints).toInt())
            coords.filterIndexed { i, _ -> i % step == 0 || i == coords.lastIndex }
        }
        return RidePreviewData(p, hr, alt, track, samples.size)
    }
}
