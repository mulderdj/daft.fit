package fit.daft.domain.workouts

import fit.daft.domain.math.formatJsNumber
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.Workout
import kotlin.math.max

/**
 * Converts `.erg`, `.mrc`, and intervals.icu `.txt` workout files into Zwift
 * `.zwo` XML, ported from `src/workouts/formats.js`.
 */
object WorkoutFormats {
    val TEXT_EXTENSIONS: List<String> = listOf("zwo", "xml", "erg", "mrc", "txt", "gpx", "tcx")
    val BINARY_EXTENSIONS: List<String> = listOf("fit")
    val EXTENSIONS: List<String> = TEXT_EXTENSIONS + BINARY_EXTENSIONS

    private val ZONE_MIDPOINTS: Map<String, Double> = mapOf(
        "z1" to 0.50,
        "z2" to 0.65,
        "z3" to 0.83,
        "z4" to 0.98,
        "z5" to 1.13,
        "z6" to 1.35,
        "z7" to 1.60,
    )

    private data class Cue(val offset: Double, val text: String)
    private data class Segment(
        var start: Double = 0.0,
        var duration: Double,
        val from: Double,
        val to: Double,
        val cadence: Double = 0.0,
        val distance: Double? = null,
        val messages: MutableList<Cue> = mutableListOf(),
    )

    fun extensionOf(filename: String): String {
        val parts = filename.lowercase().split('.')
        return if (parts.size > 1) parts.last() else ""
    }

    fun isSupported(filename: String): Boolean = extensionOf(filename) in EXTENSIONS
    fun isBinary(filename: String): Boolean = extensionOf(filename) in BINARY_EXTENSIONS

    fun workoutTitleFromFilename(filename: String): String {
        val stem = filename
            .replace(Regex("""\.[^.]+$"""), "")
            .replace(Regex("""[_-]+"""), " ")
            .trim()
        return stem.ifEmpty { "Workout" }
    }

    private fun escapeXmlAttr(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun formatPower(value: Double): String = formatJsNumber(jsRoundDecimals(value, 3))

    private fun formatSegmentXml(seg: Segment): String {
        val duration = jsRoundInt(seg.duration)
        if (duration <= 0) return ""
        val cadenceAttr = if (seg.cadence > 0.0) " Cadence=\"${jsRoundInt(seg.cadence)}\"" else ""
        val cuesXml = seg.messages.joinToString("") { cue ->
            "<textevent timeoffset=\"${max(0, jsRoundInt(cue.offset))}\" message=\"${escapeXmlAttr(cue.text)}\"/>"
        }
        val length = "Duration=\"$duration\"" + (seg.distance?.let { " Distance=\"${formatPower(it)}\"" } ?: "")
        return if (seg.from == seg.to) {
            val body = if (cuesXml.isNotEmpty()) ">$cuesXml</SteadyState>" else " />"
            "<SteadyState $length Power=\"${formatPower(seg.from)}\"$cadenceAttr$body"
        } else {
            val body = if (cuesXml.isNotEmpty()) ">$cuesXml</Ramp>" else " />"
            "<Ramp $length PowerLow=\"${formatPower(seg.from)}\" PowerHigh=\"${formatPower(seg.to)}\"$cadenceAttr$body"
        }
    }

    private fun buildZwoDocument(
        segments: List<Segment>,
        name: String = "Workout",
        description: String = "",
        author: String = "Imported",
        category: String = "Imported",
        sportType: String = "bike",
    ): String {
        val header = buildString {
            append("<author>${escapeXmlAttr(author)}</author>")
            append("<name>${escapeXmlAttr(name)}</name>")
            append("<description>${escapeXmlAttr(description)}</description>")
            append("<category>${escapeXmlAttr(category)}</category>")
            append("<sportType>$sportType</sportType>")
        }
        val body = segments.joinToString("") { formatSegmentXml(it) }
        return "<workout_file>$header<workout>$body</workout></workout_file>"
    }

    private fun extractSection(source: String, title: String): String {
        val regex = Regex("""\[$title\]([\s\S]*?)\[END $title\]""", RegexOption.IGNORE_CASE)
        return regex.find(source)?.groupValues?.get(1) ?: ""
    }

    private fun parseCourseHeader(headerBlock: String): Map<String, String> {
        val fields = HashMap<String, String>()
        for (line in headerBlock.split(Regex("""\r?\n"""))) {
            val kv = Regex("""^\s*([^=]+?)\s*=\s*(.*?)\s*$""").matchEntire(line)
            when {
                kv != null -> fields[kv.groupValues[1].uppercase()] = kv.groupValues[2]
                Regex("""MINUTES\s+WATTS""", RegexOption.IGNORE_CASE).containsMatchIn(line) -> fields["UNITS"] = "WATTS"
                Regex("""MINUTES\s+PERCENT""", RegexOption.IGNORE_CASE).containsMatchIn(line) -> fields["UNITS"] = "PERCENT"
            }
        }
        return fields
    }

    fun readErgMrc(source: String, filename: String = "", ext: String = extensionOf(filename)): String {
        val header = parseCourseHeader(extractSection(source, "COURSE HEADER"))
        val units = header["UNITS"] ?: if (ext == "mrc") "PERCENT" else "WATTS"
        val ftp = header["FTP"]?.toDoubleOrNull() ?: Double.NaN

        val samples = extractSection(source, "COURSE DATA")
            .split(Regex("""\r?\n"""))
            .mapNotNull { line ->
                val cols = line.trim().split(Regex("""[\s,;]+""")).mapNotNull { it.toDoubleOrNull() }
                if (cols.size >= 2 && cols[0].isFinite() && cols[1].isFinite()) (cols[0] * 60.0) to cols[1] else null
            }

        if (samples.size < 2) {
            throw IllegalArgumentException("$filename: no [COURSE DATA] found")
        }

        fun normalizePower(raw: Double): Double =
            if (units == "PERCENT") raw / 100.0
            else if (ftp.isFinite() && ftp > 0.0) raw / ftp
            else raw

        val rawSegments = ArrayList<Segment>()
        for (i in 0 until samples.lastIndex) {
            val cur = samples[i]
            val next = samples[i + 1]
            val dur = next.first - cur.first
            if (dur <= 0.0) continue
            rawSegments.add(Segment(start = cur.first, duration = dur, from = normalizePower(cur.second), to = normalizePower(next.second)))
        }

        val merged = ArrayList<Segment>()
        for (seg in rawSegments) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.from == prev.to && seg.from == seg.to && seg.from == prev.from) {
                prev.duration += seg.duration
            } else {
                merged.add(seg.copy(messages = seg.messages.toMutableList()))
            }
        }

