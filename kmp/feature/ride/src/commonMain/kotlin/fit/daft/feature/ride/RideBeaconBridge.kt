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
    val sport: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val ascentM: Double? = null,
    val step: RideBeaconStep? = null,
)

/** Where a planned workout is: interval [i] of [n], [leftSec] to go and what it asks for. */
data class RideBeaconStep(
    val i: Int,
    val n: Int,
    val leftSec: Int? = null,
    val power: Double? = null,
    val cadence: Double? = null,
    val speedMps: Double? = null,
)

data class RideBeaconCircle(val id: String, val name: String)

/** What the Start button's hold menu offers for the Live Beacon. */
data class RideBeaconChoices(
    val circles: List<RideBeaconCircle> = emptyList(),
    val hasPrivateArea: Boolean = true,
)

/**
 * Decouples `:feature:ride` from `:core:sync` so the app layer wires the real
 * Nostr/Blossom `LiveBeaconController` (which enforces `redactForShare()`).
 *
 * Contract: only the rider starts the beacon, before the ride or during it, and it must be
 * stopped automatically when the ride ends or is discarded, so every ride begins with it off.
 */
interface RideBeaconBridge {
    val active: StateFlow<Boolean>
    /** Shares with [circleId], or with the first active circle when null. */
    suspend fun start(circleId: String? = null): Boolean
    suspend fun stop()
    suspend fun publishTick(sample: RideBeaconSample)
    fun choices(): RideBeaconChoices = RideBeaconChoices()
}

/** Default standalone bridge used when sync is not wired (e.g. local-only rides and tests). */
class NoOpRideBeaconBridge : RideBeaconBridge {
    private val _active = MutableStateFlow(false)
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    val publishedTicks = ArrayList<RideBeaconSample>()
    var stopCount: Int = 0
        private set

    override suspend fun start(circleId: String?): Boolean {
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
