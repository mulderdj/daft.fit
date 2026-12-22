package fit.daft.feature.ride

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
    val coreTempC: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    // Analytics & clock
    val elapsedSec: Int = 0,
    val lapTimeSec: Int = 0,
    val stepTimeSec: Int = 0,
    val intervalIndex: Int = 0,
    val stepIndex: Int = 0,
    val lapCount: Int = 0,
    val summary: SessionSummary? = null,
    val fuelling: FuellingTick? = null,
    val partnerUpdate: PartnerUpdate? = null,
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
    val errorMessage: String? = null,
)
