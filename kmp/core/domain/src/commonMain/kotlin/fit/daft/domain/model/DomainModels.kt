package fit.daft.domain.model

import kotlinx.serialization.Serializable

/** How a controllable trainer is steered (`src/ble/enums.js` `ControlMode`). */
@Serializable
enum class ControlMode(val wireName: String) {
    ERG("erg"),
    SIM("sim"),
    RESISTANCE("resistance");

    companion object {
        fun fromWire(value: String?): ControlMode? = entries.firstOrNull { it.wireName == value }
    }
}

/** Watch & workout timer lifecycle (`src/activity/enums.js` `TimerStatus`). */
@Serializable
enum class TimerStatus(val wireName: String) {
    STOPPED("stopped"),
    STARTED("started"),
    PAUSED("paused"),
    DONE("done");

    companion object {
        fun fromWire(value: String?): TimerStatus? = entries.firstOrNull { it.wireName == value }
    }
}

/** Sport & venue choice (`src/activity-kind.js`). */
@Serializable
enum class ActivityKind(val wireName: String) {
    RIDE_INDOOR("ride-indoor"),
    RIDE_OUTDOOR("ride-outdoor"),
    RUN_INDOOR("run-indoor"),
    RUN_OUTDOOR("run-outdoor");

    val isRun: Boolean get() = this == RUN_INDOOR || this == RUN_OUTDOOR
    val isIndoor: Boolean get() = this == RIDE_INDOOR || this == RUN_INDOOR

    companion object {
        const val DEFAULT_THRESHOLD_PACE_SEC_PER_KM: Double = 300.0 // 5:00/km

        fun fromWire(value: String?): ActivityKind? = entries.firstOrNull { it.wireName == value }

        fun defaultForSportsChoice(sportsChoice: String?): ActivityKind =
            if (sportsChoice == "running") RUN_OUTDOOR else RIDE_INDOOR

        /** FIT sport/subSport mapping; indoor rides keep default virtualActivity choice. */
        fun fitSportOf(kind: ActivityKind): Pair<String?, String?> = when (kind) {
            RUN_INDOOR -> "running" to "treadmill"
            RUN_OUTDOOR -> "running" to "road"
            RIDE_OUTDOOR -> "cycling" to "road"
            RIDE_INDOOR -> null to null
        }

        /** Picking a run workout switches non-run kinds to `RUN_INDOOR`; ride workouts change nothing. */
        fun kindForWorkout(workout: Workout?, current: ActivityKind): ActivityKind {
            return if (isRunSport(workout?.meta?.sportType) && !current.isRun) RUN_INDOOR else current
        }

        /** "run" in our own and Zwift's files, "running" in FIT files and from the coach. */
        fun isRunSport(sport: String?): Boolean = sport?.trim()?.lowercase().let { it == "run" || it == "running" }

        /** Metres per second for a share of threshold pace (defaults to 300 s/km = 5:00/km). */
        fun speedForShare(share: Double, thresholdPaceSecPerKm: Double?): Double {
            val pace = if (thresholdPaceSecPerKm != null && thresholdPaceSecPerKm.isFinite() && thresholdPaceSecPerKm > 0.0) {
                thresholdPaceSecPerKm
            } else {
                DEFAULT_THRESHOLD_PACE_SEC_PER_KM
            }
            return if (share.isFinite() && share > 0.0) share * 1000.0 / pace else 0.0
        }

        /** Interprets a workout step for a running activity (`src/activity-kind.js` `runStepTargets`). */
        fun runStepTargets(step: WorkoutStep?, thresholdPaceSecPerKm: Double?): RunStepTargets {
            val p = step?.power
            val isShare = p != null && p.isFinite() && p > 0.0 && p <= 5.0
            val slope = step?.slope
            val cad = step?.cadence
            return RunStepTargets(
                speed = if (isShare) speedForShare(p, thresholdPaceSecPerKm) else 0.0,
                incline = if (slope != null && slope.isFinite()) slope else 0.0,
                power = if (p != null && p.isFinite() && p > 5.0) p else 0.0,
                cadence = if (cad != null && cad.isFinite()) cad else 0.0,
            )
        }
    }
}

@Serializable
data class RunStepTargets(
    val speed: Double,
    val incline: Double,
    val power: Double,
    val cadence: Double,
)

@Serializable
data class TextCue(
    val offset: Double,
    val message: String,
    val duration: Double? = null,
)

@Serializable
data class WorkoutStep(
    val duration: Double? = null,
    val power: Double? = null,
    val powerStart: Double? = null,
    val powerEnd: Double? = null,
    val slope: Double? = null,
    val cadence: Double? = null,
    val distance: Double? = null,
    val ramp: Boolean = false,
    val effort: String? = null,
    val name: String? = null,
    val text: String? = null,
    val messages: List<TextCue> = emptyList(),
)

@Serializable
data class WorkoutInterval(
    val duration: Double? = null,
    val power: Double? = null,
    val slope: Double? = null,
    val cadence: Double? = null,
    val ramp: Boolean = false,
    val name: String? = null,
    val steps: List<WorkoutStep> = emptyList(),
)

@Serializable
data class WorkoutMeta(
    val name: String = "Workout",
    val category: String = "",
    val subcategory: String = "",
    val author: String = "",
    val description: String = "",
    val sportType: String = "bike",
    val test: String? = null,
    val duration: Double = 0.0,
    val distance: Double? = null,
)

@Serializable
data class Workout(
    val id: String? = null,
    val meta: WorkoutMeta = WorkoutMeta(),
    val intervals: List<WorkoutInterval> = emptyList(),
    val points: List<CoursePoint>? = null,
    val pointsSimplified: List<CoursePoint>? = null,
)

@Serializable
data class CoursePoint(
    val x: Double,
    val y: Double,
    val r: Double,
    val slope: Double,
    val distance: Double,
    val positionLat: Double? = null,
    val positionLon: Double? = null,
)

@Serializable
data class TrackPointInput(
    val lat: Double,
    val lon: Double,
    val alt: Double? = null,
    val distance: Double? = null,
)

@Serializable
data class Course(
    val meta: WorkoutMeta,
    val points: List<CoursePoint>,
    val pointsSimplified: List<CoursePoint>,
)
