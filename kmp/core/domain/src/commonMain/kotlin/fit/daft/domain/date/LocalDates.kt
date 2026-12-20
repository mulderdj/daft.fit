package fit.daft.domain.date

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * Local calendar day arithmetic (`YYYY-MM-DD`) backed by `kotlinx.datetime.LocalDate`.
 * Mirrors `src/training/dates.js` — pure calendar math with zero UTC epoch truncation,
 * so daylight-saving transitions never shift a day. Weeks start on Monday.
 */
object LocalDates {
    fun parse(day: String): LocalDate = LocalDate.parse(day)

    fun format(date: LocalDate): String = date.toString()

    fun addDays(day: String, delta: Int): String =
        LocalDate.parse(day).plus(delta, DateTimeUnit.DAY).toString()

    fun addDays(date: LocalDate, delta: Int): LocalDate =
        date.plus(delta, DateTimeUnit.DAY)

    fun daysBetween(fromDay: String, toDay: String): Int =
        LocalDate.parse(fromDay).daysUntil(LocalDate.parse(toDay))

    fun daysBetween(from: LocalDate, to: LocalDate): Int =
        from.daysUntil(to)

    /** Monday of the week containing [day] (Monday = 0 .. Sunday = 6). */
    fun weekStart(day: String): String = weekStart(LocalDate.parse(day)).toString()

    fun weekStart(date: LocalDate): LocalDate {
        val offset = when (date.dayOfWeek) {
            DayOfWeek.MONDAY -> 0
            DayOfWeek.TUESDAY -> 1
            DayOfWeek.WEDNESDAY -> 2
            DayOfWeek.THURSDAY -> 3
            DayOfWeek.FRIDAY -> 4
            DayOfWeek.SATURDAY -> 5
            DayOfWeek.SUNDAY -> 6
        }
        return date.minus(offset, DateTimeUnit.DAY)
    }

    fun monthStart(day: String): String = "${day.take(7)}-01"
}
