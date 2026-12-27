package fit.daft.feature.training.plan

import fit.daft.domain.model.Workout
import fit.daft.training.model.GoalEventData

sealed interface PlanIntent {
    data object Refresh : PlanIntent
    data class SelectTab(val tab: PlanTab) : PlanIntent
    /** Bring [day] into view: its week, month or year. */
    data class JumpToDay(val day: String) : PlanIntent
    /** The week list was scrolled to [day]; nothing has to move. */
    data class ScrolledTo(val day: String) : PlanIntent
    /** A month from the Year view: its days. */
    data class OpenMonth(val monthStart: String) : PlanIntent
    data class SetCalendarMode(val mode: CalendarMode) : PlanIntent
    data class SelectDay(val day: String?, val addGoal: Boolean = false) : PlanIntent
    data class ScheduleWorkout(val day: String, val workout: Workout) : PlanIntent
    data class RescheduleEntry(val entryId: String, val newDay: String) : PlanIntent
    data class MarkEntryDone(val entryId: String, val rideId: String? = null) : PlanIntent
    data class SetRideHidden(val rideId: String, val hidden: Boolean) : PlanIntent
    data class DeleteRide(val rideId: String) : PlanIntent
    /** How hard it was, 1 to 10; `null` takes the rating away. */
    data class RateRide(val rideId: String, val rpe: Int?) : PlanIntent
    data class DeletePlanEntry(val entryId: String) : PlanIntent
    data class SetLibraryQuery(val query: String) : PlanIntent
    data class SetLibraryCategory(val category: String?) : PlanIntent
    data class SetLibrarySport(val sport: LibrarySport) : PlanIntent
    data class SetLibraryKind(val kind: LibraryKind) : PlanIntent
    data class SetDurationBand(val band: DurationBand) : PlanIntent
    data class ImportWorkoutFile(val fileName: String, val bytes: ByteArray) : PlanIntent
    data class OpenWorkoutEditor(val workout: Workout?) : PlanIntent
    data class SaveCustomWorkout(val workout: Workout) : PlanIntent
    data class DeleteCustomWorkout(val workoutId: String) : PlanIntent
    data class SaveGoalEvent(
        val day: String,
        val data: GoalEventData,
        val existingEntryId: String? = null,
    ) : PlanIntent
    data object DismissMessage : PlanIntent
}