        for (line in extractSection(source, "COURSE TEXT").split(Regex("""\r?\n"""))) {
            val cols = line.split('\t')
            val cueTime = cols.getOrNull(0)?.toDoubleOrNull() ?: continue
            val cueText = cols.getOrNull(1)?.trim() ?: ""
            if (!cueTime.isFinite() || cueText.isEmpty() || merged.isEmpty()) continue
            val host = merged.firstOrNull { cueTime >= it.start && cueTime < it.start + it.duration } ?: merged.last()
            host.messages.add(Cue(offset = cueTime - host.start, text = cueText))
        }

        return buildZwoDocument(
            segments = merged,
            name = header["FILE NAME"]?.takeIf { it.isNotEmpty() } ?: workoutTitleFromFilename(filename),
            description = header["DESCRIPTION"] ?: "",
        )
    }

    private val colonDur = Regex("""^(\d+):(\d{1,2})(?::(\d{1,2}))?$""")
    private val apostDur = Regex("""^(\d+)'(?:(\d+)(?:"|'')?)?$""")
    private val hmsDur = Regex("""^(?:(\d+(?:\.\d+)?)h)?(?:(\d+(?:\.\d+)?)(?:m|min))?(?:(\d+(?:\.\d+)?)(?:s|sec))?$""", RegexOption.IGNORE_CASE)
    private val pctPower = Regex("""^(\d+(?:\.\d+)?)(?:-(\d+(?:\.\d+)?))?%(?:ftp)?$""", RegexOption.IGNORE_CASE)
    private val wattPower = Regex("""^(\d+)(?:-(\d+))?w$""", RegexOption.IGNORE_CASE)
    private val zonePower = Regex("""^(z[1-7])(?:-(z[1-7]))?$""", RegexOption.IGNORE_CASE)
    private val repeatHeader = Regex("""(?:^|\s)(\d+)\s*x\s*$""", RegexOption.IGNORE_CASE)
    private val cadToken = Regex("""^(\d+)(?:-\d+)?rpm$""", RegexOption.IGNORE_CASE)

    private val distanceToken = Regex("""^(\d+(?:\.\d+)?)(mtr|meters|km|mi)$""", RegexOption.IGNORE_CASE)
    private val paceLine = Regex("""^\s*-.*\bpace\b""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))

    private fun parseStepMeters(token: String): Double? = distanceToken.matchEntire(token)?.let { m ->
        m.groupValues[1].toDouble() * when (m.groupValues[2].lowercase()) {
            "km" -> 1000.0
            "mi" -> 1609.344
            else -> 1.0
        }
    }

    private fun parseStepDuration(token: String): Double? {
        colonDur.matchEntire(token)?.let { m ->
            return if (m.groupValues[3].isNotEmpty()) {
                m.groupValues[1].toDouble() * 3600.0 + m.groupValues[2].toDouble() * 60.0 + m.groupValues[3].toDouble()
            } else {
                m.groupValues[1].toDouble() * 60.0 + m.groupValues[2].toDouble()
            }
        }
        apostDur.matchEntire(token)?.let { m ->
            return m.groupValues[1].toDouble() * 60.0 + (m.groupValues[2].toDoubleOrNull() ?: 0.0)
        }
        hmsDur.matchEntire(token)?.let { m ->
            if (m.groupValues[1].isNotEmpty() || m.groupValues[2].isNotEmpty() || m.groupValues[3].isNotEmpty()) {
                return (m.groupValues[1].toDoubleOrNull() ?: 0.0) * 3600.0 +
                    (m.groupValues[2].toDoubleOrNull() ?: 0.0) * 60.0 +
                    (m.groupValues[3].toDoubleOrNull() ?: 0.0)
            }
        }
        return null
    }

    private fun parseStepPower(token: String): Pair<Double, Double>? {
        pctPower.matchEntire(token)?.let { m ->
            val low = m.groupValues[1].toDouble() / 100.0
            val high = m.groupValues[2].toDoubleOrNull()?.div(100.0) ?: low
            return low to high
        }
        wattPower.matchEntire(token)?.let { m ->
            val low = m.groupValues[1].toDouble()
            val high = m.groupValues[2].toDoubleOrNull() ?: low
            return low to high
        }
        zonePower.matchEntire(token)?.let { m ->
            val low = ZONE_MIDPOINTS[m.groupValues[1].lowercase()] ?: return null
            val high = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { ZONE_MIDPOINTS[it.lowercase()] } ?: low
            return low to high
        }
        return null
    }

    fun readIntervalsText(source: String, filename: String = ""): String {
        val segments = ArrayList<Segment>()
        // "Pace" in a step makes it a run: its percentages are of threshold pace.
        val run = paceLine.containsMatchIn(source)
        var activeRepeat: Int? = null
        val activeSteps = ArrayList<Segment>()

        fun flushGroup() {
            val repeat = activeRepeat ?: return
            repeat(repeat) {
                for (step in activeSteps) {
                    segments.add(step.copy(messages = step.messages.toMutableList()))
                }
            }
            activeRepeat = null
            activeSteps.clear()
        }

        for (rawLine in source.split(Regex("""\r?\n"""))) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                flushGroup()
                continue
            }
            if (!line.startsWith('-')) {
                flushGroup()
                val match = repeatHeader.find(line)
                val count = match?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 200) ?: 1
                activeRepeat = count
                continue
            }
            if (activeRepeat == null) activeRepeat = 1

            val tokens = line.drop(1).trim().split(Regex("""\s+"""))
            var duration: Double? = null
            var meters: Double? = null
            var powerRange: Pair<Double, Double>? = null
            var cadence = 0.0
            var isRamp = false
            val cueTokens = ArrayList<String>()

            for (rawToken in tokens) {
                val clean = rawToken.removeSuffix(",")
                if (run && clean.equals("pace", ignoreCase = true)) continue
                if (run && meters == null) {
                    val m = parseStepMeters(clean)
                    if (m != null) { meters = m; continue }
                }
                if (duration == null) {
                    val d = parseStepDuration(clean)
                    if (d != null) { duration = d; continue }
                }
                if (powerRange == null) {
                    val p = parseStepPower(clean)
                    if (p != null) { powerRange = p; continue }
                }
                if (clean.equals("ramp", ignoreCase = true)) {
                    isRamp = true
                    continue
                }
                cadToken.matchEntire(clean)?.let { m ->
                    cadence = m.groupValues[1].toDouble()
                    continue
                }
                cueTokens.add(rawToken)
            }

            val (from, to) = powerRange ?: if (run) 0.0 to 0.0 else 0.5 to 0.5
            val dur = meters?.let { secondsForDistance(it, (from + to) / 2.0, null) } ?: duration ?: continue
            val msgs = if (cueTokens.isNotEmpty()) mutableListOf(Cue(0.0, cueTokens.joinToString(" "))) else mutableListOf()
            activeSteps.add(
                Segment(
                    duration = dur,
                    from = from,
                    to = if (isRamp || from != to) to else from,
                    cadence = cadence,
                    distance = meters,
                    messages = msgs,
                ),
            )
        }
        flushGroup()

        if (segments.isEmpty()) {
            throw IllegalArgumentException("$filename: no steps found. Steps start with \"-\", e.g. \"- 10m 65%\"")
        }
        return buildZwoDocument(segments, name = workoutTitleFromFilename(filename), sportType = if (run) "run" else "bike")
    }

    fun toZwo(text: String, filename: String = ""): String {
        val ext = extensionOf(filename)
        val trimmed = text.trim()
        return when {
            Regex("""^(<\?xml|<workout_file)""", RegexOption.IGNORE_CASE).containsMatchIn(trimmed) -> text
            ext == "erg" || ext == "mrc" || Regex("""\[COURSE HEADER\]""", RegexOption.IGNORE_CASE).containsMatchIn(trimmed) ->
                readErgMrc(text, filename, ext)
            ext == "txt" || Regex("""^\s*-\s*\d""", setOf(RegexOption.MULTILINE)).containsMatchIn(trimmed) ->
                readIntervalsText(text, filename)
            else -> text
        }
    }

    fun parseToWorkout(text: String, filename: String = ""): Workout =
        ZwoParser.readToInterval(toZwo(text, filename))
}
