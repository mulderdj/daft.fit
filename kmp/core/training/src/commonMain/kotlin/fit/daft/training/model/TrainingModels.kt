package fit.daft.training.model

import fit.daft.domain.model.TextCue
import kotlinx.serialization.Serializable

/**
 * Core immutable data models shared across `:core:training` (`fit`, `analysis`, `history`).
 *
 * Contract:
 * - 1 Hz telemetry where `null` means missing (never `0` for absent HR/power/cadence).
 * - Local calendar days are ISO `YYYY-MM-DD` strings via `:core:domain`'s `LocalDates`.
 * - Power in watts (`W`), work in `kJ`, W'/W'bal in joules (`J`), distance in metres (`m`).
 */
@Serializable
data class PauseRange(
    val start: Int,
    val end: Int,
)

@Serializable
data class LapRange(
    val start: Int,
    val end: Int,
    val trigger: String? = null,
    val intensity: String? = null,
)

@Serializable
data class RideSample(
    val power: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speed: Double? = null,
    val distance: Double? = null,
    val altitude: Double? = null,
    val grade: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val target: Double? = null,
    val stanceTime: Double? = null,
    val verticalOscillation: Double? = null,
    val stepLength: Double? = null,
    val verticalRatio: Double? = null,
    val stanceTimeBalance: Double? = null,
    val leftRightBalance: Double? = null,
    val smo2: Double? = null,
    val thb: Double? = null,
    val coreTemperature: Double? = null,
    val temperature: Double? = null,
    val respirationRate: Double? = null,
)

@Serializable
data class RunningDynamics(
    val cadence: Double? = null,
    val stanceTime: Double? = null,
    val verticalOscillation: Double? = null,
    val stepLength: Double? = null,
    val verticalRatio: Double? = null,
    val stanceTimeBalance: Double? = null,
)

@Serializable
data class AiNote(
    val id: String,
    val at: Long,
    val text: String,
)

@Serializable
data class RideSummary(
    val id: String,
    val day: String,
    val start: Long = 0L,
    val name: String? = null,
    val workoutId: String? = null,
    val sport: String = "cycling",
    val subSport: String? = null,
    val source: String? = null,
    val onPhone: Boolean = false,
    val hasFit: Boolean? = null,
    val auukiRideId: String? = null,
    val mergedIds: List<String> = emptyList(),
    val hidden: Boolean = false,
    val unreadable: Boolean = false,
    val version: Int = 0,
    val duration: Double = 0.0,
    val movingTime: Double? = null,
    val movingSeconds: Int? = null,
    val distance: Double? = null,
    val elevationGain: Double? = null,
    val avgPower: Double? = null,
    val maxPower: Double? = null,
    val np: Double? = null,
    val intensity: Double? = null,
    val vi: Double? = null,
    val tss: Double? = null,
    val rawTss: Double? = null,
    val loadSource: String? = null,
    val kj: Double? = null,
    val avgHr: Double? = null,
    val maxHr: Double? = null,
    val avgCadence: Double? = null,
    val avgSpeed: Double? = null,
    val ef: Double? = null,
    val decoupling: Double? = null,
    val ftp: Double? = null,
    val weight: Double? = null,
    val lthr: Int? = null,
    val runningPace: Int? = null,
    val rating: Int? = null,
    val rpe: Int? = null,
    val notes: String? = null,
    val aiNotes: List<AiNote> = emptyList(),
    val zoneSeconds: List<Double> = emptyList(),
    val best: Map<Int, Double> = emptyMap(),
    val durability: Map<String, Double> = emptyMap(),
    // Running-specific summary fields
    val gapSpeed: Double? = null,
    val ngp: Double? = null,
    val runDecoupling: Double? = null,
    val bestGap: Map<Int, Double> = emptyMap(),
    val bestPace: Map<Int, Double> = emptyMap(),
    val bestEfforts: Map<Int, Double> = emptyMap(),
    val bestRunPower: Map<Int, Double> = emptyMap(),
    val runPowerDevice: String? = null,
    val dynamics: RunningDynamics? = null,
    val bikeId: String? = null,
    val shoeId: String? = null,
    /** The service a merged load came from, when the kept copy had none ("garmin" / "intervals"). */
    val loadFrom: String? = null,
    /** With which running maths the file was read (RunAnalysis.RUN_VERSION). */
    val runVersion: Int? = null,
    /** How the row was read from its file (FileSummary.FILE_VERSION). */
    val fileVersion: Int? = null,
    /** "none": the service has no readable .fit for it, so it is not asked for again by itself. */
    val fitStatus: String? = null,
)

@Serializable
data class SimpleWorkoutStep(
    val duration: Double,
    val power: Double? = null,
    val powerStart: Double? = null,
    val powerEnd: Double? = null,
    val cadence: Double? = null,
    val ramp: Boolean = false,
    val name: String? = null,
    val text: String? = null,
    val slope: Double? = null,
    /** Metres, for a run's step by distance; [duration] is then an estimate. */
    val distance: Double? = null,
    val messages: List<TextCue> = emptyList(),
)

@Serializable
data class SimpleWorkoutInterval(
    val duration: Double? = null,
    val steps: List<SimpleWorkoutStep> = emptyList(),
    val power: Double? = null,
    val powerStart: Double? = null,
    val powerEnd: Double? = null,
    val cadence: Double? = null,
    val ramp: Boolean = false,
    val name: String? = null,
)

