package fit.daft.feature.training.feed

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

data class FeedUiState(
    val loading: Boolean = false,
    val today: String = "2026-01-01",
    val readiness: Readiness.ReadinessVerdict? = null,
    val todayPlanned: PlanEntry? = null,
    val sportFilter: FeedSportFilter = FeedSportFilter.ALL,
    val searchQuery: String = "",
    val showHidden: Boolean = false,
    val rides: List<FeedRideItem> = emptyList(),
    val totalCount: Int = 0,
    val importStatusMessage: String? = null,
    val errorMessage: String? = null,
)
