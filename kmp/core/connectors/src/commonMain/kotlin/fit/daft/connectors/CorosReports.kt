package fit.daft.connectors

import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Reads COROS's reports, plain text meant for an AI assistant. COROS publishes no format and can
 * change it, so everything here is looked up by its label, and a list that can't be read is an
 * error, never "no activities".
 */
internal object CorosReports {
    data class Hrv(val average: Double, val low: Double?, val high: Double?)

    private val json = Json { ignoreUnknownKeys = true }
    private val RECORD = Regex("""(?m)^\s*\d+\.\s+(.+?)\s+[—–-]\s+(\d{4}-\d{2}-\d{2})\b.*$""")
    private val DAY_BLOCK = Regex("""(?m)^\s*(?:-{2,}\s*)?(\d{4})-?(\d{2})-?(\d{2})\s*(?:-{2,}|:)?\s*$""")

    /** The answer in a reply that is JSON, or a stream of `data:` lines with it. */
    fun message(body: String): JsonObject? {
        fun read(s: String) = runCatching { json.parseToJsonElement(s) as? JsonObject }.getOrNull()
        if (body.trimStart().startsWith("{")) return read(body)
        return body.replace("\r\n", "\n").split("\n\n").mapNotNull { event ->
            read(event.lines().filter { it.startsWith("data:") }.joinToString("\n") { it.removePrefix("data:").removePrefix(" ") })
        }.lastOrNull { "result" in it || "error" in it }
    }

    fun isLimit(text: String): Boolean = Regex("""(?i)(limit|quota)\W+(?:\w+\W+){0,4}(exceeded|reached|used up)|exceed\w*\W+(?:\w+\W+){0,5}(limit|quota)""").containsMatchIn(text)

    private fun value(label: String, block: String, pattern: String = """([\d.,]+)"""): String? =
        Regex("""(?i)\b$label\s*[:=]\s*$pattern""").find(block)?.groupValues?.get(1)

    private fun number(s: String?): Double? = s?.replace(",", "")?.trimEnd('.')?.toDoubleOrNull()

    /** `1:04:21` or `45:10`, in seconds. */
    private fun clock(s: String?): Double? = s?.split(':')?.map { it.toIntOrNull() ?: return null }?.fold(0) { t, n -> t * 60 + n }?.toDouble()

    /** `8h 34min`, `7h` or `45min`, in seconds. */
    private fun hours(s: String?): Double? {
        val m = Regex("""(?i)^(?:(\d+)\s*h)?\s*(?:(\d+)\s*m)?""").find(s?.trim() ?: return null) ?: return null
        val total = (m.groupValues[1].toIntOrNull() ?: 0) * 3600 + (m.groupValues[2].toIntOrNull() ?: 0) * 60
        return total.toDouble().takeIf { it > 0 }
    }

    /** The activities of a `querySportRecords` report; null when it can't be read. */
    fun activities(text: String): List<RideSummary>? {
        val heads = RECORD.findAll(text).toList()
        if (heads.isEmpty()) return if (Regex("""(?i)\bno\b.*\b(records?|activit)""").containsMatchIn(text)) emptyList() else null
        return heads.mapIndexed { i, head ->
            val block = text.substring(head.range.first, heads.getOrNull(i + 1)?.range?.first ?: text.length)
            val label = value("labelId", block, """(\w+)""") ?: return null
            val code = value("sportType", block, """(\d+)""")?.toIntOrNull() ?: return null
            // seconds or milliseconds
            val start = value("startTimestamp", block, """(\d+)""")?.toLongOrNull()?.let { if (it < 100_000_000_000L) it * 1000 else it } ?: return null
            val name = head.groupValues[1]
            val far = Regex("""(?i)\bDistance\s*:\s*([\d.,]+)\s*(km|m|mi)\b""").find(block)
            RideSummary(
                id = "coros-$label-$code",
                day = head.groupValues[2],
                start = start,
                name = Regex("""(?m)^\s*Location\s*:\s*(\S.*?)\s*$""").find(block)?.groupValues?.get(1) ?: name,
                sport = sport(code, name),
                subSport = subSport(code) ?: BrandSports.subSport(name),
                source = "coros",
                hasFit = false,
                version = 1,
                duration = clock(value("Duration", block, """(\d+(?::\d{2}){1,2})""")) ?: 0.0,
                distance = number(far?.groupValues?.get(1))?.times(when (far?.groupValues?.get(2)?.lowercase()) { "km" -> 1000.0; "mi" -> 1609.344; else -> 1.0 }),
                avgHr = number(value("(?:Avg|Average) (?:HR|Heart Rate)", block)),
                avgPower = number(value("(?:Avg|Average) Power", block))?.takeIf { it > 0 },
            )
        }
    }

    private fun sport(code: Int, name: String): String = when (code) {
        in 100..103 -> "run"
        104, 105 -> "hike"
        in 200..299 -> "cycling"
        300, 301 -> "swim"
        900 -> "walk"
        else -> BrandSports.sport(name)
    }

    private fun subSport(code: Int): String? = when (code) {
        101 -> "treadmill"
        102 -> "trail"
        103 -> "track"
        201 -> "indoor"
        else -> null
    }

    /** The label and sport type COROS wants back for an activity's file. */
    fun ids(id: String): Pair<String, Int>? {
        val parts = id.removePrefix("coros-").split('-')
        return parts.getOrNull(1)?.toIntOrNull()?.let { parts[0] to it }
    }

    fun fileUrl(text: String): String? = Regex("""https://[^\s"'<>)\]]+""").find(text)?.value

    /** The report cut at its lines that are only a date: `--- 20261102 ---`, `2026-12-05:` or `2026-12-05`. */
    private fun days(text: String): List<Pair<String, String>> {
        val heads = DAY_BLOCK.findAll(text).toList()
        return heads.mapIndexed { i, h ->
            h.groupValues.drop(1).joinToString("-") to text.substring(h.range.last + 1, heads.getOrNull(i + 1)?.range?.first ?: text.length)
        }
    }

    /** Nightly averages; the series of single readings after them is not a nightly value. */
    fun hrv(text: String): Map<String, Hrv> =
        days(text.substringBefore("Time Series")).mapNotNull { (day, block) ->
            val avg = number(value("(?:HRV Avg|HRV Average|Average HRV)", block))?.takeIf { it > 0 } ?: return@mapNotNull null
            val range = Regex("""(?i)Normal Range\s*:\s*(\d+)\s*[-–—~]\s*(\d+)""").find(block)
            day to Hrv(avg, range?.groupValues?.get(1)?.toDoubleOrNull(), range?.groupValues?.get(2)?.toDoubleOrNull())
        }.toMap()

    /** One day per block of `queryDailyHealthData`. The header's current resting heart rate belongs to no day. */
    fun daily(text: String): List<WellnessDay> = days(text).mapNotNull { (day, block) ->
        val rest = number(value("(?:Resting Heart Rate|Resting HR|Test RHR)", block))
        val sleep = hours(value("""Main Sleep \(asleep\)""", block, """([\dhmin ]+)""") ?: value("Total Sleep", block, """([\dhmin ]+)"""))
        val score = number(value("Sleep Score", block))
        val steps = number(value("Steps", block))
        if (rest == null && sleep == null && score == null && steps == null) return@mapNotNull null
        WellnessDay(
            id = "", rider = "", day = day, source = "coros", updatedAt = 0L,
            rhr = rest, restingHR = rest, sleepSeconds = sleep, sleep = sleep, sleepScore = score, steps = steps,
        )
    }
}
