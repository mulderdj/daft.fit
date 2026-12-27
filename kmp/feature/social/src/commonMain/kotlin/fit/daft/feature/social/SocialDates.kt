package fit.daft.feature.social

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Days and times in the rider's language and time zone. */
@OptIn(ExperimentalTime::class)
class SocialDates(private val zone: () -> TimeZone, private val t: (String) -> String) {
    private fun at(ms: Long): LocalDateTime = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone())
    private fun two(n: Int) = n.toString().padStart(2, '0')

    private fun monthShort(i: Int): String {
        val name = t("kmp.month.$i")
        return when {
            name.length <= 4 -> name
            name == "maart" -> "mrt"
            name.startsWith("juil") -> "juil"
            else -> name.take(3)
        }
    }

    private fun day(d: LocalDate, month: String) = "${t("kmp.wd.${d.dayOfWeek.ordinal + 1}")} ${d.day} $month"

    /** "09:00" */
    fun time(ms: Long): String = at(ms).let { "${two(it.hour)}:${two(it.minute)}" }

    /** "Thu 24 Dec" */
    fun day(ms: Long): String = at(ms).date.let { day(it, monthShort(it.month.ordinal + 1)) }

    /** "Thu 24 December 09:00" */
    fun dayTimeLong(ms: Long): String = at(ms).date.let { "${day(it, t("kmp.month.${it.month.ordinal + 1}"))} ${time(ms)}" }

    /** "Thu 24 Dec 09:00" */
    fun dayTime(ms: Long): String = "${day(ms)} ${time(ms)}"

    /** "24 Dec 2026" */
    fun date(ms: Long): String = at(ms).date.let { "${it.day} ${monthShort(it.month.ordinal + 1)} ${it.year}" }

    /** "24 Dec" of a "2026-12-24". */
    fun short(isoDay: String): String = LocalDate.parse(isoDay).let { "${it.day} ${monthShort(it.month.ordinal + 1)}" }

    /** "Thu" of a "2026-12-24". */
    fun weekday(isoDay: String): String = t("kmp.wd.${LocalDate.parse(isoDay).dayOfWeek.ordinal + 1}")

    /** Midnight of a "2026-12-24"; null when it is no day. */
    fun startOf(isoDay: String): Long? = runCatching { LocalDate.parse(isoDay) }.getOrNull()?.let { moment(it.toEpochDays(), "0:00") }

    fun epochDay(ms: Long): Long = at(ms).date.toEpochDays()

    /** The moment of a day and a "9:00"; null when the time is none. */
    fun moment(epochDay: Long, clock: String): Long? {
        val m = Regex("^([01]?\\d|2[0-3]):([0-5]\\d)$").find(clock.trim()) ?: return null
        val d = LocalDate.fromEpochDays(epochDay)
        return LocalDateTime(d.year, d.month, d.day, m.groupValues[1].toInt(), m.groupValues[2].toInt()).toInstant(zone()).toEpochMilliseconds()
    }
}
