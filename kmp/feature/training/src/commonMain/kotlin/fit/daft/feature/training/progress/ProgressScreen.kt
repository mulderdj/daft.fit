package fit.daft.feature.training.progress

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.feature.training.TrainingConverters
import fit.daft.training.history.Load
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.HealthTrendPanel
import fit.daft.ui.charts.PmcChart
import fit.daft.ui.charts.PowerDurationChart
import fit.daft.ui.charts.rememberChartCursorState
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftSegmentedControl
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.DaftZoneBadge
import kotlin.math.roundToInt

/**
 * Adaptive Progress screen featuring synchronized PMC & Health charts,
 * cycling-only Power Duration / CP model card with offer banner, 7-zone breakdown,
 * threshold history, and Running Progress / PBs.
 */
@Composable
fun ProgressScreen(
    state: ProgressUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (ProgressIntent) -> Unit,
    /** Slot before the page title: the app shell puts the photo pill (opens You) here. */
    headerLeading: (@Composable () -> Unit)? = null,
    /** Opens a goal's day in Plan. */
    onOpenDay: ((day: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val formCursor = rememberChartCursorState()
    val healthCursor = rememberChartCursorState()
    val formDays = remember(state.pmcPoints) { state.pmcPoints.map { it.day } }
    val healthDays = remember(state.healthPoints) { state.healthPoints.map { it.day } }
    FollowDay(formCursor, formDays, healthCursor, healthDays)
    FollowDay(healthCursor, healthDays, formCursor, formDays)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .padding(spacing.s3),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                headerLeading?.invoke()
                Text(
                    text = daftString("nav.progress"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
            OutlinedButton(
                onClick = { onIntent(ProgressIntent.OpenWellnessDialog) },
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Text(daftString("kmp.training.logWellness"), color = colors.ink)
            }
        }

        // Capacitor layout: a topic switch under the header picks which cards show.
        var topic by rememberSaveable { mutableStateOf(ProgressTopic.ALL) }
        // With one sport chosen, the other's topic and cards are left out.
        val sports = LocalSportsChoice.current
        val topics = ProgressTopic.entries.filter { (it != ProgressTopic.CYCLING || sports.cycling) && (it != ProgressTopic.RUNNING || sports.running) }
        if (topic !in topics) topic = ProgressTopic.ALL
        val topicLabels = ProgressTopic.entries.associateWith { daftString(it.key) }
        DaftSegmentedControl(
            options = topics,
            selected = topic,
            onSelect = { topic = it },
            labelOf = { topicLabels.getValue(it) },
            modifier = Modifier.fillMaxWidth(),
        )
        val showLoad = topic == ProgressTopic.ALL || topic == ProgressTopic.LOAD || topic == ProgressTopic.HEALTH
        val showCycling = sports.cycling && (topic == ProgressTopic.ALL || topic == ProgressTopic.CYCLING)
        val showRunning = sports.running && (topic == ProgressTopic.ALL || topic == ProgressTopic.RUNNING)

        val banner = state.statusMessage ?: state.errorMessage
        if (banner != null) {
            val isErr = state.errorMessage != null
            DaftCard(accentStripeColor = if (isErr) colors.danger else colors.accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(banner, style = MaterialTheme.typography.bodySmall, color = if (isErr) colors.danger else colors.ink, modifier = Modifier.weight(1f))
                    Text(
                        text = daftString("kmp.common.dismiss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        modifier = Modifier.clickable { onIntent(ProgressIntent.DismissMessage) }.padding(4.dp),
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            // 1. Form, then Health; a day picked in one graph is marked in the other
            if (showLoad && topic != ProgressTopic.HEALTH) item("form") {
                DaftCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(daftString("training.form"), style = MaterialTheme.typography.titleMedium, color = colors.ink)
                        RangeSelect(state.range) { onIntent(ProgressIntent.SetRange(it)) }
                    }
                    Spacer(Modifier.height(spacing.s2))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    ) {
                        DaftMetricTile("CTL", TrainingConverters.formatOneDec(state.currentCtl), modifier = Modifier.weight(1f), accentColor = colors.accent)
                        DaftMetricTile("ATL", TrainingConverters.formatOneDec(state.currentAtl), modifier = Modifier.weight(1f), accentColor = colors.hr)
                        DaftMetricTile(
                            "TSB",
                            TrainingConverters.formatOneDec(state.currentTsb),
                            subtext = if (state.formLabel.isBlank()) null else daftString(Load.formLabelKey(state.currentTsb)),
                            modifier = Modifier.weight(1f),
                            accentColor = if (state.currentTsb >= 0) colors.good else colors.warn,
                        )
                    }
                    Spacer(Modifier.height(spacing.s3))
                    PmcChart(
                        points = state.pmcPoints,
                        cursorState = formCursor,
                        modifier = Modifier.fillMaxWidth().height(180.dp),
                    )
                    FormOutlook(state, onOpenDay)
                }
            }
            if (showLoad && topic != ProgressTopic.LOAD) item("health") {
                DaftCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(daftString("training.health"), style = MaterialTheme.typography.titleMedium, color = colors.ink)
                        RangeSelect(state.healthRange) { onIntent(ProgressIntent.SetHealthRange(it)) }
                    }
                    Spacer(Modifier.height(spacing.s2))
                    HealthTrendPanel(
                        points = state.healthPoints,
                        cursorState = healthCursor,
                        smoothDays = state.healthSmoothDays,
                    )
                }
            }

            // 2. Power & Rider Model (Cycling Only)
            if (showCycling) item("power-model") {
                DaftCard {
                    DaftSectionHeader(title = daftString("kmp.training.powerRiderModelCycling"))
                    if (state.showCpOffer) {
                        val fit = state.riderModel?.fitted
                        if (fit != null && fit.cp != null && fit.wprime != null) {
                            Spacer(Modifier.height(spacing.s1))
                            DaftCard(accentStripeColor = colors.good) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = daftString("kmp.progress.newCp", mapOf("cp" to "${fit.cp}", "kj" to TrainingConverters.formatOneDec(fit.wprime!! / 1000.0))),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.ink,
                                        )
                                        Text(daftString("kmp.training.basedOn90Day"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(
                                            onClick = { onIntent(ProgressIntent.DismissCpOffer) },
                                            shape = shape,
                                            border = BorderStroke(1.dp, colors.borderControl),
                                        ) { Text(daftString("kmp.common.dismiss"), color = colors.ink) }
                                        Button(
                                            onClick = { onIntent(ProgressIntent.AcceptCpOffer) },
                                            shape = shape,
                                            colors = ButtonDefaults.buttonColors(containerColor = colors.goodFill, contentColor = colors.onAccentFill),
                                        ) { Text(daftString("rider.accept")) }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(spacing.s2))
                    PowerDurationChart(
                        rideCurve = emptyList(),
                        curve90Day = state.curve90Day,
                        allTimeCurve = state.allTimeCurve,
                        cpModel = state.cpModelOverlay,
                        modifier = Modifier.fillMaxWidth().height(190.dp),
                    )

                    if (state.thresholdEntries.isNotEmpty()) {
                        Spacer(Modifier.height(spacing.s3))
                        DaftSectionHeader(title = daftString("kmp.training.thresholdHistory"))
                        for (entry in state.thresholdEntries.takeLast(6).reversed()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(entry.day, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
                                Text(
                                    text = buildString {
                                        entry.ftp?.let { append("FTP $it W ") }
                                        entry.runningPace?.let { append("Pace ${TrainingConverters.formatPace(it)}") }
                                    }.trim().ifEmpty { "--" },
                                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                    color = colors.ink,
                                )
                            }
                        }
                    }
                }
            }

            // Capacitor training cards: weekly volume on every topic, the cycling cards under Cycling.
            item("volume") { VolumeCard(state.cycling) }
            if (showCycling) item("cycling-cards") {
                CyclingProgressCards(state.cycling, onIntent, showVolume = false)
            }

            // Plan compliance covers every sport, but sits with the cycling cards.
            if (!sports.cycling && (topic == ProgressTopic.ALL || topic == ProgressTopic.LOAD)) item("compliance") { ComplianceCard(state.cycling) }

            if (showRunning) item("running-cards") { RunningProgressCards(state.running) }
        }
    }

    if (state.showWellnessDialog) {
        ManualWellnessDialog(
            defaultDay = state.today,
            onSave = { onIntent(ProgressIntent.SaveManualWellness(it)) },
            onDismiss = { onIntent(ProgressIntent.CloseWellnessDialog) },
        )
    }
}

/** Moves [to] to the day picked in [from]; a day outside its range leaves it without a mark. */
@Composable
private fun FollowDay(from: ChartCursorState, fromDays: List<String>, to: ChartCursorState, toDays: List<String>) {
    LaunchedEffect(from.activeIndex) {
        val day = from.activeIndex?.let(fromDays::getOrNull) ?: return@LaunchedEffect
        val i = toDays.indexOf(day)
        if (i < 0) to.clear() else if (i != to.activeIndex) to.setFromIndex(i, toDays.size)
    }
}

@Composable
private fun RangeSelect(selected: ProgressRange, onSelect: (ProgressRange) -> Unit) {
    val labels = mapOf(
        ProgressRange.D42 to daftString("kmp.range.d42"),
        ProgressRange.D90 to daftString("kmp.range.d90"),
        ProgressRange.D180 to daftString("kmp.range.d180"),
        ProgressRange.Y1 to daftString("kmp.range.y1"),
        ProgressRange.ALL to daftString("common.all"),
    )
    DaftChipSelect(
        options = ProgressRange.entries,
        selected = selected,
        onSelect = onSelect,
        labelOf = { labels.getValue(it) },
        contentDescription = daftString("kmp.training.range"),
    )
}

/** Progress topics, in the Capacitor order. */
private enum class ProgressTopic(val key: String) {
    ALL("training.topicAll"),
    CYCLING("training.topicCycling"),
    RUNNING("training.topicRunning"),
    LOAD("training.topicLoad"),
    HEALTH("training.topicHealth"),
}
