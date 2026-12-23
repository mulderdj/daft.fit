package fit.daft.feature.ride

import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.Workout

sealed interface RideIntent {
    data object Start : RideIntent
    data object Pause : RideIntent
    data object Resume : RideIntent
    data object Lap : RideIntent
    data object RequestFinish : RideIntent
    data object DismissFinish : RideIntent
    data class FinishAndSave(val rideName: String? = null) : RideIntent
    data object DiscardRide : RideIntent

    data class SetControlMode(val mode: ControlMode) : RideIntent
    data class AdjustPowerTarget(val deltaWatts: Int) : RideIntent
    data class SetPowerTarget(val watts: Double) : RideIntent
    data class AdjustWorkoutScale(val deltaPercent: Int) : RideIntent
    data class SetResistanceTarget(val percent: Double) : RideIntent
    data class SetSlopeTarget(val grade: Double) : RideIntent

    data class SelectWorkout(val workout: Workout?) : RideIntent
    data object SkipInterval : RideIntent
    data object PreviousInterval : RideIntent
    data class ToggleWorkoutPicker(val open: Boolean) : RideIntent

    data object ToggleOutdoorTheme : RideIntent
    /** Starts sharing live with [circleId] (null: the first active circle), or stops. */
    data class SetLiveBeacon(val enabled: Boolean, val circleId: String? = null) : RideIntent
    /** Re-reads the circles the rider can share live with (the Start button's hold menu is opening). */
    data object RefreshBeaconChoices : RideIntent
    /** Ride or run, indoors or out; fixed while an activity runs. */
    data class SetActivityKind(val kind: ActivityKind) : RideIntent
    data class SetTrainerModeLock(val locked: Boolean) : RideIntent
    data class SetPowerMatchEnabled(val enabled: Boolean) : RideIntent

    data class SelectScreen(val index: Int) : RideIntent
    data class ToggleLayoutEditor(val open: Boolean) : RideIntent
    data object DismissError : RideIntent
    /** The next look of a gauge tile: bar, dial, meter. */
    data class CycleIndicator(val kind: IndicatorKind) : RideIntent
    /** Uses the result of the test just ridden: its FTP, or its CP and W′ for W′bal. */
    data object ApplyTestResult : RideIntent
    data object DismissTestResult : RideIntent
}
