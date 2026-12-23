package fit.daft.domain.model

/** Which sports the rider uses the app for; with one, the other's cards and settings are hidden (`src/sports-choice.js`). */
enum class SportsChoice(val id: String) {
    CYCLING("cycling"),
    RUNNING("running"),
    BOTH("both"),
    ;

    val cycling: Boolean get() = this != RUNNING
    val running: Boolean get() = this != CYCLING

    /** The activity types to offer; [current] stays in the list even when its sport is hidden. */
    fun kinds(current: ActivityKind? = null): List<ActivityKind> =
        ActivityKind.entries.filter { it == current || if (it.isRun) running else cycling }

    companion object {
        /** The web app's storage key. */
        const val KEY: String = "sports"
        fun of(id: String?): SportsChoice = entries.firstOrNull { it.id == id } ?: BOTH
    }
}
