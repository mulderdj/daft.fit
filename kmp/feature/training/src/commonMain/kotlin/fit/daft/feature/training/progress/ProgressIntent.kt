package fit.daft.feature.training.progress

import fit.daft.training.history.RiderModel

sealed interface ProgressIntent {
    data object Refresh : ProgressIntent
    data class SetRange(val range: ProgressRange) : ProgressIntent
    data class SetHealthRange(val range: ProgressRange) : ProgressIntent
    /** How W′bal uses the fitted CP and W′, and the power profile's table. */
    data class SetModel(val settings: RiderModel.ModelSettings) : ProgressIntent
    data object OpenWellnessDialog : ProgressIntent
    data object CloseWellnessDialog : ProgressIntent
    data class SaveManualWellness(val input: ManualWellnessInput) : ProgressIntent
    data object DismissMessage : ProgressIntent
    /** The FTP card's "Use N W": set FTP to the estimate from recent rides. */
    data class UseFtp(val watts: Int) : ProgressIntent
    /** The running card's "Use 4:45": set the running threshold pace to the estimate. */
    data class UseThresholdPace(val secPerKm: Int) : ProgressIntent
}
