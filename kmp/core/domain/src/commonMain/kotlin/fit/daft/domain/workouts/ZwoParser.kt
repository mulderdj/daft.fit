package fit.daft.domain.workouts

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.TextCue
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import kotlin.math.floor
import kotlin.math.max

/**
 * Pure-Kotlin Zwift `.zwo` workout parser ported from `src/workouts/zwo.js`.
 */
object ZwoParser {
    const val RAMP_SLICE_SECONDS: Double = 10.0

    fun readToInterval(xmlString: String): Workout {
        val root = SimpleXmlParser.parse(xmlString)
        if (!root.localName.equals("workout_file", ignoreCase = true)) {
            throw XmlParseException("Root element must be <workout_file>, got <${root.rawName}>")
        }

        val author = childText(root, "author").ifEmpty { "Unknown" }
        val name = childText(root, "name").ifEmpty { "Unknown" }
        val description = childText(root, "description")
        val category = childText(root, "category")
        val subcategory = childText(root, "subcategory")
        val sportType = childText(root, "sportType").ifEmpty { "bike" }

        val workoutNode = root.firstChildIgnoreCase("workout")
        val intervals = ArrayList<WorkoutInterval>()

        if (workoutNode != null) {
            for (el in workoutNode.children) {
                when (el.localName.lowercase()) {
                    "warmup" -> intervals.add(parseRampElement(el))
                    "cooldown" -> intervals.add(parseRampElement(el))
                    "ramp" -> intervals.add(parseRampElement(el))
                    "steadystate" -> intervals.add(parseSteadyState(el))
                    "intervalst" -> intervals.addAll(parseIntervalsT(el))
                    "freeride" -> intervals.add(parseFreeRide(el))
                    "maxeffort" -> intervals.add(parseMaxEffort(el))
                }
            }
        }

        val totalDuration = intervals.sumOf { it.duration ?: 0.0 }
        return Workout(
            meta = WorkoutMeta(
                name = name,
                author = author,
                description = description,
                category = category,
                subcategory = subcategory,
                sportType = sportType,
                duration = totalDuration,
            ),
            intervals = intervals,
        )
    }

    private fun childText(parent: XmlNode, tag: String): String =
        parent.firstChildIgnoreCase(tag)?.text?.trim() ?: ""

    private fun attrDouble(el: XmlNode, name: String): Double? =
        el.attrIgnoreCase(name)?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun readChildTextEvents(el: XmlNode): List<RawTextEvent> {
        val out = ArrayList<RawTextEvent>()
        for (child in el.children) {
            if (child.localName.equals("textevent", ignoreCase = true)) {
                val offset = attrDouble(child, "timeoffset") ?: attrDouble(child, "TimeOffset") ?: continue
                val message = child.attrIgnoreCase("message") ?: child.attrIgnoreCase("Message") ?: ""
                val duration = attrDouble(child, "duration") ?: attrDouble(child, "Duration")
                out.add(RawTextEvent(offset = offset, message = message, duration = duration))
            }
        }
        return out
    }

    private data class RawTextEvent(val offset: Double, val message: String, val duration: Double?)

    private fun attachTextEvents(intervals: List<WorkoutInterval>, events: List<RawTextEvent>): List<WorkoutInterval> {
        if (events.isEmpty()) return intervals
        var cursor = 0.0
        return intervals.map { iv ->
            val nextSteps = iv.steps.map { step ->
                val dur = step.duration ?: return@map step
                val start = cursor
                val end = start + dur
                cursor = end
                val cues = ArrayList<TextCue>()
                for (ev in events) {
                    if (ev.offset >= start && ev.offset < end) {
                        cues.add(TextCue(offset = ev.offset - start, message = ev.message, duration = ev.duration))
                    }
                }
                if (cues.isEmpty()) step else step.copy(messages = cues)
            }
            iv.copy(steps = nextSteps)
        }
    }

