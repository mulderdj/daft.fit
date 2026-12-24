package fit.daft.domain.powermatch

import fit.daft.domain.math.clamp
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.ControlMode
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Closed-loop EWMA Power Match controller ported from `src/power-match.js`.
 *
 * Never mutates the workout/rider `powerTarget` and never feeds back on the
 * controllable trainer's own internal power reading.
 */
object PowerMatchConstants {
    const val DEFAULT_TAU_SEC: Double = 6.0
    const val DEFAULT_DEADBAND_WATTS: Double = 2.0
    const val DEFAULT_MAX_OFFSET_WATTS: Double = 40.0
    const val DEFAULT_MIN_POWER_WATTS: Double = 30.0
    const val DEFAULT_TARGET_JUMP_WATTS: Double = 50.0
    const val TRAINER_POWER_STALE_MS: Long = 3_500L
    const val MIN_DISPATCH_INTERVAL_MS: Long = 1_500L
}

data class PowerMatchActivationState(
    val enabled: Boolean = false,
    val mode: ControlMode = ControlMode.ERG,
    val target: Double = 0.0,
    val controllableConnected: Boolean = false,
    val powerMeterConnected: Boolean = false,
    val powerSource: String = "ble:powerMeter",
    val controllableId: String? = null,
    val powerMeterId: String? = null,
)

data class PowerMatchSample(
    val target: Double,
    val meterPower: Double,
    val trainerPower: Double? = null,
    val cadence: Double? = null,
    val dt: Double = 1.0,
    val active: Boolean = true,
)

data class PowerMatchUpdate(
    val offset: Int,
    val ewma: Double,
    val setpoint: Int,
    val active: Boolean,
    val paused: Boolean,
    val reset: Boolean = false,
)

data class PowerMatchSnapshot(
    val offset: Int,
    val ewma: Double,
    val target: Double,
    val setpoint: Int,
    val paused: Boolean,
    val samples: Int,
)

fun isExternalPowerActive(state: PowerMatchActivationState): Boolean {
    if (!state.enabled) return false
    if (state.mode != ControlMode.ERG) return false
    if (!(state.target.isFinite() && state.target > 0.0)) return false
    if (!state.controllableConnected || !state.powerMeterConnected) return false
    if (state.powerSource == "ble:controllable" || state.powerSource == "ant:controllable") return false
    if (state.controllableId != null && state.powerMeterId != null && state.controllableId == state.powerMeterId) return false
    return true
}

/** Pure staleness + dispatch interval gate matching `startPowerMatch` timing invariants. */
object PowerMatchDispatchGate {
    fun isTrainerPowerFresh(lastTrainerPowerMs: Long?, nowMs: Long): Boolean =
        lastTrainerPowerMs != null && (nowMs - lastTrainerPowerMs) <= PowerMatchConstants.TRAINER_POWER_STALE_MS

    fun shouldDispatch(
        lastDispatchedOffset: Int?,
        nextOffset: Int,
        lastDispatchMs: Long,
        nowMs: Long,
        force: Boolean = false,
    ): Boolean {
        if (force) return true
        if (lastDispatchedOffset == null) return true
        if (nextOffset == lastDispatchedOffset) return false
        return (nowMs - lastDispatchMs) >= PowerMatchConstants.MIN_DISPATCH_INTERVAL_MS
    }
}

class PowerMatcher(
    private val tauSec: Double = PowerMatchConstants.DEFAULT_TAU_SEC,
    private val deadbandWatts: Double = PowerMatchConstants.DEFAULT_DEADBAND_WATTS,
    private val maxOffsetWatts: Double = PowerMatchConstants.DEFAULT_MAX_OFFSET_WATTS,
    private val minPowerWatts: Double = PowerMatchConstants.DEFAULT_MIN_POWER_WATTS,
    private val targetJumpWatts: Double = PowerMatchConstants.DEFAULT_TARGET_JUMP_WATTS,
) {
    private var ewma: Double = 0.0
    private var offset: Int = 0
    private var lastTarget: Double = 0.0
    private var paused: Boolean = false
    private var samples: Int = 0

    fun reset(): PowerMatchUpdate {
        ewma = 0.0
        offset = 0
        paused = false
        samples = 0
        return PowerMatchUpdate(
            offset = 0,
            ewma = 0.0,
            setpoint = max(0, jsRoundInt(lastTarget)),
            active = false,
            paused = false,
        )
    }

    fun update(sample: PowerMatchSample): PowerMatchUpdate {
        val cleanTarget = if (sample.target.isFinite() && sample.target > 0.0) sample.target else 0.0

        if (!sample.active || cleanTarget == 0.0) {
            lastTarget = cleanTarget
            return reset()
        }

        if (lastTarget > 0.0 && abs(cleanTarget - lastTarget) >= targetJumpWatts) {
            lastTarget = cleanTarget
            reset()
            return PowerMatchUpdate(
                offset = 0,
                ewma = 0.0,
                setpoint = jsRoundInt(cleanTarget),
                active = true,
                paused = false,
                reset = true,
            )
        }

        lastTarget = cleanTarget

        val cadenceStopped = sample.cadence != null && sample.cadence <= 0.0
        val meterCoasting = !sample.meterPower.isFinite() || sample.meterPower < minPowerWatts
        val trainerCoasting = sample.trainerPower != null &&
            sample.trainerPower.isFinite() &&
            sample.trainerPower < minPowerWatts

        if (cadenceStopped || meterCoasting || trainerCoasting) {
            paused = true
            return PowerMatchUpdate(
                offset = offset,
                ewma = ewma,
                setpoint = max(0, jsRoundInt(cleanTarget + offset)),
                active = true,
                paused = true,
            )
        }

        paused = false
        val safeDt = clamp(0.1, 5.0, if (sample.dt.isFinite() && sample.dt > 0.0) sample.dt else 1.0)
        val alpha = 1.0 - exp(-safeDt / tauSec)

        val hasTrainer = sample.trainerPower != null && sample.trainerPower.isFinite()
        val rawDelta = if (hasTrainer) {
            sample.trainerPower - sample.meterPower
        } else {
            (cleanTarget + offset) - sample.meterPower
        }

        val boundedDelta = clamp(-maxOffsetWatts * 1.5, maxOffsetWatts * 1.5, rawDelta)
        ewma = clamp(-maxOffsetWatts, maxOffsetWatts, ewma + alpha * (boundedDelta - ewma))
        samples += 1

        offset = if (abs(ewma) <= deadbandWatts) {
            0
        } else {
            jsRoundInt(clamp(-maxOffsetWatts, maxOffsetWatts, ewma))
        }

        val setpoint = max(0, jsRoundInt(cleanTarget + offset))
        return PowerMatchUpdate(
            offset = offset,
            ewma = ewma,
            setpoint = setpoint,
            active = true,
            paused = false,
        )
    }

    fun getState(): PowerMatchSnapshot = PowerMatchSnapshot(
        offset = offset,
        ewma = ewma,
        target = lastTarget,
        setpoint = if (lastTarget > 0.0) max(0, jsRoundInt(lastTarget + offset)) else 0,
        paused = paused,
        samples = samples,
    )
}
