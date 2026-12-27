package fit.daft.feature.training.plan

import fit.daft.domain.model.Workout
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.ui.charts.CourseProfilePoint
import fit.daft.ui.charts.WorkoutProfileBlock

enum class PlanTab {
    CALENDAR,
    LIBRARY,
}

/** Calendar shows days (a week list on a phone, else a month grid), or a whole year as a heatmap. */
enum class CalendarMode { DAYS, YEAR }

/** The Library's switch: structured workouts or routes to ride. */
enum class LibraryKind { WORKOUTS, ROUTES }

/** The Library's rides, runs or both. */
enum class LibrarySport {
    ALL, RIDES, RUNS;

    fun takes(run: Boolean): Boolean = this == ALL || (this == RUNS) == run
}

/** Duration bands of the Library filter, in seconds (web `workout-list.js`). */
enum class DurationBand(val range: IntRange) {
    ANY(0..Int.MAX_VALUE),
    SHORT(0..45 * 60),
    MEDIUM(45 * 60 + 1..75 * 60),
    LONG(75 * 60 + 1..Int.MAX_VALUE),
}

data class LibraryWorkoutItem(
    val id: String,
    val workout: Workout,
    val isBuiltIn: Boolean,
    val category: String,
    val durationSec: Int,
    val estimatedTss: Double?,
    val blocks: List<WorkoutProfileBlock>,
    /** A route's height profile; empty for a workout. */
    val route: List<CourseProfilePoint> = emptyList(),
    /** About how far a run goes; null for a ride. */
    val runMeters: Double? = null,
) {
    val isRun: Boolean get() = runMeters != null
    val isRoute: Boolean get() = route.isNotEmpty()
}

/** A short message in the rider's language, with a way back when there is one. */
data class PlanNotice(
    val key: String,
    val params: Map<String, String> = emptyMap(),
    /** A day named in the message, shown the rider's way as `{day}`. */
    val day: String? = null,
    val undo: PlanIntent? = null,
)

data class PlanUiState(
    val loading: Boolean = false,
    val activeTab: PlanTab = PlanTab.CALENDAR,
    val today: String = "2026-01-01",
    /** The day whose week, month or year is in view. */
    val anchor: String = "2026-01-01",
    /** Counts the jumps, so the week list also moves for a second jump to the same day. */
    val anchorJumps: Int = 0,
    val calendarMode: CalendarMode = CalendarMode.DAYS,
    val ftp: Double = 250.0,
    /** Running threshold pace, seconds per km; null until the rider sets it. */
    val thresholdPace: Double? = null,
    /** Planned workouts and goal events by day. */
    val planByDay: Map<String, List<PlanEntry>> = emptyMap(),
    /** The activities that count, by day, with their effective load. */
    val ridesByDay: Map<String, List<RideSummary>> = emptyMap(),
    val goalEvents: List<GoalEvent> = emptyList(),
    val selectedDay: String? = null,
    /** The day window opens with the form for a new goal. */
    val addingGoal: Boolean = false,
    val dayEntries: List<PlanEntry> = emptyList(),
    /** The selected day's activities, the hidden ones included. */
    val dayRides: List<RideSummary> = emptyList(),
    val libraryKind: LibraryKind = LibraryKind.WORKOUTS,
    val librarySport: LibrarySport = LibrarySport.ALL,
    val libraryQuery: String = "",
    /** `null` for every category. */
    val selectedCategory: String? = null,
    val categories: List<String> = emptyList(),
    val durationBand: DurationBand = DurationBand.ANY,
    /** The Library as filtered. */
    val libraryWorkouts: List<LibraryWorkoutItem> = emptyList(),
    /** Every workout that can be planned, for the day window's own search. */
    val allWorkouts: List<LibraryWorkoutItem> = emptyList(),
    val hasRoutes: Boolean = false,
    val editingWorkout: Workout? = null,
    val notice: PlanNotice? = null,
    val errorMessage: String? = null,
)