    private fun parseRampElement(el: XmlNode): WorkoutInterval {
        val duration = attrDouble(el, "Duration") ?: 1.0
        val low = attrDouble(el, "PowerLow") ?: attrDouble(el, "Power") ?: 0.0
        val high = attrDouble(el, "PowerHigh") ?: attrDouble(el, "Power") ?: 0.0
        val cadence = attrDouble(el, "Cadence")
        val cadenceLow = attrDouble(el, "CadenceLow")
        val cadenceHigh = attrDouble(el, "CadenceHigh")

        val sliceCount = max(1, floor(duration / RAMP_SLICE_SECONDS).toInt())
        val baseDur = if (sliceCount == 1) duration else RAMP_SLICE_SECONDS
        val remainder = if (sliceCount == 1) 0.0 else duration - sliceCount * RAMP_SLICE_SECONDS

        val steps = ArrayList<WorkoutStep>(sliceCount)
        for (i in 0 until sliceCount) {
            val ratio = if (sliceCount > 1) i.toDouble() / (sliceCount - 1) else 0.0
            val power = jsRoundDecimals(low + (high - low) * ratio, 2)
            val stepDur = if (i == sliceCount - 1) baseDur + remainder else baseDur
            val stepCad = if (cadenceLow != null && cadenceHigh != null) {
                jsRoundInt(cadenceLow + (cadenceHigh - cadenceLow) * ratio).toDouble()
            } else {
                cadence
            }
            steps.add(WorkoutStep(duration = stepDur, power = power, cadence = stepCad))
        }
        val iv = WorkoutInterval(duration = duration, steps = steps)
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }

    private fun parseSteadyState(el: XmlNode): WorkoutInterval {
        val duration = attrDouble(el, "Duration") ?: 1.0
        val cadenceAttr = attrDouble(el, "Cadence")
        val cadLow = attrDouble(el, "CadenceLow")
        val cadHigh = attrDouble(el, "CadenceHigh")
        val cadence = cadenceAttr ?: listOfNotNull(cadLow, cadHigh)
            .takeIf { it.isNotEmpty() }
            ?.let { jsRoundInt(it.average()).toDouble() }

        val powerAttr = attrDouble(el, "Power")
        val pLow = attrDouble(el, "PowerLow")
        val pHigh = attrDouble(el, "PowerHigh")
        val slopeAttr = attrDouble(el, "Slope")
        val power = powerAttr ?: listOfNotNull(pLow, pHigh)
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?: 0.0
        val slope = if (powerAttr == null && pLow == null && pHigh == null && slopeAttr == null) 0.0 else slopeAttr

        val step = WorkoutStep(duration = duration, power = power, slope = slope, cadence = cadence)
        val iv = WorkoutInterval(duration = duration, steps = listOf(step))
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }

    private fun parseIntervalsT(el: XmlNode): List<WorkoutInterval> {
        val repeat = (attrDouble(el, "Repeat") ?: 1.0).toInt().coerceAtLeast(1)
        val onDuration = attrDouble(el, "OnDuration") ?: 0.0
        val offDuration = attrDouble(el, "OffDuration") ?: 0.0
        val onPower = attrDouble(el, "OnPower") ?: 0.0
        val offPower = attrDouble(el, "OffPower") ?: 0.0
        val cadenceOn = attrDouble(el, "Cadence")
        val cadenceOff = attrDouble(el, "CadenceResting")

        val expanded = ArrayList<WorkoutInterval>(repeat * 2)
        repeat(repeat) {
            expanded.add(
                WorkoutInterval(
                    duration = onDuration,
                    steps = listOf(WorkoutStep(duration = onDuration, power = onPower, cadence = cadenceOn)),
                ),
            )
            if (offDuration > 0.0) {
                expanded.add(
                    WorkoutInterval(
                        duration = offDuration,
                        steps = listOf(WorkoutStep(duration = offDuration, power = offPower, cadence = cadenceOff)),
                    ),
                )
            }
        }
        return attachTextEvents(expanded, readChildTextEvents(el))
    }

    private fun parseFreeRide(el: XmlNode): WorkoutInterval {
        val duration = attrDouble(el, "Duration") ?: 1.0
        val cadence = attrDouble(el, "Cadence")
        val step = WorkoutStep(duration = duration, slope = 0.0, power = 0.0, cadence = cadence)
        val iv = WorkoutInterval(duration = duration, steps = listOf(step))
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }

    private fun parseMaxEffort(el: XmlNode): WorkoutInterval {
        val duration = attrDouble(el, "Duration") ?: 1.0
        val cadence = attrDouble(el, "Cadence")
        val step = WorkoutStep(duration = duration, slope = 0.0, power = 0.0, cadence = cadence)
        val iv = WorkoutInterval(duration = duration, steps = listOf(step))
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }
}
