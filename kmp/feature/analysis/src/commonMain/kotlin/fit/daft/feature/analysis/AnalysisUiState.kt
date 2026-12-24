package fit.daft.feature.analysis

import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.history.RunPower
import fit.daft.training.analysis.RunInsights
import fit.daft.training.analysis.RunIntervals
import fit.daft.training.fit.CropRide
import fit.daft.training.model.AiNote
import fit.daft.training.model.Bike
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.IntervalHighlightBand
import fit.daft.ui.charts.PowerDurationPoint
import fit.daft.ui.charts.RideAnalysisSample
import fit.daft.ui.charts.RideSeriesToggles
import fit.daft.ui.maps.RouteMapPoint
import fit.daft.ui.maps.SegmentHandleState

/**
 * Interval selection mode persisted in Room `rideIntervals`.
 */
enum class IntervalMode(val wireValue: String, val key: String) {
    AUTO("auto", "analysis.modeAuto"),
    LAPS("laps", "analysis.modeLaps"),
    FOUND("found", "analysis.modeFound"),
    KM("km", "analysis.modeKm"),
    MILE("mile", "analysis.modeMile"),
    MINE("mine", "analysis.modeMine"),
    NONE("none", "analysis.modeNone");

    companion object {
        /** `detected` is what this app wrote before it had the web app's modes. */
        fun fromWire(value: String?): IntervalMode =
            if (value == "detected") FOUND else entries.firstOrNull { it.wireValue == value } ?: AUTO
    }
}

/**
 * Interactive FIT cropper dialog state and live preview metrics.
 */
data class CropPreviewState(
    val isOpen: Boolean = false,
    val totalDurationSec: Int = 0,
    val startSec: Int = 0,
    val endSec: Int = 0,
    val minDurationSec: Int = CropRide.CROP_MIN_S,
    val previewDurationSec: Int = 0,
    val previewDistanceM: Double? = null,
    val validationError: String? = null,
    val confirmingOverwrite: Boolean = false,
    val isApplying: Boolean = false,
) {
    val isValid: Boolean get() = validationError == null && (endSec - startSec) >= minDurationSec
}

/**
 * Immutable UI state for `:feature:analysis` (`<ride-page>`).
 * Raw `.fit` bytes are intentionally kept on [AnalysisController] to preserve
 * structural equality semantics on this state class.
 */
/** A shared ride's figures, and the thresholds its rider shared with it. */
class SharedRide(
    val id: String,
    val name: String,
    val sport: String,
    val day: String,
    val startMs: Long,
    val ftp: Double?,
    val cp: Double?,
    val wprime: Double?,
    val lthr: Double?,
    val runPaceSecPerKm: Double?,
)

