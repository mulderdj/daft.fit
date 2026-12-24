package fit.daft.ui.maps

import fit.daft.ui.charts.ChartFrame
import fit.daft.ui.charts.ChartMath
import fit.daft.ui.designsystem.DaftUnits
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** What the route trace is coloured by, as in the Capacitor app's map (route-map.js METRICS). */
enum class RouteMetric(val id: String, val unit: String, val labelKey: String) {
    POWER("power", "W", "analysis.power"),
    HEART_RATE("heartRate", "bpm", "analysis.heartRate"),
    SPEED("speed", "km/h", "rc.speed"),
    /** Seconds per km: a run has this in place of speed. Lower is faster. */
    PACE("pace", "/km", "analysis.pace"),
    GRADE("grade", "%", "rmap.grade"),
    ELEVATION("elevation", "m", "analysis.elevation"),
    CADENCE("cadence", "rpm", "analysis.cadence"),
    /** Steps a minute: a run has this in place of crank turns. */
    STEPS("steps", "spm", "analysis.cadence"),
    NONE("none", "", "rmap.solid"),
    ;

    /** A legend or scale value: whole numbers, a pace as m:ss in the rider's units, grade signed with %. */
    fun format(v: Double, units: DaftUnits = DaftUnits.METRIC): String = when (this) {
        PACE -> ChartFrame.pace(units.ofSecPerKm(v))
        GRADE -> "${if (v > 0) "+" else ""}${v.roundToInt()}%"
        else -> "${v.roundToInt()}"
    }

    /** What follows a value, with its space; "" for grade, which has its % already. */
    fun suffix(units: DaftUnits): String = when (this) {
        PACE -> " ${units.pace}"
        GRADE, NONE -> ""
        else -> " $unit"
    }

    companion object {
        fun of(id: String?): RouteMetric? = entries.firstOrNull { it.id == id }
    }
}

/** One recorded point of an activity with GPS: where, how far along, and what was measured there. */
data class RouteTrackPoint(
    val latitude: Double,
    val longitude: Double,
    val distanceM: Double? = null,
    val altitudeM: Double? = null,
    val power: Double? = null,
    val heartRate: Double? = null,
    val speedMps: Double? = null,
    val cadence: Double? = null,
    /** Index of the sample this point came from (cursor sync with the activity chart). */
    val sampleIndex: Int = 0,
)

/** The colour ramps of the Capacitor map, kept apart for colour-blind riders (ARGB). */
object RouteRamps {
    val HEAT = longArrayOf(0xFF3B6FE0, 0xFF56B4E9, 0xFFB5E06A, 0xFFF0E442, 0xFFF29A1A, 0xFFE04A1E)
    val GRADE = longArrayOf(0xFF2457D6, 0xFF6FB6EE, 0xFFD8DDE3, 0xFFF3D64B, 0xFFF08A24, 0xFFC8321F)
    val ELEVATION = longArrayOf(0xFF1E9E8E, 0xFF9AD1A0, 0xFFF2E28A, 0xFFE7A23A, 0xFFB4412C)

    /** Power zone colours Z1..Z7, as the activity page draws them. */
    val ZONES = longArrayOf(0xFF94A3B8, 0xFF38BDF8, 0xFF22C55E, 0xFFFACC15, 0xFFFB923C, 0xFFEF4444, 0xFFA855F7)

    fun sample(ramp: LongArray, t: Double): Long {
        val x = t.coerceIn(0.0, 1.0) * (ramp.size - 1)
        val i = x.toInt().coerceAtMost(ramp.size - 2)
        val f = x - i
        val a = ramp[i]; val b = ramp[i + 1]
        fun ch(c: Long, s: Int) = ((c shr s) and 0xFF).toDouble()
        fun mix(s: Int) = (ch(a, s) + (ch(b, s) - ch(a, s)) * f).roundToInt().toLong().coerceIn(0, 255)
        return 0xFF000000L or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}

data class MetricRange(val min: Double, val max: Double)

/**
 * An activity's GPS track with its measurements: the cumulative distance, the grade, each metric's
 * values and robust range, and the trace coloured by a metric (route-map.js).
 */
class RouteTrack(val points: List<RouteTrackPoint>, val ftp: Double? = null, val isRun: Boolean = false) {
    /** Metres along the route at each point (recorded distance when it rises, else great-circle). */
    val distance: DoubleArray = DoubleArray(points.size).also { d ->
        for (i in 1 until points.size) {
            val own = points[i].distanceM; val prev = points[i - 1].distanceM
            d[i] = d[i - 1] + if (own != null && prev != null && own >= prev) own - prev else haversine(points[i - 1], points[i])
        }
    }

    /** Grade in % over about 40 m, from altitude and distance (route-map.js computeGrades). */
    val grades: List<Double?> by lazy {
        val n = points.size
        val out = MutableList<Double?>(n) { null }
        var lo = 0; var hi = 0
        for (i in 0 until n) {
            if (points[i].altitudeM == null) continue
            while (lo + 1 < i && distance[i] - distance[lo + 1] >= HALF_WINDOW_M) lo++
            if (hi < i) hi = i
            while (hi + 1 < n && distance[hi + 1] - distance[i] <= HALF_WINDOW_M) hi++
            val a0 = points[lo].altitudeM; val a1 = points[hi].altitudeM
            val run = distance[hi] - distance[lo]
            if (a0 != null && a1 != null && run >= 5.0) out[i] = ((a1 - a0) / run * 100.0).coerceIn(-30.0, 30.0)
        }
        out
    }

