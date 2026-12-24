package fit.daft.training.model

/**
 * Port of `src/training/sports.js`.
 */
object Sports {
    val FAMILIES: List<String> = listOf("cycling", "running", "other")

    val FAMILY_NAMES: Map<String, String> = mapOf(
        "cycling" to "Cycling",
        "running" to "Running",
        "other" to "Other",
    )

    val FAMILY_TOKENS: Map<String, String> = mapOf(
        "cycling" to "--accent",
        "running" to "--good",
        "other" to "--muted",
    )

    private val SUB_NAMES: Map<String, Set<String>> = mapOf(
        "cycling" to setOf("road", "gravel", "mtb", "cx", "track", "virtual", "indoor", "ebike"),
        "running" to setOf("road", "trail", "track", "treadmill", "virtual"),
    )

    private val INDOOR: Set<String> = setOf("virtual", "indoor", "treadmill")
    private val PACE_NOT_COMPARABLE: Set<String> = setOf("trail", "treadmill", "virtual")
    private val OWN_RIDE_PREFIX = Regex("""^(garmin|icu|fit)-""")
    private val RUN_REGEX = Regex("run")

    fun familyOf(sport: String?): String {
        if (sport.isNullOrEmpty()) return "cycling"
        val lower = sport.lowercase()
        if (lower == "cycling") return "cycling"
        return if (RUN_REGEX.containsMatchIn(lower)) "running" else "other"
    }

    fun familyOf(summary: RideSummary?): String = familyOf(summary?.sport)

    private fun ownRide(summary: RideSummary?): Boolean =
        summary?.source.isNullOrEmpty() && !OWN_RIDE_PREFIX.containsMatchIn(summary?.id.orEmpty())

    fun subSportOf(summary: RideSummary?): String? {
        if (!summary?.subSport.isNullOrEmpty()) return summary.subSport
        return if (familyOf(summary) == "cycling" && ownRide(summary)) "indoor" else null
    }

    fun subSportName(summary: RideSummary?): String {
        val sub = subSportOf(summary) ?: return ""
        val family = familyOf(summary)
        return if (SUB_NAMES[family]?.contains(sub) == true) {
            TrainingStrings.get("sport.sub.$family.$sub")
        } else {
            ""
        }
    }

    fun isIndoor(summary: RideSummary?): Boolean = INDOOR.contains(subSportOf(summary).orEmpty())

    fun isWhere(summary: RideSummary?, where: String = "all"): Boolean =
        when (where) {
            "all" -> true
            "indoor" -> isIndoor(summary)
            else -> !isIndoor(summary)
        }

    fun paceComparable(summary: RideSummary?): Boolean =
        familyOf(summary) == "running" && !PACE_NOT_COMPARABLE.contains(subSportOf(summary).orEmpty())
}
