package fit.daft.feature.ride

import fit.daft.domain.tests.TestResult
import fit.daft.domain.analytics.PacingCue
import fit.daft.domain.analytics.SessionSummary
import fit.daft.domain.course.CourseProgress
import fit.daft.domain.fuelling.FuellingTick
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.domain.model.Workout
import fit.daft.domain.partner.PartnerUpdate
import fit.daft.ui.charts.LiveTelemetryPoint
import fit.daft.ui.charts.WorkoutProfileBlock
import fit.daft.ui.maps.RouteMapPoint

/**
 * Complete UI state for the live ride screen.
 * Missing sensor readings are strictly `null` (never coerced to `0`).
 */
data class RideUiState(
    val watchStatus: TimerStatus = TimerStatus.STOPPED,
    val workoutStatus: TimerStatus = TimerStatus.STOPPED,
    val controlMode: ControlMode = ControlMode.ERG,
    val activityKind: ActivityKind = ActivityKind.RIDE_INDOOR,
    val ftp: Double = 250.0,
    /** What a run's power is measured against, instead of the [ftp]; null when it isn't known. */
    val runThresholdPower: Int? = null,
    val weightKg: Double = 75.0,
    // Rider/workout target — NEVER mutated by Power Match.
    val powerTarget: Double = 0.0,
    val powerMatchEnabled: Boolean = false,
    val powerMatchActive: Boolean = false,
    val powerMatchOffset: Int = 0,
    val effectiveErgSetpoint: Int = 0,
    val resistanceTarget: Double = 0.0,
    val slopeTarget: Double = 0.0,
    val workoutScalePercent: Int = 100,
    // Live 1 Hz telemetry (null = absent)
    val power: Double? = null,
    val power3s: Double? = null,
    val power10s: Double? = null,
    val power30s: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speedMps: Double? = null,
    val distanceM: Double = 0.0,
    val altitudeM: Double? = null,
    val ascentM: Double = 0.0,
    val gradePct: Double? = null,
    val smo2: Double? = null,
    val thb: Double? = null,
    val skinTempC: Double? = null,
    val coreTempC: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    // Analytics & clock
    val elapsedSec: Int = 0,
    val lapTimeSec: Int = 0,
    val stepTimeSec: Int = 0,
    /** Metres to go in an interval by distance; null in one by time. */
    val intervalMetersLeft: Double? = null,
    val intervalIndex: Int = 0,
    val stepIndex: Int = 0,
    val lapCount: Int = 0,
    val summary: SessionSummary? = null,
    val figures: RideFigures = RideFigures(),
    val cues: List<PacingCue> = emptyList(),
    /** Seconds left in the interval, or its time so far where it has no length (a free ride's lap). */
    val intervalTimeSec: Int = 0,
    /** The cadence the workout step asks for. */
    val cadenceTarget: Double? = null,
    /** The speed a run's step asks for. */
    val speedTargetMps: Double? = null,
    /** How each gauge is drawn ([IndicatorVariant] by gauge). */
    val indicatorVariants: Map<IndicatorKind, IndicatorVariant> = emptyMap(),
    val fuelling: FuellingTick? = null,
    val partnerUpdate: PartnerUpdate? = null,
    /** The route loaded, for the map under the ride's own line. */
    val coursePoints: List<RouteMapPoint> = emptyList(),
    val notice: RideNotice? = null,
    val courseProgress: CourseProgress? = null,
    // Workout
    val workout: Workout? = null,
    val workoutBlocks: List<WorkoutProfileBlock> = emptyList(),
    val workoutPlayheadSec: Double = 0.0,
    val workoutRan: Boolean = false,
    val activeTextCue: String = "",
    val availableWorkouts: List<Workout> = emptyList(),
    // Visual series
    val liveChartSamples: List<LiveTelemetryPoint> = emptyList(),
    val routePoints: List<RouteMapPoint> = emptyList(),
    val livePosition: RouteMapPoint? = null,
    // UI controls & status
    val outdoorHighContrast: Boolean = false,
    val liveBeaconActive: Boolean = false,
    /** The circle the beacon shares with, while it is on. */
    val beaconCircleName: String? = null,
    val beaconCircles: List<RideBeaconCircle> = emptyList(),
    /** False when the rider has no private area yet: the beacon menu then shows a tip. */
    val hasPrivateArea: Boolean = true,
    val trainerModeLocked: Boolean = false,
    val dropoutSensors: List<String> = emptyList(),
    val selectedScreenIndex: Int = 0,
    val showFinishDialog: Boolean = false,
    val showWorkoutPicker: Boolean = false,
    val showLayoutEditor: Boolean = false,
    val lastSavedActivityId: String? = null,
    /** The result of a built-in test, until the rider closes it. */
    val testOutcome: RideTestOutcome? = null,
    val errorMessage: String? = null,
)

/** What a built-in test came to. [applied] is set once the rider took it over. */
data class RideTestOutcome(
    val test: String,
    val result: TestResult,
    val ftp: Double,
    val cp: Double,
    val wprime: Double,
    val applied: Boolean = false,
    /** The threshold pace in use before a run test, seconds per km. */
    val pace: Int? = null,
)

/** A short message over the ride, in the rider's language. */
data class RideNotice(val key: String, val params: Map<String, Any?> = emptyMap())
