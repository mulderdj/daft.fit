package fit.daft.feature.training.progress

import fit.daft.training.history.Load
import fit.daft.training.history.PersonalBests
import fit.daft.training.history.RiderModel
import fit.daft.training.history.RunningProgress
import fit.daft.training.model.ThresholdEntry
import fit.daft.ui.charts.HealthTrendPoint
import fit.daft.ui.charts.PmcPoint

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

/** The latest night: each number with how it compares, null where there is none. */
data class HealthNight(
    val day: String,
    val hrv: Double? = null,
    /** `in`, `below` or `above` the normal range; null while there is no range yet. */
    val hrvState: String? = null,
    val hrvLow: Double? = null,
    val hrvHigh: Double? = null,
    val restingHr: Double? = null,
    /** Against the 30-day average. */
    val restingDiff: Double? = null,
    val sleepSeconds: Double? = null,
    val sleepScore: Double? = null,
    val bodyBattery: Double? = null,
    /** Deep, REM and light sleep in seconds; empty without stages from the source of [sleepSeconds]. */
    val stages: List<Double> = emptyList(),
    val spo2: Double? = null,
    val respiration: Double? = null,
    /** Against the 30-day average. */
    val respirationDiff: Double? = null,
    /** Against the rider's own normal, in °C. */
    val skinTempDelta: Double? = null,
    /** The newest values, which don't come every night. */
    val vo2max: BodyValue? = null,
    val bodyFat: BodyValue? = null,
    /** `ready`, `take-care` or `rest`, as on the Feed; null when unknown. */
    val readiness: String? = null,
)

/** A value measured now and then: the newest, and how much it changed since [since]. */
data class BodyValue(val value: Double, val change: Double? = null, val since: String? = null)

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
    val riderModel: RiderModel.CurrentModelResult? = null,
    val modelSettings: RiderModel.ModelSettings = RiderModel.ModelSettings(),
    /** Last night against what is normal for the rider; null without health data. */
    val night: HealthNight? = null,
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