@Serializable
data class SimpleWorkoutMeta(
    val name: String = "Workout",
    val author: String? = null,
    val category: String? = null,
    val description: String = "",
    val sport: String? = null,
    /** The built-in test this workout is (`ramp`, `20min`, `3-12`). */
    val test: String? = null,
)

@Serializable
data class SimpleWorkout(
    val id: String? = null,
    val meta: SimpleWorkoutMeta = SimpleWorkoutMeta(),
    val intervals: List<SimpleWorkoutInterval> = emptyList(),
    val fromFile: Boolean = false,
)

@Serializable
data class EventRoute(
    val name: String = "",
    val polyline: String,
    val elevation: List<Int> = emptyList(),
    val distanceM: Int = 0,
    val climbM: Int? = null,
)

@Serializable
data class TrackCoord(
    val lat: Double,
    val lon: Double,
    val altitude: Double? = null,
)

@Serializable
data class GoalEventData(
    val name: String,
    val priority: String,
    val eventType: String? = null,
    val targetDurationS: Int? = null,
    val targetTss: Int? = null,
    val notes: String? = null,
    val route: EventRoute? = null,
)

@Serializable
data class GoalEvent(
    val id: String,
    val day: String,
    val origin: String = "auuki",
    val name: String,
    val priority: String,
    val eventType: String? = null,
    val targetDurationS: Int? = null,
    val targetTss: Int? = null,
    val notes: String? = null,
    val route: EventRoute? = null,
    val groupRide: String? = null,
)

@Serializable
data class PlanEntry(
    val id: String,
    val day: String,
    val origin: String = "auuki",
    val kind: String? = null,
    val workout: SimpleWorkout? = null,
    val event: GoalEventData? = null,
    val rideId: String? = null,
    val groupRide: String? = null,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
    val dirty: Boolean = false,
)

@Serializable
data class ThresholdValues(
    val ftp: Double? = null,
    val cycling: Double? = null,
    val running: Double? = null,
    val runningPace: Double? = null,
)

@Serializable
data class ThresholdEntry(
    val day: String,
    val ftp: Int? = null,
    val cycling: Int? = null,
    val running: Int? = null,
    val runningPace: Int? = null,
)

@Serializable
data class WellnessDay(
    val id: String? = null,
    val rider: String = "default",
    val day: String,
    val hrv: Double? = null,
    /** Garmin's own balanced range for that night. */
    val hrvBaselineLow: Double? = null,
    val hrvBaselineHigh: Double? = null,
    val rhr: Double? = null,
    val restingHR: Double? = null,
    val sleepSeconds: Double? = null,
    val sleep: Double? = null,
    val sleepScore: Double? = null,
    val bodyBattery: Double? = null,
    val stress: Double? = null,
    val weight: Double? = null,
    val vo2max: Double? = null,
    val readiness: Double? = null,
    val soreness: Double? = null,
    val fatigue: Double? = null,
    val mood: Double? = null,
    val motivation: Double? = null,
    val hydration: Double? = null,
    val steps: Double? = null,
    val spo2: Double? = null,
    val respiration: Double? = null,
    /** Of [sleepSeconds], by stage, in seconds. */
    val sleepDeep: Double? = null,
    val sleepRem: Double? = null,
    val sleepLight: Double? = null,
    /** In percent. */
    val bodyFat: Double? = null,
    /** That night's skin temperature against the rider's own normal, in °C; can be below 0. */
    val skinTempDelta: Double? = null,
    val source: String? = null,
    val fieldSources: Map<String, String> = emptyMap(),
    val updatedAt: Long = 0L,
)

@Serializable
data class DefaultPeriod(
    val from: String,
    val to: String? = null,
    val older: Boolean? = null,
)

@Serializable
data class Bike(
    val id: String,
    val name: String,
    val type: String = "road",
    val isDefault: Boolean = false,
    val startDate: String? = null,
    val initialKm: Double = 0.0,
    val serviceKm: Double? = null,
    val servicedAt: Long? = null,
    val defaults: List<DefaultPeriod> = emptyList(),
    val retiredAt: String? = null,
    val addedAt: String? = null,
    val updatedAt: Long? = null,
)

@Serializable
data class Shoe(
    val id: String,
    val name: String,
    val brand: String? = null,
    val startMeters: Double = 0.0,
    val retireMeters: Double = 700_000.0,
    val isDefault: Boolean = false,
    val defaults: List<DefaultPeriod> = emptyList(),
    val retiredAt: String? = null,
    val addedAt: String? = null,
    val updatedAt: Long? = null,
)

@Serializable
data class MatchInfo(
    val start: Int,
    val end: Int,
    val cost: Int,
)

@Serializable
data class BestWindowValue(
    val seconds: Int,
    val watts: Double?,
)

@Serializable
data class IntervalWindow(
    val start: Int,
    val end: Int,
    val kind: String = "work",
    val label: String? = null,
    val planned: Double? = null,
    val plannedDuration: Int? = null,
    val lap: Boolean = false,
    val avgPower: Double? = null,
    val avgHr: Double? = null,
    val avgCadence: Double? = null,
    val maxPower: Double? = null,
    val np: Double? = null,
    val wbalDrop: Double? = null,
    val onTarget: Double? = null,
    val target: Double? = null,
    val set: Int? = null,
)
