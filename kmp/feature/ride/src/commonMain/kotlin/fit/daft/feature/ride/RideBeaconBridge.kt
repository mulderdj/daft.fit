package fit.daft.feature.ride

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RideBeaconSample(
    val timestampMs: Long,
    val elapsedSec: Int,
    val power: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speedMps: Double? = null,
    val distanceM: Double = 0.0,
    val lat: Double? = null,
    val lon: Double? = null,
)

/**
 * Decouples `:feature:ride` from `:core:sync` so the app layer wires the real
 * Nostr/Blossom `LiveBeaconController` (which enforces `redactForShare()`).
 *
 * Contract: live beacon is strictly OFF by default every ride and must be
 * stopped automatically when the ride ends or is discarded.
 */
interface RideBeaconBridge {
    val active: StateFlow<Boolean>
    suspend fun start(): Boolean
    suspend fun stop()
    suspend fun publishTick(sample: RideBeaconSample)
}

/** Default standalone bridge used when sync is not wired (e.g. local-only rides and tests). */
class NoOpRideBeaconBridge : RideBeaconBridge {
    private val _active = MutableStateFlow(false)
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    val publishedTicks = ArrayList<RideBeaconSample>()
    var stopCount: Int = 0
        private set

    override suspend fun start(): Boolean {
        _active.value = true
        return true
    }

    override suspend fun stop() {
        _active.value = false
        stopCount += 1
    }

    override suspend fun publishTick(sample: RideBeaconSample) {
        if (_active.value) {
            publishedTicks.add(sample)
        }
    }
}
