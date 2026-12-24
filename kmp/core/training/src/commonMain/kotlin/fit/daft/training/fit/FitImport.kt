package fit.daft.training.fit

import fit.daft.fit.FitCodec
import fit.daft.fit.stringOrNull
import fit.daft.training.model.TrainingStrings

/**
 * Pure parsing/deduplication/message helpers from `src/training/fit-import.js`.
 * Persistence adapters live in `:core:storage` (Slice 5).
 */
object FitImport {
    const val SAME_START_MS: Long = 120_000L
    private val EXT_REGEX = Regex("""\.(fit|gpx|tcx)$""", RegexOption.IGNORE_CASE)

    data class ImportResult(
        val added: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
        val unreadable: List<String> = emptyList(),
    ) {
        operator fun plus(other: ImportResult): ImportResult =
            ImportResult(added + other.added, skipped + other.skipped, unreadable + other.unreadable)
    }

    fun baseName(fileName: String): String =
        fileName.replace(EXT_REGEX, "").ifEmpty { "Imported ride" }

    fun workoutName(bytes: ByteArray): String? = try {
        FitCodec.decodeFit(bytes)
            .firstOrNull { it.name == "workout" }
            ?.fields?.stringOrNull("wkt_name")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    fun isDuplicateStart(startMs: Long, existingStarts: Collection<Long>): Boolean =
        existingStarts.any { kotlin.math.abs(it - startMs) < SAME_START_MS }

    /** What the import did; [text] gives the rider's language. */
    fun importMessage(result: ImportResult, text: (String, Map<String, Any?>) -> String = { key, params -> TrainingStrings.get(key, params) }): String {
        fun plural(n: Int, one: String, many: String): String =
            if (n == 1) text(one, emptyMap()) else text(many, mapOf("n" to n))

        if (result.added.isEmpty() && result.skipped.isEmpty() && result.unreadable.isEmpty()) {
            return text("imp.none", emptyMap())
        }
        val parts = ArrayList<String>()
        if (result.added.isNotEmpty()) {
            parts.add(plural(result.added.size, "imp.addedOne", "imp.addedMany"))
        }
        if (result.skipped.isNotEmpty()) {
            parts.add(
                if (result.added.isNotEmpty()) {
                    plural(result.skipped.size, "imp.thereOne", "imp.thereMany")
                } else {
                    plural(result.skipped.size, "imp.noNewOne", "imp.noNewMany")
                },
            )
        }
        if (result.unreadable.isNotEmpty()) {
            parts.add(text("imp.unreadable", mapOf("files" to result.unreadable.joinToString(", "))))
        }
        return parts.joinToString(" ")
    }
}
