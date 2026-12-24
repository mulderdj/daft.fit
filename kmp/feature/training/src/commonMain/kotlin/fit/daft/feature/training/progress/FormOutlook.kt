package fit.daft.feature.training.progress

import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.DaftTone
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fit.daft.training.history.Load
import fit.daft.training.history.Season
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.LocalDaftLocale
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.abs

/** Under the Form graph, as Capacitor's form card: race-day form, how fast fitness rises, where the plan leads. */
@Composable
internal fun FormOutlook(state: ProgressUiState, onOpenDay: ((String) -> Unit)? = null) {
    val colors = DaftThemeTokens.colors
    state.raceForecast?.let {
        Spacer(Modifier.height(12.dp))
        RaceDayForm(it, onOpenDay)
    }
    Load.rampStatus(state.rampRate?.takeIf { abs(it) >= 0.5 })?.let { ramp ->
        val color = when (ramp.level) { "danger" -> colors.danger; "warn" -> colors.warn; else -> colors.muted }
        Note(daftString(ramp.key, mapOf("r" to ramp.rate)), color)
    }
    val end = state.planEnd
    Note(
        if (end != null) {
            daftString("fc.withPlan", mapOf(
                "tsb" to Load.signed(end.tsb), "label" to daftString(Load.formLabelKey(end.tsb)).lowercase(), "day" to dayText(end.day),
            ))
        } else daftString("fc.planHint"),
        colors.muted,
    )
}

@Composable
private fun Note(text: String, color: Color) {
    Spacer(Modifier.height(6.dp))
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
private fun RaceDayForm(race: Load.RaceForecastResult, onOpenDay: ((String) -> Unit)?) {
    val colors = DaftThemeTokens.colors
    val locale = LocalDaftLocale.current
    val p = race.primary
    val tone = when (p.advice.level) { "warn" -> colors.tone(colors.warn); "good" -> colors.tone(colors.good); else -> DaftTone(colors.surface2, colors.ink) }
    DaftCard(backgroundColor = tone.container) {
        val type = p.goal.eventType?.takeIf { it.isNotBlank() }?.let { " · ${eventType(it)}" }.orEmpty()
        Column(Modifier.fillMaxWidth().opens(p.goal.day, onOpenDay)) {
            Text("${p.goal.priority}  ${p.goal.name}", style = MaterialTheme.typography.titleSmall, color = tone.content)
            Text("${daysAway(p.daysToGoal)} · ${dayText(p.goal.day)}$type", style = MaterialTheme.typography.bodySmall, color = tone.content)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            buildString {
                append("${daftString("fc.raceDay")} ${Load.signed(p.projected.tsb)} (${daftString(Load.formLabelKey(p.projected.tsb)).lowercase()})")
                append(" · ${daftString("fc.fitnessN", mapOf("n" to Load.signed(p.projected.ctl).removePrefix("+")))}")
                if (p.taperGain >= 2) append(daftString("fc.taper", mapOf("n" to p.taperGain)))
                if (p.assumedUnplanned) append(daftString("fc.assumed"))
            },
            style = MaterialTheme.typography.bodyMedium,
            color = tone.content,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            Load.guidanceText(p.advice.guidance) { key, params -> DaftStrings.t(key, params, locale) },
            style = MaterialTheme.typography.bodySmall,
            color = tone.content,
        )
        race.tuneUp?.let { b ->
            Text(
                "${daftString("fc.tuneUp")} B ${b.goal.name} ${daysAway(b.daysToGoal)} (${dayText(b.goal.day)}) · " +
                    daftString("fc.formN", mapOf("tsb" to Load.signed(b.projected.tsb))),
                style = MaterialTheme.typography.bodySmall,
                color = tone.content,
                modifier = Modifier.fillMaxWidth().opens(b.goal.day, onOpenDay),
            )
        }
    }
}

private fun Modifier.opens(day: String, onOpenDay: ((String) -> Unit)?): Modifier =
    if (onOpenDay == null) this
    else clickable(role = Role.Button) { onOpenDay(day) }.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically)

@Composable
private fun eventType(type: String): String {
    val key = "season.type.${type.trim().lowercase()}"
    return daftString(key).takeIf { it != key } ?: Season.eventTypeLabel(type)
}

@Composable
private fun daysAway(n: Int): String = when {
    n <= 0 -> daftString("fc.today")
    n == 1 -> daftString("fc.tomorrow")
    else -> daftString("fc.inDays", mapOf("n" to n))
}

@Composable
internal fun dayText(day: String): String {
    val date = runCatching { kotlinx.datetime.LocalDate.parse(day) }.getOrNull() ?: return day
    return "${daftString("kmp.wd.${date.dayOfWeek.ordinal + 1}")} ${date.dayOfMonth}/${date.monthNumber}"
}
