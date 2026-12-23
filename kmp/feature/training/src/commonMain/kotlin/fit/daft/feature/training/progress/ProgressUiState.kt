package fit.daft.feature.training.progress

import fit.daft.training.history.Load
import fit.daft.training.history.PersonalBests
import fit.daft.training.history.RiderModel
import fit.daft.training.history.RunningProgress
import fit.daft.training.model.ThresholdEntry
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.HealthTrendPoint
import fit.daft.ui.charts.PmcPoint
import fit.daft.ui.charts.PowerDurationPoint

enum class ProgressRange(val label: String, val days: Int?) {
    D42("42d", 42),
    D90("90d", 90),
    D180("180d", 180),
    Y1("1y", 365),
    ALL("All", null),
}

data class ManualWellnessInput(
    val day: String,
    val hrv: Double? = null,
    val rhr: Double? = null,
    val sleepHours: Double? = null,
    val weightKg: Double? = null,
    val readiness: Double? = null,
)

data class ProgressUiState(
    val loading: Boolean = false,
    val today: String = "2026-01-01",
    val range: ProgressRange = ProgressRange.D90,
    val healthRange: ProgressRange = ProgressRange.D90,
    val pmcPoints: List<PmcPoint> = emptyList(),
    val healthPoints: List<HealthTrendPoint> = emptyList(),
    /** Over how many days the health lines average (1 = the nights as they are). */
    val healthSmoothDays: Int = 1,
    val currentCtl: Double = 0.0,
    val currentAtl: Double = 0.0,
    val currentTsb: Double = 0.0,
    val formLabel: String = "",
    val rampRate: Double? = null,
    /** Form on the next A or B goal's day (Capacitor's form card). */
    val raceForecast: Load.RaceForecastResult? = null,
    /** Where the plan leaves form at the end of the graph; null with nothing planned. */
    val planEnd: PmcPoint? = null,
    val curve90Day: List<PowerDurationPoint> = emptyList(),
    val allTimeCurve: List<PowerDurationPoint> = emptyList(),
    val cpModelOverlay: CpModelOverlay? = null,
    val riderModel: RiderModel.CurrentModelResult? = null,
    val showCpOffer: Boolean = false,
    val zoneSeconds: List<Double> = List(7) { 0.0 },
    val thresholdEntries: List<ThresholdEntry> = emptyList(),
    val runningThresholdPaceSec: Int? = null,
    val runningVdot: Double? = null,
    val runningPbs: PersonalBests.PbOverviewResult? = null,
    val weeklyRunning: List<RunningProgress.WeeklyRunningRow> = emptyList(),
    val cycling: CyclingCardsData = CyclingCardsData(),
    val running: RunningCardsData = RunningCardsData(),
    val showWellnessDialog: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)
