package fit.daft.domain.workouts

import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.ActivityKind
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
        val run = ActivityKind.isRunSport(sportType)
        // A run's file can count in metres: all of it (durationType), or one step (our own Distance).
        val meters = run && childText(root, "durationType").equals("distance", ignoreCase = true)

        val workoutNode = root.firstChildIgnoreCase("workout")
        val intervals = ArrayList<WorkoutInterval>()

        if (workoutNode != null) {
            for (el in workoutNode.children) {
                when (el.localName.lowercase()) {
                    "warmup" -> intervals.add(parseRampElement(el, run, meters))
                    "cooldown" -> intervals.add(parseRampElement(el, run, meters))
                    "ramp" -> intervals.add(parseRampElement(el, run, meters))
                    "steadystate" -> intervals.add(parseSteadyState(el, run, meters))
                    "intervalst" -> intervals.addAll(parseIntervalsT(el, run, meters))
                    "freeride" -> intervals.add(parseFreeRide(el, run, meters))
                    "maxeffort" -> intervals.add(parseMaxEffort(el, run, meters))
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

    /** How long a step is: its seconds and, when it goes by distance, its metres (then the seconds are an estimate). */
    private class Length(val duration: Double, val distance: Double?)

    private fun lengthOf(el: XmlNode, prefix: String, share: Double?, run: Boolean, meters: Boolean, orElse: Double): Length {
        val value = attrDouble(el, "${prefix}Duration")
        val own = if (run) attrDouble(el, "${prefix}Distance")?.takeIf { it > 0.0 } else null
        val distance = own ?: value?.takeIf { meters && it > 0.0 }
        if (distance == null) return Length(value ?: orElse, null)
        return Length(value?.takeIf { own != null && !meters && it > 0.0 } ?: secondsForDistance(distance, share, null), distance)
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

    private fun parseRampElement(el: XmlNode, run: Boolean, meters: Boolean): WorkoutInterval {
        val low = attrDouble(el, "PowerLow") ?: attrDouble(el, "Power") ?: 0.0
        val high = attrDouble(el, "PowerHigh") ?: attrDouble(el, "Power") ?: 0.0
        val length = lengthOf(el, "", (low + high) / 2.0, run, meters, 1.0)
        val duration = length.duration
        // On a bike a slope takes the trainer out of ERG, so a ramp there keeps to its power.
        val slope = if (run) attrDouble(el, "Slope") else null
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
            // By distance, every slice is as long as the next.
            val stepDur = if (length.distance != null) duration / sliceCount else if (i == sliceCount - 1) baseDur + remainder else baseDur
            val stepCad = if (cadenceLow != null && cadenceHigh != null) {
                jsRoundInt(cadenceLow + (cadenceHigh - cadenceLow) * ratio).toDouble()
            } else {
                cadence
            }
            steps.add(WorkoutStep(duration = stepDur, power = power, slope = slope, cadence = stepCad, distance = length.distance?.div(sliceCount)))
        }
        val iv = WorkoutInterval(duration = duration, steps = steps)
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }

    private fun parseSteadyState(el: XmlNode, run: Boolean, meters: Boolean): WorkoutInterval {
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

        val length = lengthOf(el, "", power, run, meters, 1.0)
        val duration = length.duration
        val step = WorkoutStep(duration = duration, power = power, slope = slope, cadence = cadence, distance = length.distance)
        val iv = WorkoutInterval(duration = duration, steps = listOf(step))
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }

    private fun parseIntervalsT(el: XmlNode, run: Boolean, meters: Boolean): List<WorkoutInterval> {
        val repeat = (attrDouble(el, "Repeat") ?: 1.0).toInt().coerceAtLeast(1)
        val onPower = attrDouble(el, "OnPower") ?: 0.0
        val offPower = attrDouble(el, "OffPower") ?: 0.0
        val on = lengthOf(el, "On", onPower, run, meters, 0.0)
        val off = lengthOf(el, "Off", offPower, run, meters, 0.0)
        val onDuration = on.duration
        val offDuration = off.duration
        val onSlope = if (run) attrDouble(el, "Slope") else null
        val cadenceOn = attrDouble(el, "Cadence")
        val cadenceOff = attrDouble(el, "CadenceResting")

        val expanded = ArrayList<WorkoutInterval>(repeat * 2)
        repeat(repeat) {
            expanded.add(
                WorkoutInterval(
                    duration = onDuration,
                    steps = listOf(WorkoutStep(duration = onDuration, power = onPower, slope = onSlope, cadence = cadenceOn, distance = on.distance)),
                ),
            )
            if (offDuration > 0.0) {
                expanded.add(
                    WorkoutInterval(
                        duration = offDuration,
                        steps = listOf(WorkoutStep(duration = offDuration, power = offPower, cadence = cadenceOff, distance = off.distance)),
                    ),
                )
            }
        }
        return attachTextEvents(expanded, readChildTextEvents(el))
    }

    private fun parseFreeRide(el: XmlNode, run: Boolean, meters: Boolean): WorkoutInterval {
        val length = lengthOf(el, "", null, run, meters, 1.0)
        val duration = length.duration
        val cadence = attrDouble(el, "Cadence")
        val step = WorkoutStep(duration = duration, slope = 0.0, power = 0.0, cadence = cadence, distance = length.distance)
        val iv = WorkoutInterval(duration = duration, steps = listOf(step))
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }

    private fun parseMaxEffort(el: XmlNode, run: Boolean, meters: Boolean): WorkoutInterval {
        val length = lengthOf(el, "", null, run, meters, 1.0)
        val duration = length.duration
        val cadence = attrDouble(el, "Cadence")
        val step = WorkoutStep(duration = duration, slope = 0.0, power = 0.0, cadence = cadence, distance = length.distance)
        val iv = WorkoutInterval(duration = duration, steps = listOf(step))
        return attachTextEvents(listOf(iv), readChildTextEvents(el)).first()
    }
}
