package fit.daft.hardware.gps

import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorSources
import fit.daft.training.analysis.GpsKalman
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class GpsFix(
    val lat: Double,
    val lon: Double,
    val altitude: Double? = null,
    val altitudeAccuracy: Double? = null,
    val speed: Double? = null,
    val speedAccuracy: Double? = null,
    val accuracy: Double? = null,
    val timestampMs: Long,
)

data class GpsSnapshot(
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val lat: Double? = null,
    val lon: Double? = null,
    val altitude: Double? = null,
    val speed: Double? = null,
    val distanceM: Double = 0.0,
    val ascentM: Double = 0.0,
    val accuracy: Double? = null,
    val timestampMs: Long? = null,
)

interface GpsProvider {
    fun isAvailable(): Boolean
    fun fixes(): Flow<GpsFix>
}

expect object PlatformGpsProviders {
    fun create(): GpsProvider
}

/**
 * Pure-Kotlin port of `src/gps.js` delegating Kalman filtering to `:core:training`'s
 * [GpsKalman.LiveGpsFilter].
 */
class GpsTracker(
    private val provider: GpsProvider,
    private val scope: CoroutineScope,
    private val sources: SensorSources = SensorSources(),
    private val minDistanceM: Double = DEFAULT_MIN_DISTANCE_M,
    private val maxAccuracyM: Double = DEFAULT_MAX_ACCURACY_M,
    private val maxSpeedMps: Double = DEFAULT_MAX_SPEED_MPS,
    useKalman: Boolean = true,
    private val nowMs: () -> Long = { 0L },
) {
    private val liveFilter: GpsKalman.LiveGpsFilter? = if (useKalman) {
        GpsKalman.LiveGpsFilter(
            maxAccuracyM = maxAccuracyM,
            maxSpeedMps = maxSpeedMps,
            minDistanceM = minDistanceM,
            maxDeltaTimeS = MAX_DELTA_TIME_S,
        )
    } else null

    private val _snapshot = MutableStateFlow(GpsSnapshot())
    val snapshot: StateFlow<GpsSnapshot> = _snapshot.asStateFlow()

    private var watchJob: Job? = null
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastTs: Long? = null
    private var lastAlt: Double? = null
    private var sensorSpeedAtMs: Long = 0L
    private var recording: Boolean = false

    fun setRecording(active: Boolean) {
        recording = active
        if (!active) {
            resetTrack()
        }
    }

    fun onSensorSpeedReceived(atMs: Long = nowMs()) {
        sensorSpeedAtMs = atMs
    }

    fun isGpsSpeedActive(atMs: Long = nowMs()): Boolean {
        val speedSource = sources.sourceOf("speed")
        return speedSource == null || speedSource == "gps" || (atMs - sensorSpeedAtMs) > SENSOR_SPEED_STALE_MS
    }

    fun start(): Boolean {
        if (watchJob?.isActive == true) return true
        if (!provider.isAvailable()) {
            _snapshot.value = _snapshot.value.copy(status = ConnectionStatus.DISCONNECTED)
            return false
        }
        resetTrack()
        _snapshot.value = _snapshot.value.copy(status = ConnectionStatus.CONNECTING)
        watchJob = scope.launch {
            provider.fixes().collect { fix -> processFix(fix) }
        }
        return true
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
        resetTrack()
        _snapshot.value = GpsSnapshot(status = ConnectionStatus.DISCONNECTED)
    }

    fun resetTrack() {
        lastLat = null
        lastLon = null
        lastTs = null
        lastAlt = null
        liveFilter?.reset()
    }

    fun processFix(fix: GpsFix) {
        if (!fix.lat.isFinite() || !fix.lon.isFinite()) return
        val prevLat = lastLat
        val prevLon = lastLon
        val prevTs = lastTs
        val hasPrev = prevLat != null && prevLon != null && prevTs != null
        val dt = if (hasPrev) (fix.timestampMs - prevTs) / 1000.0 else 0.0
        val deltaM = if (hasPrev) haversineMeters(prevLat, prevLon, fix.lat, fix.lon) else 0.0

        val cur = _snapshot.value
        val gpsSpeedActive = isGpsSpeedActive(fix.timestampMs)

        if (liveFilter != null) {
            val res = liveFilter.update(
                GpsKalman.LiveGpsFix(
                    accuracy = fix.accuracy,
                    altitude = fix.altitude,
                    altitudeAccuracy = fix.altitudeAccuracy,
                    rawSpeed = fix.speed?.takeIf { it.isFinite() && it >= 0.0 },
                    speedAccuracy = fix.speedAccuracy?.takeIf { it.isFinite() && it > 0.0 },
                    timestamp = fix.timestampMs,
                    deltaM = deltaM,
                    dt = dt,
                    hasPrevFix = hasPrev,
                ),
            )
            val nextLat = if (!hasPrev || (res.accurate && (res.acceptedPos || res.reanchorPos))) fix.lat else cur.lat
            val nextLon = if (!hasPrev || (res.accurate && (res.acceptedPos || res.reanchorPos))) fix.lon else cur.lon

            var nextAscent = cur.ascentM
            val alt = res.altitude
            val outAlt = alt ?: cur.altitude
            if (alt != null) {
                val prevA = lastAlt
                if (recording) {
                    if (prevA == null) {
                        lastAlt = alt
                    } else if (alt - prevA >= MIN_ASCENT_STEP_M) {
                        nextAscent += (alt - prevA)
                        lastAlt = alt
                    } else if (alt < prevA) {
                        lastAlt = alt
                    }
                } else {
                    lastAlt = alt
                }
            }

            var nextDist = cur.distanceM
            val acceptPos = res.accurate && (res.acceptedPos || res.reanchorPos)
            if (gpsSpeedActive && recording) {
                if (res.reanchorPos) {
                    lastLat = fix.lat; lastLon = fix.lon; lastTs = fix.timestampMs
                } else if (res.accurate && res.acceptedPos) {
                    if (!hasPrev || dt > MAX_DELTA_TIME_S) {
                        lastLat = fix.lat; lastLon = fix.lon; lastTs = fix.timestampMs
                    } else if (deltaM >= minDistanceM) {
                        nextDist += deltaM
                        lastLat = fix.lat; lastLon = fix.lon; lastTs = fix.timestampMs
                    }
                }
            } else if (acceptPos) {
                lastLat = fix.lat; lastLon = fix.lon; lastTs = fix.timestampMs
            }

            _snapshot.value = GpsSnapshot(
                status = ConnectionStatus.CONNECTED,
                lat = nextLat,
                lon = nextLon,
                altitude = outAlt,
                speed = if (gpsSpeedActive) (res.speed ?: cur.speed) else cur.speed,
                distanceM = nextDist,
                ascentM = nextAscent,
                accuracy = fix.accuracy,
                timestampMs = fix.timestampMs,
            )
            return
        }

        // Unfiltered fallback mode
        val accurate = fix.accuracy == null || fix.accuracy <= maxAccuracyM
        val speed = when {
            fix.speed != null && fix.speed.isFinite() && fix.speed >= 0.0 -> fix.speed.coerceAtMost(maxSpeedMps)
            hasPrev && accurate && dt > 0.0 && dt <= MAX_DELTA_TIME_S ->
                if (deltaM >= minDistanceM) (deltaM / dt).coerceAtMost(maxSpeedMps) else 0.0
            else -> null
        }
        var nextAscent = cur.ascentM
        if (fix.altitude != null && fix.altitude.isFinite()) {
            val prevA = lastAlt
            if (recording) {
                if (prevA == null) {
                    lastAlt = fix.altitude
                } else if (fix.altitude - prevA >= MIN_ASCENT_STEP_M) {
                    nextAscent += (fix.altitude - prevA)
                    lastAlt = fix.altitude
                } else if (fix.altitude < prevA) {
                    lastAlt = fix.altitude
                }
            } else {
                lastAlt = fix.altitude
            }
        }
        var nextDist = cur.distanceM
        if (accurate) {
            if (gpsSpeedActive && recording && hasPrev && dt <= MAX_DELTA_TIME_S && deltaM >= minDistanceM) {
                nextDist += deltaM
            }
            lastLat = fix.lat; lastLon = fix.lon; lastTs = fix.timestampMs
        }
        _snapshot.value = GpsSnapshot(
            status = ConnectionStatus.CONNECTED,
            lat = fix.lat,
            lon = fix.lon,
            altitude = fix.altitude ?: cur.altitude,
            speed = if (gpsSpeedActive) (speed ?: cur.speed) else cur.speed,
            distanceM = nextDist,
            ascentM = nextAscent,
            accuracy = fix.accuracy,
            timestampMs = fix.timestampMs,
        )
    }

    companion object {
        const val EARTH_RADIUS_M: Double = 6_371_000.0
        const val DEFAULT_MIN_DISTANCE_M: Double = 2.0
        const val DEFAULT_MAX_ACCURACY_M: Double = 50.0
        const val DEFAULT_MAX_SPEED_MPS: Double = 40.0
        const val MAX_DELTA_TIME_S: Double = 30.0
        const val SENSOR_SPEED_STALE_MS: Long = 5_000L
        const val MIN_ASCENT_STEP_M: Double = 1.0

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            if (!lat1.isFinite() || !lon1.isFinite() || !lat2.isFinite() || !lon2.isFinite()) return 0.0
            val dLat = (lat2 - lat1) * PI / 180.0
            val dLon = (lon2 - lon1) * PI / 180.0
            val sLat = sin(dLat / 2.0)
            val sLon = sin(dLon / 2.0)
            val a = sLat * sLat + cos(lat1 * PI / 180.0) * cos(lat2 * PI / 180.0) * sLon * sLon
            return 2.0 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(max(0.0, 1.0 - a)))
        }
    }
}
