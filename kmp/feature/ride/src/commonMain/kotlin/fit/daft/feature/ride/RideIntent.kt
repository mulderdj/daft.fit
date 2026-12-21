package fit.daft.feature.ride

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
    data class SetLiveBeacon(val enabled: Boolean) : RideIntent
    data class SetPowerMatchEnabled(val enabled: Boolean) : RideIntent

    data class SelectScreen(val index: Int) : RideIntent
    data class ToggleLayoutEditor(val open: Boolean) : RideIntent
    data object DismissError : RideIntent
}
