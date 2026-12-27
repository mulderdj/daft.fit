package fit.daft.domain.history

/** The ids of activities that came from a connected service, which can give their files again. */
object ServiceIds {
    /** Best source of the file first. */
    val PREFIXES: List<String> = listOf("garmin-", "coros-", "polar-", "wahoo-", "hammerhead-", "icu-")

    fun isDownloaded(id: String): Boolean = PREFIXES.any { id.startsWith(it) }

    /** The ids a service can give the file of, best source first. */
    fun fileSources(ids: List<String>): List<String> = PREFIXES.flatMap { p -> ids.filter { it.startsWith(p) } }
}
