package fit.daft.feature.training.feed

sealed interface FeedIntent {
    data object Refresh : FeedIntent
    data class SetSportFilter(val filter: FeedSportFilter) : FeedIntent
    data class SetSearchQuery(val query: String) : FeedIntent
    data object ToggleShowHidden : FeedIntent
    data class HideRide(val id: String, val hidden: Boolean) : FeedIntent
    data class DeleteRide(val item: FeedRideItem) : FeedIntent
    data class ImportActivityFile(val fileName: String, val bytes: ByteArray) : FeedIntent
    data object DismissMessage : FeedIntent
}
