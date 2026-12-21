package fit.daft.feature.training.plan

import fit.daft.domain.model.Workout
import fit.daft.training.history.Season
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.ui.charts.WorkoutProfileBlock

enum class PlanTab(val label: String) {
    CALENDAR("Calendar"),
    LIBRARY("Library"),
    SEASON("Season"),
}

/** Calendar shows one month of days, or the whole year as 12 month cells. */
enum class CalendarMode { DAYS, YEAR }

/** One month in the Year view: planned and done workouts and the month's training load. */
data class YearMonthCell(
    val monthStart: String,
    val planned: Int,
    val done: Int,
    val rides: Int,
    val tss: Double,
    val isCurrent: Boolean,
)

data class CalendarDayCell(
    val day: String,
    val inMonth: Boolean,
    val isToday: Boolean,
    val entries: List<PlanEntry>,
    val rides: List<RideSummary>,
    val totalTss: Double,
    val status: String? = null,
    val hasGoalEvent: Boolean = false,
    val hasIntervalsOrigin: Boolean = false,
)

data class LibraryWorkoutItem(
    val id: String,
    val workout: Workout,
    val isBuiltIn: Boolean,
    val category: String,
    val durationSec: Int,
    val estimatedTss: Double?,
    val blocks: List<WorkoutProfileBlock>,
)

data class SeasonWeekBar(
    val weekStart: String,
    val phase: Season.WeekPhase,
    val plannedTss: Double,
    val actualTss: Double,
)

data class PlanUiState(
    val loading: Boolean = false,
    val activeTab: PlanTab = PlanTab.CALENDAR,
    val today: String = "2026-01-01",
    val visibleMonthAnchor: String = "2026-01-01",
    val calendarCells: List<CalendarDayCell> = emptyList(),
    val calendarMode: CalendarMode = CalendarMode.DAYS,
    val yearMonths: List<YearMonthCell> = emptyList(),
    val selectedDay: String? = null,
    val dayEntries: List<PlanEntry> = emptyList(),
    val dayRides: List<RideSummary> = emptyList(),
    val libraryQuery: String = "",
    val selectedCategory: String = "All",
    val categories: List<String> = listOf("All"),
    val libraryWorkouts: List<LibraryWorkoutItem> = emptyList(),
    val editingWorkout: Workout? = null,
    val goalEvents: List<GoalEvent> = emptyList(),
    val seasonWeeks: List<SeasonWeekBar> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)
