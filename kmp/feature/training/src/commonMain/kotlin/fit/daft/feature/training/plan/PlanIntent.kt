package fit.daft.feature.training.plan

import fit.daft.domain.model.Workout
import fit.daft.training.model.GoalEventData

sealed interface PlanIntent {
    data object Refresh : PlanIntent
    data class SelectTab(val tab: PlanTab) : PlanIntent
    data class NavigateMonth(val deltaMonths: Int) : PlanIntent
    /** Jump straight to the month starting [monthStart] (`yyyy-MM-01`) and show its days. */
    data class JumpToMonth(val monthStart: String) : PlanIntent
    data class SetCalendarMode(val mode: CalendarMode) : PlanIntent
    data class SelectDay(val day: String?) : PlanIntent
    data class ScheduleWorkout(val day: String, val workout: Workout) : PlanIntent
    data class RescheduleEntry(val entryId: String, val newDay: String) : PlanIntent
    data class MarkEntryDone(val entryId: String, val rideId: String? = null) : PlanIntent
    data class DeletePlanEntry(val entryId: String) : PlanIntent
    data class SetLibraryQuery(val query: String) : PlanIntent
    data class SetLibraryCategory(val category: String) : PlanIntent
    data class ImportWorkoutFile(val fileName: String, val bytes: ByteArray) : PlanIntent
    data class OpenWorkoutEditor(val workout: Workout?) : PlanIntent
    data class SaveCustomWorkout(val workout: Workout) : PlanIntent
    data class DeleteCustomWorkout(val workoutId: String) : PlanIntent
    data class SaveGoalEvent(
        val day: String,
        val data: GoalEventData,
        val existingEntryId: String? = null,
    ) : PlanIntent
    data class DeleteGoalEvent(val entryId: String) : PlanIntent
    data object DismissMessage : PlanIntent
}
