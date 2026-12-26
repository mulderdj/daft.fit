package fit.daft.training.history

import fit.daft.training.model.RideSummary

/**
 * The short trips a phone or watch notices by itself, which reach the app through Health Connect.
 * They start out hidden, so they don't count either, until the rider shows one. What the rider
 * recorded here or on a bike computer is never small.
 */
object SmallActivities {
    private const val MIN_SECONDS = 600.0
    private const val MIN_RIDE_METERS = 5_000.0
    private const val MIN_FOOT_METERS = 2_000.0

    fun isSmall(s: RideSummary): Boolean {
        if (s.source != "healthconnect") return false
        if (s.duration < MIN_SECONDS) return true
        val sport = s.sport.lowercase()
        val least = when {
            Merge.isCycling(s) -> MIN_RIDE_METERS
            listOf("run", "walk", "hik").any { it in sport } -> MIN_FOOT_METERS
            else -> return false
        }
        // without a distance (indoors) only the time says anything
        return s.distance?.let { it > 0 && it < least } == true
    }
}