    fun values(metric: RouteMetric): List<Double?> = when (metric) {
        RouteMetric.POWER -> points.map { it.power?.takeIf { v -> v.isFinite() } }
        RouteMetric.HEART_RATE -> points.map { it.heartRate?.takeIf { v -> v.isFinite() && v > 0 } }
        RouteMetric.SPEED -> if (isRun) points.map { null } else points.map { it.speedMps?.takeIf { v -> v.isFinite() && v >= 0 }?.times(3.6) }
        RouteMetric.PACE -> if (isRun) points.map { ChartFrame.paceOf(it.speedMps) } else points.map { null }
        RouteMetric.GRADE -> grades
        RouteMetric.ELEVATION -> points.map { it.altitudeM?.takeIf { v -> v.isFinite() } }
        RouteMetric.CADENCE -> if (isRun) points.map { null } else points.map { it.cadence?.takeIf { v -> v.isFinite() && v > 0 } }
        // the file keeps strides
        RouteMetric.STEPS -> if (isRun) points.map { it.cadence?.takeIf { v -> v.isFinite() && v > 0 }?.times(2) } else points.map { null }
        RouteMetric.NONE -> points.map { null }
    }

    /** The metrics with data at two points or more, in picker order, Solid last. */
    val availableMetrics: List<RouteMetric> by lazy {
        RouteMetric.entries.filter { it == RouteMetric.NONE || values(it).count { v -> v != null } >= 2 }
    }

    /** The metric to show: the rider's choice when it has data, else the first that does. */
    fun resolve(choice: RouteMetric?): RouteMetric =
        choice?.takeIf { it in availableMetrics } ?: availableMetrics.first()

    /** 2nd–98th percentile so a spike never washes the colours out; grade is fixed at ±12%. */
    fun range(metric: RouteMetric): MetricRange? {
        if (metric == RouteMetric.NONE) return null
        if (metric == RouteMetric.GRADE) return MetricRange(-12.0, 12.0)
        val nums = values(metric).filterNotNull().sorted()
        if (nums.size < 2) return null
        val lo = if (nums.size >= 20) nums[(nums.size * 0.02).toInt()] else nums.first()
        val hi = if (nums.size >= 20) nums[minOf(nums.size - 1, kotlin.math.ceil(nums.size * 0.98).toInt())] else nums.last()
        return if (hi - lo < 1e-6) MetricRange(lo, lo + 1) else MetricRange(lo, hi)
    }

    /** The colour (ARGB) of a value; null = the plain accent line. */
    fun colorFor(metric: RouteMetric, v: Double?, range: MetricRange?): Long? {
        if (v == null || metric == RouteMetric.NONE) return null
        val f = ftp
        if (metric == RouteMetric.POWER && f != null && f > 0) {
            return RouteRamps.ZONES[ChartMath.powerZoneFor(v, f).coerceIn(1, 7) - 1]
        }
        if (metric == RouteMetric.GRADE) return RouteRamps.sample(RouteRamps.GRADE, (v.coerceIn(-12.0, 12.0) + 12.0) / 24.0)
        val r = range ?: return null
        // In steps too small to see, so neighbouring points share a colour and the map gets fewer, longer pieces.
        val up = (v - r.min) / maxOf(1e-6, r.max - r.min)
        val t = ((if (metric == RouteMetric.PACE) 1 - up else up) * COLOR_STEPS).roundToInt() / COLOR_STEPS
        return RouteRamps.sample(if (metric == RouteMetric.ELEVATION) RouteRamps.ELEVATION else RouteRamps.HEAT, t)
    }

    /** The points to draw, each segment in its metric colour (a gap takes the value before it). */
    fun colored(metric: RouteMetric): List<RouteMapPoint> {
        val vs = values(metric)
        val r = range(metric)
        var last: Double? = null
        return points.mapIndexed { i, p ->
            val v = vs[i] ?: last
            if (vs[i] != null) last = vs[i]
            RouteMapPoint(p.latitude, p.longitude, colorFor(metric, v, r))
        }
    }

    /** The point nearest [d] metres along. */
    fun indexAt(d: Double): Int {
        if (points.isEmpty()) return 0
        var lo = 0; var hi = points.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (distance[mid] < d) lo = mid else hi = mid
        }
        return if (kotlin.math.abs(distance[lo] - d) <= kotlin.math.abs(distance[hi] - d)) lo else hi
    }

    val totalM: Double get() = distance.lastOrNull() ?: 0.0

    companion object {
        private const val COLOR_STEPS = 32.0
        private const val HALF_WINDOW_M = 20.0
        private const val EARTH_R_M = 6_371_000.0

        fun haversine(a: RouteTrackPoint, b: RouteTrackPoint): Double {
            val dLat = (b.latitude - a.latitude) * PI / 180
            val dLon = (b.longitude - a.longitude) * PI / 180
            val h = sin(dLat / 2).let { it * it } +
                cos(a.latitude * PI / 180) * cos(b.latitude * PI / 180) * sin(dLon / 2).let { it * it }
            return 2 * EARTH_R_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}

/** +, − and Fit for a map from outside it (the full-screen view's buttons). */
class RouteMapControls {
    enum class Command { ZOOM_IN, ZOOM_OUT, FIT }

    private val _commands = MutableSharedFlow<Command>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val commands: SharedFlow<Command> = _commands.asSharedFlow()

    fun zoomIn() { _commands.tryEmit(Command.ZOOM_IN) }
    fun zoomOut() { _commands.tryEmit(Command.ZOOM_OUT) }
    fun fit() { _commands.tryEmit(Command.FIT) }
}
