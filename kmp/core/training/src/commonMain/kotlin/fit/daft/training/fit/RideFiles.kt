package fit.daft.training.fit

/**
 * Pure-Kotlin port of `src/training/ride-files.js`.
 */
object RideFiles {
    const val IMPORTED_FIT: String = "imported-fit"
    const val GARMIN: String = "garmin"

    fun isRecordedHere(source: String?): Boolean =
        source.isNullOrEmpty()
}
