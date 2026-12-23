package fit.daft.app.shared

import fit.daft.feature.ride.RideBeaconBridge
import fit.daft.feature.ride.RideBeaconChoices
import fit.daft.feature.ride.RideBeaconCircle
import fit.daft.feature.ride.RideBeaconSample
import fit.daft.protocol.LiveStep
import fit.daft.protocol.LiveStepTarget
import fit.daft.sync.beacon.LiveBeaconController
import fit.daft.sync.beacon.LiveBeaconSample
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.ShareCirclesManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Bridges `:feature:ride` to the real [LiveBeaconController].
 *
 * Nothing here starts the beacon on its own; only the rider's explicit
 * choice (RideController → [start]) does. [RideController] stops it at ride end/discard, and
 * [onRideEnded] is a second guard used by the app shell.
 */
class AppRideBeaconBridge(
    private val controller: LiveBeaconController,
    private val circles: ShareCirclesManager,
    private val hasPrivateArea: () -> Boolean = { true },
    private val ftp: () -> Double? = { null },
    private val lthr: (running: Boolean) -> Double? = { null },
) : RideBeaconBridge {
    private val _active = MutableStateFlow(false)
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    /** The circles the rider can ride live in. */
    private fun activeCircles(): List<CircleRecord> {
        val live = circles.liveKeys().map { it.circle }.toSet()
        return circles.list().filter { it.id in live }
    }

    override fun choices(): RideBeaconChoices = RideBeaconChoices(
        circles = activeCircles().map { RideBeaconCircle(it.id, it.name) },
        hasPrivateArea = hasPrivateArea(),
    )

    override suspend fun start(circleId: String?): Boolean {
        val circle = activeCircles().firstOrNull { circleId == null || it.id == circleId } ?: return false
        return runCatching {
            controller.start(circle.id)
            _active.value = controller.isActive
            controller.isActive
        }.getOrElse {
            _active.value = false
            false
        }
    }

    override suspend fun stop() {
        runCatching { controller.stop() }
        _active.value = false
    }

    override suspend fun publishTick(sample: RideBeaconSample) {
        if (!_active.value || !controller.isActive) return
        val running = sample.sport == "running"
        controller.push(
            LiveBeaconSample(
                tMs = sample.timestampMs.toDouble(),
                lat = sample.lat,
                lon = sample.lon,
                speed = sample.speedMps,
                power = sample.power,
                hr = sample.heartRate,
                cadence = sample.cadence,
                dist = sample.distanceM,
                sport = sample.sport,
                elapsed = sample.elapsedSec.toDouble(),
                climb = sample.ascentM,
                hrZone = zoneOf(sample.heartRate, lthr(running), HR_TOPS),
                powerZone = if (running) null else zoneOf(sample.power, ftp(), POWER_TOPS),
                step = sample.step?.let { s ->
                    LiveStep(
                        i = s.i,
                        n = s.n,
                        left = s.leftSec,
                        target = LiveStepTarget(power = s.power?.roundToInt(), speed = s.speedMps, cadence = s.cadence?.roundToInt()),
                    )
                },
            ),
        )
        runCatching { controller.tick(now = sample.timestampMs) }
    }

    /** Safety net: always stop the beacon when a ride ends, even if the ride layer missed it. */
    suspend fun onRideEnded() {
        runCatching { controller.onRideEnd() }
        _active.value = false
    }

    private companion object {
        /** Tops of the zones below the last one, as a part of FTP and of the threshold heart rate. */
        val POWER_TOPS = listOf(0.55, 0.75, 0.90, 1.05, 1.20, 1.50)
        val HR_TOPS = listOf(0.81, 0.90, 0.94, 1.00)

        fun zoneOf(value: Double?, threshold: Double?, tops: List<Double>): Double? {
            if (value == null || value <= 0.0 || threshold == null || threshold <= 0.0) return null
            return (tops.count { value > it * threshold } + 1).toDouble()
        }
    }
}
