package fit.daft.domain.watch

/** What signal drives auto-pause (`src/auto-pause.js`). */
enum class AutoPauseMode(val wireName: String) {
    AUTO("auto"),
    POWER("power"),
    CADENCE("cadence"),
    SPEED("speed");

    companion object {
        fun fromWire(value: String?): AutoPauseMode? = entries.firstOrNull { it.wireName == value }
    }
}

sealed interface AutoPauseAction {
    data object Pause : AutoPauseAction
    data object Resume : AutoPauseAction
}

/**
 * Pure 1 Hz auto-pause state machine ported from `src/auto-pause.js`.
 *
 * A manual pause is owned by the rider and never auto-resumes.
 */
class AutoPause(
    mode: AutoPauseMode = AutoPauseMode.AUTO,
    speedThresholdKmh: Double = SPEED_DEFAULT_KMH,
) {
    companion object {
        const val STOP_S: Int = 4
        const val GO_S: Int = 2
        const val RESUME_W: Double = 40.0
        const val SPEED_DEFAULT_KMH: Double = 3.0
    }

    var mode: AutoPauseMode = mode
        private set
    var speedThresholdKmh: Double = speedThresholdKmh
        private set

    private var speedMps: Double = 0.0
    private var cadenceRpm: Double = 0.0
    private var seenPower: Boolean = false
    private var seenSpeed: Boolean = false
    private var seenCadence: Boolean = false
    private var stoppedFor: Int = 0
    private var goingFor: Int = 0
    var autoPaused: Boolean = false
        private set

    fun configure(nextMode: AutoPauseMode? = null, nextSpeedKmh: Double? = null) {
        if (nextMode != null) mode = nextMode
        if (nextSpeedKmh != null && nextSpeedKmh.isFinite() && nextSpeedKmh in 0.0..30.0) {
            speedThresholdKmh = nextSpeedKmh
        }
    }

    fun onSpeed(mps: Double) {
        speedMps = if (mps.isFinite()) mps else 0.0
        if (speedMps > 0.0) seenSpeed = true
    }

    fun onCadence(rpm: Double) {
        cadenceRpm = if (rpm.isFinite()) rpm else 0.0
        if (cadenceRpm > 0.0) seenCadence = true
    }

    fun reset() {
        seenPower = false
        seenSpeed = false
        seenCadence = false
        stoppedFor = 0
        goingFor = 0
        autoPaused = false
    }

    fun manual() {
        autoPaused = false
        stoppedFor = 0
        goingFor = 0
    }

    fun activeSignal(): AutoPauseMode? = when (mode) {
        AutoPauseMode.POWER, AutoPauseMode.CADENCE, AutoPauseMode.SPEED -> mode
        AutoPauseMode.AUTO -> when {
            seenPower -> AutoPauseMode.POWER
            seenSpeed -> AutoPauseMode.SPEED
            seenCadence -> AutoPauseMode.CADENCE
            else -> null
        }
    }

    fun tick(
        watts: Double,
        started: Boolean,
        paused: Boolean,
        enabled: Boolean,
    ): AutoPauseAction? {
        if (watts > 0.0) seenPower = true
        if (!enabled) {
            stoppedFor = 0
            goingFor = 0
            return null
        }
        val sig = activeSignal() ?: return null
        val kmhNow = speedMps * 3.6
        val stopped = when (sig) {
            AutoPauseMode.POWER -> watts == 0.0
            AutoPauseMode.CADENCE -> cadenceRpm == 0.0
            AutoPauseMode.SPEED -> kmhNow < speedThresholdKmh
            AutoPauseMode.AUTO -> return null
        }
        val going = when (sig) {
            AutoPauseMode.POWER -> watts > RESUME_W
            AutoPauseMode.CADENCE -> cadenceRpm > 0.0
            AutoPauseMode.SPEED -> kmhNow >= maxOf(speedThresholdKmh, 0.5)
            AutoPauseMode.AUTO -> return null
        }

        if (started) {
            stoppedFor = if (stopped) stoppedFor + 1 else 0
            if (stoppedFor >= STOP_S) {
                stoppedFor = 0
                autoPaused = true
                return AutoPauseAction.Pause
            }
        } else if (paused && autoPaused) {
            goingFor = if (going) goingFor + 1 else 0
            val threshold = if (sig == AutoPauseMode.POWER) 1 else GO_S
            if (goingFor >= threshold) {
                goingFor = 0
                autoPaused = false
                return AutoPauseAction.Resume
            }
        }
        return null
    }
}
