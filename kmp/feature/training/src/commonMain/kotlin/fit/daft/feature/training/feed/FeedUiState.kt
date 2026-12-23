package fit.daft.feature.training.feed

import fit.daft.training.fit.FitImport
import fit.daft.training.history.Progress
import fit.daft.training.history.Readiness
import fit.daft.training.history.RidePreview
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary

enum class FeedSportFilter(val label: String) {
    ALL("All"),
    CYCLING("Cycling"),
    RUNNING("Running"),
    OTHER("Other"),
}

data class FeedRideItem(
    val summary: RideSummary,
    val effectiveTss: Double,
    val loadSource: String,
    val isExternal: Boolean,
    val isHidden: Boolean,
    val preview: RidePreview.RidePreviewData? = null,
    val gearLabel: String? = null,
)

/** One row of the Feed's Next up card: a planned workout or the next goal event. */
data class FeedNextUp(
    val day: String,
    val title: String?,
    val tss: Int? = null,
    val goalPriority: String? = null,
)

data class FeedUiState(
    val loading: Boolean = false,
    val today: String = "2026-01-01",
    val readiness: Readiness.ReadinessVerdict? = null,
    val todayPlanned: PlanEntry? = null,
    /** This week so far against the same days of last week (week card). */
    val week: Progress.WeekCompare? = null,
    val weekNotes: List<String> = emptyList(),
    val nextUp: List<FeedNextUp> = emptyList(),
    val sportFilter: FeedSportFilter = FeedSportFilter.ALL,
    val searchQuery: String = "",
    val showHidden: Boolean = false,
    val rides: List<FeedRideItem> = emptyList(),
    val totalCount: Int = 0,
    /** Health data came in at some time (from Garmin, or by hand). */
    val hasWellness: Boolean = true,
    val todayHard: Boolean = false,
    /** What the last import did; [importing] while files are read: how many are done, and of how many. */
    val imported: FitImport.ImportResult? = null,
    val importing: Pair<Int, Int>? = null,
    val errorMessage: String? = null,
)
