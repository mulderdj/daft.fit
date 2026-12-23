package fit.daft.feature.training.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fit.daft.domain.date.LocalDates
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.icons.DaftIcons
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(label: String, day: String, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val names = rememberDayNames()
    val shown = names.day(day)
    var open by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = Alignment.Start) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.muted)
        OutlinedButton(
            onClick = { open = true },
            shape = shape,
            border = BorderStroke(1.dp, colors.borderControl),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label: $shown" },
        ) {
            Icon(DaftIcons.CalendarMonth, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
            Text(" $shown", color = colors.ink, maxLines = 1)
        }
    }
    if (open) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = LocalDate.parse(day).toEpochDays().toLong() * DAY_MS)
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    picker.selectedDateMillis?.let { onPick(LocalDate.fromEpochDays((it / DAY_MS).toInt()).toString()) }
                }) { Text(daftString("kmp.common.ok")) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(daftString("common.cancel")) } },
        ) { DatePicker(state = picker) }
    }
}

private const val DAY_MS: Long = 86_400_000L