data class AnalysisUiState(
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val rideId: String = "",
    val isExternal: Boolean = false,
    val summary: RideSummary? = null,
    val hasSamples: Boolean = false,
    val hasGps: Boolean = false,
    val hasRawFit: Boolean = false,
    /** Someone else's ride: nothing to change, rate or choose. */
    val readOnly: Boolean = false,
    val isRun: Boolean = false,
    val canCrop: Boolean = false,
    /** Cropped here, with the whole recording kept: Undo crop brings it back. */
    val canUndoCrop: Boolean = false,
    val ftp: Double = 250.0,
    val weightKg: Double = 75.0,
    val rideAnalysis: RideAnalysis.RideAnalysisResult? = null,
    val runAnalysis: RunAnalysis.RunAnalysisResult? = null,
    /** What the run's power zones are measured against; null when it isn't known. */
    val runPowerThreshold: RunPower.Threshold? = null,
    val runRepSets: List<RunIntervals.RepSet> = emptyList(),
    val runPaceCurve: List<RunInsights.PaceCurvePoint> = emptyList(),
    val runDynamicsByGrade: List<RunInsights.GradeDynamicsBucket> = emptyList(),
    val runThirds: List<RunInsights.ThirdSummary> = emptyList(),
    /** The web app's run cards: best GAP against the 90 days before, form by gradient, first third against last. */
    val runCurve: fit.daft.training.analysis.RunCards.PaceCurve? = null,
    val runGrade: fit.daft.training.analysis.RunCards.GradeResult? = null,
    val runThirdsRows: List<fit.daft.training.analysis.RunCards.ThirdsRow> = emptyList(),
    val cyclingEfforts: List<Insights.EffortSummary> = emptyList(),
    val cyclingReps: List<Insights.RepSummary> = emptyList(),
    val cyclingHrRecovery: List<Insights.HrRecoveryItem> = emptyList(),
    /** Every 30 s of the ride as (power, heart rate), for the Power and heart rate card. */
    val powerHr: List<Insights.PowerHrPoint> = emptyList(),
    val samples: List<RideSample> = emptyList(),
    val chartSamples: List<RideAnalysisSample> = emptyList(),
    val intervalBands: List<IntervalHighlightBand> = emptyList(),
    /** Climbs shaded on the chart (a light band with a line on top). */
    val climbBands: List<IntervalHighlightBand> = emptyList(),
    val chartX: fit.daft.ui.charts.ChartXMode = fit.daft.ui.charts.ChartXMode.TIME,
    val chartCombined: Boolean = false,
    val routePoints: List<RouteMapPoint> = emptyList(),
    /** The GPS track with its measurements (Route map colouring, legend and full-screen profile). */
    val routeTrack: fit.daft.ui.maps.RouteTrack? = null,
    val elevations: List<Double?> = emptyList(),
    val mapCollapsed: Boolean = false,
    val rideCurve: List<PowerDurationPoint> = emptyList(),
    val curve90Day: List<PowerDurationPoint> = emptyList(),
    val curveAllTime: List<PowerDurationPoint> = emptyList(),
    val cpModel: CpModelOverlay? = null,
    val seriesToggles: RideSeriesToggles = RideSeriesToggles(),
    val hasSmo2: Boolean = false,
    val hasCoreTemp: Boolean = false,
    val hasTarget: Boolean = false,
    val hasCadence: Boolean = false,
    val hasHr: Boolean = false,
    val intervalChoice: IntervalMode = IntervalMode.AUTO,
    val activeIntervalSource: String = "none",
    /** The Edit button of the Intervals card is on: its modes show, and with [IntervalMode.MINE] a tap on the chart marks. */
    val editingIntervals: Boolean = false,
    /** The first of two taps that mark an interval. */
    val markedStart: Int? = null,
    val expandedIntervalIndex: Int? = null,
    val selectedClimbIndex: Int? = null,
    /** Counts the taps on the chart that opened an interval or climb, so that its row comes into view. */
    val chartTaps: Int = 0,
    val selectedRange: SegmentHandleState? = null,
    val rpe: Int? = null,
    val feelRating: Int? = null,
    val riderNotes: String = "",
    val aiNotes: List<AiNote> = emptyList(),
    val bikes: List<Bike> = emptyList(),
    val shoes: List<Shoe> = emptyList(),
    /** Chosen for this ride: an id, `none`, or null for the default of its day ([defaultBike], [defaultShoe]). */
    val assignedBikeId: String? = null,
    val assignedShoeId: String? = null,
    val defaultBike: String? = null,
    val defaultShoe: String? = null,
    val crop: CropPreviewState = CropPreviewState(),
    val exportFileName: String = "",
    val deleted: Boolean = false,
) {
    /** Active highlight range for `RouteMap` and `ElevationProfile`. */
    val activeMapHandles: SegmentHandleState?
        get() = when {
            crop.isOpen && samples.size >= 2 -> {
                val s = crop.startSec.coerceIn(0, samples.size - 2)
                val e = crop.endSec.coerceIn(s + 1, samples.size - 1)
                SegmentHandleState(s, e)
            }
            else -> selectedRange
        }
}
