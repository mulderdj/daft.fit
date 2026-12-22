package fit.daft.app.shared

import fit.daft.feature.ride.RideBeaconBridge
import fit.daft.feature.ride.RideBeaconChoices
import fit.daft.feature.ride.RideBeaconCircle
import fit.daft.feature.ride.RideBeaconSample
import fit.daft.protocol.LiveCircleInfo
import fit.daft.sync.beacon.LiveBeaconController
import fit.daft.sync.beacon.LiveBeaconSample
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.ShareCirclesManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
) : RideBeaconBridge {
    private val _active = MutableStateFlow(false)
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    private fun activeCircles(): List<CircleRecord> = circles.list().filter { it.status == "active" }

    override fun choices(): RideBeaconChoices = RideBeaconChoices(
        circles = activeCircles().map { RideBeaconCircle(it.id, it.name) },
        hasPrivateArea = hasPrivateArea(),
    )

    override suspend fun start(circleId: String?): Boolean {
        val circle = activeCircles().firstOrNull { circleId == null || it.id == circleId } ?: return false
        return runCatching {
            controller.start(
                LiveCircleInfo(
                    circle = circle.id,
                    epoch = circle.epoch,
                    key = circle.epochKeyB64,
                    members = circle.members,
                ),
            )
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
            ),
        )
        runCatching { controller.tick(now = sample.timestampMs) }
    }

    /** Safety net: always stop the beacon when a ride ends, even if the ride layer missed it. */
    suspend fun onRideEnded() {
        runCatching { controller.onRideEnd() }
        _active.value = false
    }
}
