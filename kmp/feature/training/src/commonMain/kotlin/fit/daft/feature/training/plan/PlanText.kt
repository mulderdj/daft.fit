package fit.daft.feature.training.plan

import fit.daft.ui.designsystem.DaftDateField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import fit.daft.domain.date.LocalDates
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt
import kotlinx.datetime.LocalDate

/** Day and month names in the rider's language, for the calendar's many days. */
internal class DayNames(private val weekdays: List<String>, val months: List<String>, private val template: String) {
    val initials: List<String> get() = weekdays.map { it.take(1).uppercase() }
    val short: List<String> get() = weekdays

    fun month(day: String): String = months[monthIndex(day)]

    fun monthShort(day: String): String {
        val name = month(day)
        return when {
            name.length <= 4 -> name
            name == "maart" -> "mrt"
            name.startsWith("juil") -> "juil"
            else -> name.take(3)
        }
    }

    /** "December 2026". */
    fun monthYear(day: String): String = template.replace("{month}", month(day)).replace("{year}", day.take(4))

    /** "Thu" and "24", for a date badge. */
    fun leaf(day: String): Pair<String, String> = weekdays[weekday(day)] to "${dayOfMonth(day)}"

    /** "Thu 24 Dec". */
    fun day(day: String): String = "${weekdays[weekday(day)]} ${dayOfMonth(day)} ${monthShort(day)}"

    /** "Thu 24 December 2026". */
    fun dayLong(day: String): String = "${weekdays[weekday(day)]} ${dayOfMonth(day)} ${month(day)} ${day.take(4)}"

    /** "21 – 27 Dec 2026". */
    fun week(monday: String): String {
        val sunday = LocalDates.addDays(monday, 6)
        val from = if (monday.take(7) == sunday.take(7)) "${dayOfMonth(monday)}" else "${dayOfMonth(monday)} ${monthShort(monday)}"
        return "$from – ${dayOfMonth(sunday)} ${monthShort(sunday)} ${sunday.take(4)}"
    }

    private fun monthIndex(day: String): Int = (day.drop(5).take(2).toIntOrNull() ?: 1).coerceIn(1, 12) - 1
    private fun weekday(day: String): Int = LocalDate.parse(day).dayOfWeek.ordinal

    companion object {
        fun dayOfMonth(day: String): Int = day.takeLast(2).toIntOrNull() ?: 1
    }
}

@Composable
internal fun rememberDayNames(): DayNames {
    val weekdays = (1..7).map { daftString("kmp.wd.$it") }
    val months = (1..12).map { daftString("kmp.month.$it") }
    val template = daftString("kmp.plan.monthYear", mapOf("month" to "{month}", "year" to "{year}"))
    return remember(weekdays, months, template) { DayNames(weekdays, months, template) }
}

/** A workout's category in the rider's language where the app has a word for it. */
@Composable
internal fun categoryText(category: String): String = when (category.trim().lowercase()) {
    "sprint" -> daftString("wcat.sprint")
    "strength" -> daftString("wcat.strength")
    "over-unders", "overunders" -> daftString("wcat.overUnders")
    "tempo" -> daftString("kmp.wcat.tempo")
    "hills" -> daftString("kmp.wcat.hills")
    "long run" -> daftString("kmp.wcat.longRun")
    "strides" -> daftString("kmp.wcat.strides")
    "progression" -> daftString("kmp.wcat.progression")
    "custom" -> daftString("wcat.custom")
    "imported" -> daftString("wcat.imported")
    else -> category
}

internal fun durationText(seconds: Double): String {
    val min = (seconds / 60.0).roundToInt()
    return if (min >= 60) "${min / 60}h ${(min % 60).toString().padStart(2, '0')}m" else "$min min"
}

internal fun distanceText(meters: Double, units: DaftUnits): String {
    val v = (units.ofMeters(meters) * 10.0).roundToInt()
    return "${v / 10}.${v % 10} ${units.distance}"
}

internal fun climbText(meters: Double, units: DaftUnits): String = "↑ ${units.ofHeight(meters).roundToInt()} ${units.height}"

/** A labelled date that opens the calendar picker. */
@Composable
internal fun DateField(label: String, day: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    DaftDateField(
        label = label,
        shown = rememberDayNames().day(day),
        epochDay = LocalDate.parse(day).toEpochDays().toLong(),
        onPick = { onPick(LocalDate.fromEpochDays(it.toInt()).toString()) },
        modifier = modifier,
    )
}
