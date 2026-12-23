package fit.daft.feature.analysis

import fit.daft.ui.charts.RideSeriesToggles

/**
 * Unidirectional user intents for `:feature:analysis`.
 */
sealed interface AnalysisIntent {
    data class Load(val rideId: String) : AnalysisIntent
    data class ToggleSeries(val transform: (RideSeriesToggles) -> RideSeriesToggles) : AnalysisIntent
    data object ToggleMapCollapsed : AnalysisIntent
    /** Time | Dist along the chart's x axis (remembered on this device). */
    data class SetChartX(val mode: fit.daft.ui.charts.ChartXMode) : AnalysisIntent
    /** Power and heart rate in one pane, or split. */
    data object ToggleChartCombine : AnalysisIntent
    data class SelectIntervalMode(val mode: IntervalMode) : AnalysisIntent
    data object ToggleIntervalEditing : AnalysisIntent
    /** Take one of the rider's own intervals away. */
    data class RemoveInterval(val index: Int) : AnalysisIntent
    /** A tap on the chart: a start or end while marking your own, else that interval's (or climb's) details. */
    data class TapChart(val sample: Int) : AnalysisIntent
    data class RemoveAiNote(val noteId: String) : AnalysisIntent
    data class ToggleIntervalExpanded(val index: Int) : AnalysisIntent
    data class SelectClimb(val index: Int) : AnalysisIntent
    data object ClearRangeSelection : AnalysisIntent
    /** Show seconds [start]..[end] on the chart and map (a W′ match, a rep). */
    data class FocusRange(val start: Int, val end: Int) : AnalysisIntent
    data class SetRpe(val rpe: Int?) : AnalysisIntent
    data class SetFeelRating(val rating: Int?) : AnalysisIntent
    data class SaveRiderNotes(val notes: String) : AnalysisIntent
    data class AssignBike(val bikeId: String?) : AnalysisIntent
    data class AssignShoe(val shoeId: String?) : AnalysisIntent
    data object OpenCropDialog : AnalysisIntent
    data object DismissCropDialog : AnalysisIntent
    data class UpdateCropBounds(val startSec: Int, val endSec: Int) : AnalysisIntent
    data object RequestCropConfirm : AnalysisIntent
    data object CancelCropConfirm : AnalysisIntent
    data object ConfirmApplyCrop : AnalysisIntent
    data object UndoCrop : AnalysisIntent
    data object DeleteCurrentRide : AnalysisIntent
    data object DismissStatus : AnalysisIntent
}
