package fit.daft.domain.workouts

import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import kotlin.math.roundToInt

/** Writes a workout as a `.zwo` file (`src/workouts/zwo.js` `write` of `fromInterval`), read back by [ZwoParser]. */
object ZwoWriter {
    fun write(workout: Workout): String = buildString {
        val m = workout.meta
        append("<workout_file>\n")
        fun tag(name: String, value: String) = append("    <$name>${escape(value)}</$name>\n")
        tag("author", m.author.ifBlank { "DAFT.fit" })
        tag("name", m.name)
        tag("category", m.category)
        tag("subcategory", m.subcategory)
        tag("description", m.description)
        tag("sportType", m.sportType.ifBlank { "bike" })
        append("    <workout>\n")
        for (iv in workout.intervals) append("        ${element(iv, workout.isRun)}\n")
        append("    </workout>\n</workout_file>\n")
    }

    private fun element(iv: WorkoutInterval, run: Boolean): String {
        val first = iv.steps.firstOrNull()
        val from = first?.powerStart ?: first?.power ?: iv.power
        val to = iv.steps.lastOrNull()?.let { it.powerEnd ?: it.power } ?: from
        val duration = iv.duration ?: iv.steps.sumOf { it.duration ?: 0.0 }
        val name = when {
            from == null || to == null || from == to -> "SteadyState"
            from < to -> "Warmup"
            else -> "Cooldown"
        }
        val attrs = buildList {
            add("Duration" to duration.roundToInt().toString())
            // Only DAFT.fit reads it; other apps get the estimated time.
            iv.steps.sumOf { it.distance ?: 0.0 }.takeIf { run && it > 0.0 }?.let { add("Distance" to number(it)) }
            if (name == "SteadyState") {
                from?.let { add("Power" to number(it)) }
            } else {
                add("PowerLow" to number(from!!))
                add("PowerHigh" to number(to!!))
            }
            (first?.cadence ?: iv.cadence)?.let { add("Cadence" to it.roundToInt().toString()) }
            (first?.slope ?: iv.slope)?.let { add("Slope" to number(it)) }
        }.joinToString("") { (k, v) -> " $k=\"$v\"" }
        // A cue's offset counts from the start of its own step; in the file it counts from the interval.
        var at = 0.0
        val cues = StringBuilder()
        for (step in iv.steps) {
            for (c in step.messages) cues.append("<textevent timeoffset=\"${(at + c.offset).roundToInt()}\" message=\"${escape(c.message)}\" />")
            at += step.duration ?: 0.0
        }
        return if (cues.isEmpty()) "<$name$attrs />" else "<$name$attrs>$cues</$name>"
    }

    private fun number(v: Double): String = ((v * 1000).roundToInt() / 1000.0).toString().removeSuffix(".0")

    private fun escape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
