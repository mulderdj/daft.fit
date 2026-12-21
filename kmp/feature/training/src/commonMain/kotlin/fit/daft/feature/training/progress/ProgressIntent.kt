package fit.daft.feature.training.progress

sealed interface ProgressIntent {
    data object Refresh : ProgressIntent
    data class SetRange(val range: ProgressRange) : ProgressIntent
    data object AcceptCpOffer : ProgressIntent
    data object DismissCpOffer : ProgressIntent
    data object OpenWellnessDialog : ProgressIntent
    data object CloseWellnessDialog : ProgressIntent
    data class SaveManualWellness(val input: ManualWellnessInput) : ProgressIntent
    data object DismissMessage : ProgressIntent
}
