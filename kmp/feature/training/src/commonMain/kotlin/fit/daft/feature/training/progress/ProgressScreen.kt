package fit.daft.feature.training.progress

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.onGloballyPositioned
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.tiles.DaftTileEditorHost
import fit.daft.ui.designsystem.tiles.DaftTileGrid
import fit.daft.ui.designsystem.tiles.GridTile
import fit.daft.ui.designsystem.tiles.TileCrop
import fit.daft.ui.designsystem.tiles.TileEditButtons
import fit.daft.ui.designsystem.tiles.TileEditor
import fit.daft.ui.designsystem.tiles.TileGrid
import fit.daft.ui.designsystem.tiles.TileLimits
import fit.daft.ui.designsystem.tiles.TileOffer
import fit.daft.ui.designsystem.tiles.tileArea
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import kotlin.math.abs
import fit.daft.ui.designsystem.icons.DaftIcons
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.BoxWithConstraints
import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import fit.daft.ui.charts.ChartLegend
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.training.history.Load
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.HealthTrendPanel
import fit.daft.ui.charts.PmcChart
import fit.daft.ui.charts.rememberChartCursorState
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftSegmentedControl
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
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
    /** The rider's own cards and places; null shows every card and leaves Edit layout out. */
    layout: ProgressLayoutStore? = null,
    /** Opens the 3 + 12 min test on Ride. */
    onRideTest: (() -> Unit)? = null,
    /** The layout is being edited: the page has a bar of its own in the place of the tab bar. */
    onEditing: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val spacing = DaftThemeTokens.spacing
    val formCursor = rememberChartCursorState()
    val healthCursor = rememberChartCursorState()
    val formDays = remember(state.pmcPoints) { state.pmcPoints.map { it.day } }
    val healthDays = remember(state.healthPoints) { state.healthPoints.map { it.day } }
    FollowDay(formCursor, formDays, healthCursor, healthDays)
    FollowDay(healthCursor, healthDays, formCursor, formDays)

    var editing by rememberSaveable { mutableStateOf(false) }
    val onEdit by rememberUpdatedState(onEditing)
    LaunchedEffect(editing) { onEdit(editing) }
    DisposableEffect(Unit) { onDispose { onEdit(false) } }

    val card: @Composable (String) -> Unit = { id ->
        when (ProgressCardDef.of(id)) {
            ProgressCardDef.FORM -> FormCard(state, formCursor, onIntent, onOpenDay)
            ProgressCardDef.HEALTH -> HealthCard(state, healthCursor, onIntent)
            ProgressCardDef.VOLUME -> VolumeCard(state.cycling)
            ProgressCardDef.CURVE -> CurveCard(state.cycling, state.riderModel)
            ProgressCardDef.MODEL -> ModelCard(state, onIntent, onRideTest)
            ProgressCardDef.PROFILE -> ProfileCard(state.cycling, state.modelSettings, onIntent)
            ProgressCardDef.CP_TREND -> CpTrendCard(state.cycling)
            ProgressCardDef.ZONES -> ZonesCard(state.cycling)
            ProgressCardDef.FTP -> FtpCard(state.cycling, onIntent)
            ProgressCardDef.EFFICIENCY -> EfficiencyCard(state.cycling)
            ProgressCardDef.READINESS_PERF -> ReadinessPerfCard(state.cycling)
            ProgressCardDef.DECOUPLING -> DecouplingCard(state.cycling)
            ProgressCardDef.COMPLIANCE -> ComplianceCard(state.cycling)
            ProgressCardDef.DURABILITY -> DurabilityCard(state.cycling)
            ProgressCardDef.WEIGHT -> WeightCard(state.cycling)
            ProgressCardDef.RUNNING -> RunningCard(state.running, onIntent)
            ProgressCardDef.RUN_FITNESS -> RunFitnessCard(state.running)
            ProgressCardDef.PACE_CURVE -> PaceCurveCard(state.running)
            ProgressCardDef.RUN_EFFICIENCY -> RunEfficiencyCard(state.running)
            ProgressCardDef.RUN_LOAD -> RunLoadCard(state.running)
            ProgressCardDef.RUN_FORM -> RunFormCard(state.running)
            ProgressCardDef.PBS -> PersonalBestsCard(state.running)
            null -> Unit
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
    val cols = ProgressLayoutStore.gridColumns(maxWidth.value - 2 * spacing.s3.value, windowSizeClass)
    // With one sport chosen, the other's topic and cards are left out.
    val sports = LocalSportsChoice.current
    val saved = layout?.layouts?.collectAsState()?.value?.get(windowSizeClass) ?: ProgressLayoutStore.defaults(windowSizeClass)
    val editor = rememberCardEditor(saved, layout, windowSizeClass, cols, sports, editing) { editing = it }
    DaftTileEditorHost(
        editor = editor,
        offers = remember(sports) { ProgressCardDef.entries.filter { it.shows(ProgressTopic.ALL, sports) }.map { TileOffer(it.id, it.topics.first().key, height = 140.dp) } },
        nameOf = { cardName(it) },
        pageName = { daftString("nav.progress") },
        onReset = { layout?.save(windowSizeClass, ProgressLayoutStore.defaults(windowSizeClass)) },
        tile = { t, m -> TileCrop(m) { card(t.id) } },
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg)
            .daftPageInsets()
            .padding(spacing.s3),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!editing) headerLeading?.invoke()
                Text(
                    text = daftString(if (editing) "layout.editLayout" else "nav.progress"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
            if (editing) TileEditButtons(editor) else Row(verticalAlignment = Alignment.CenterVertically) {
            if (layout != null) IconButton(onClick = { editing = true }) {
                Icon(DaftIcons.Dashboard, daftString("layout.editLayout"), tint = colors.ink)
            }
            FilledTonalButton(
                onClick = { onIntent(ProgressIntent.OpenWellnessDialog) },
            ) {
                Text(daftString("kmp.training.logWellness"), color = colors.ink, textAlign = TextAlign.Center, maxLines = 2, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
            }
            }
        }

        // Capacitor layout: a topic switch under the header picks which cards show.
        var topic by rememberSaveable { mutableStateOf(ProgressTopic.ALL) }
        val topics = ProgressTopic.entries.filter { (it != ProgressTopic.CYCLING || sports.cycling) && (it != ProgressTopic.RUNNING || sports.running) }
        if (topic !in topics) topic = ProgressTopic.ALL
        if (editing) {
            Box(Modifier.weight(1f).tileArea(editor)) {
                DaftTileGrid(editor, 0, rowHeight = 82.dp, nameOf = { cardName(it) }, bottomRoom = spacing.s5) { t, m -> TileCrop(m) { card(t.id) } }
            }
            return@Column
        }
        val topicLabels = ProgressTopic.entries.associateWith { daftString(it.key) }
        DaftSegmentedControl(
            options = topics,
            selected = topic,
            onSelect = { topic = it },
            labelOf = { topicLabels.getValue(it) },
            modifier = Modifier.fillMaxWidth(),
        )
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

        val cards = saved.filter { c -> !c.hidden && ProgressCardDef.of(c.id)?.shows(topic, sports) == true && (c.id != ProgressCardDef.HEALTH.id || state.night != null) }
        Box(Modifier.weight(1f).fillMaxWidth().tileArea(editor)) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
                items(ProgressLayoutStore.rows(cards, windowSizeClass, cols), key = { row -> row.joinToString("+") { it.first.id } }) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.s3)) {
                        for ((place, w) in row) Box(Modifier.weight(w.toFloat())) {
                            card(place.id)
                            // Its title can be held to edit the layout; the charts use the touch themselves.
                            Box(Modifier.fillMaxWidth().height(48.dp).onGloballyPositioned { editor.holds[place.id] = it })
                            DisposableEffect(place.id) { onDispose { editor.holds.remove(place.id) } }
                        }
                        val left = cols - row.sumOf { it.second }
                        if (left > 0) Spacer(Modifier.weight(left.toFloat()))
                    }
                }
            }
        }
    }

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

@Composable
private fun cardName(id: String): String = ProgressCardDef.of(id)?.let { daftString(it.titleKey) } ?: id

/** The editor of the cards that show. A card is as high as what is in it, so only its width is the rider's. */
@Composable
private fun rememberCardEditor(
    saved: List<CardPlacement>,
    layout: ProgressLayoutStore?,
    sizeClass: DaftWindowSizeClass,
    cols: Int,
    sports: SportsChoice,
    editing: Boolean,
    onEditing: (Boolean) -> Unit,
): TileEditor {
    fun offered(c: CardPlacement) = ProgressCardDef.of(c.id)?.shows(ProgressTopic.ALL, sports) == true
    fun columns(size: String) = minOf(ProgressLayoutStore.columns(size, sizeClass), cols)
    val current by rememberUpdatedState(saved)
    val editor = remember(sizeClass, cols) {
        val least = ProgressLayoutStore.SIZES.minOf(::columns)
        TileEditor(
            // As on the page, a later card fills a gap it fits in.
            grid = TileGrid(cols, dense = true),
            limits = { TileLimits(least, cols, EDIT_ROWS, EDIT_ROWS, stepW = least) },
            newTile = { id -> GridTile(id, columns(current.firstOrNull { it.id == id }?.size ?: "full"), EDIT_ROWS) },
        )
    }
    editor.update(
        pages = listOf(saved.filter { !it.hidden && offered(it) }.map { GridTile(it.id, columns(it.size), EDIT_ROWS) }),
        page = 0,
        enabled = layout != null,
        editing = editing,
        onStart = { onEditing(true) },
        onStop = { onEditing(false) },
        onSave = { layout?.save(sizeClass, ProgressLayoutStore.arranged(saved, it.first(), sizeClass, cols, ::offered)) },
        copy = { saved },
        restore = { old -> layout?.save(sizeClass, (old as List<*>).filterIsInstance<CardPlacement>()) },
    )
    return editor
}

/** The height of every card while the layout is edited. */
private const val EDIT_ROWS = 2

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

/** Fitness, fatigue and form now, their history, and where the plan and the next goal lead. */
@Composable
private fun FormCard(state: ProgressUiState, cursor: ChartCursorState, onIntent: (ProgressIntent) -> Unit, onOpenDay: ((String) -> Unit)?) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        CardHead(daftString("training.form"), state.range) { onIntent(ProgressIntent.SetRange(it)) }
        FactTiles(
            listOf(
                Fact(daftString("training.fitness"), "${state.currentCtl.roundToInt()}", dot = colors.accentFill),
                Fact(daftString("training.fatigue"), "${state.currentAtl.roundToInt()}", dot = colors.dangerFill),
                Fact(daftString("training.form"), Load.signed(state.currentTsb), if (state.formLabel.isBlank()) null else daftString(Load.formLabelKey(state.currentTsb)), dot = if (state.currentTsb >= 0) colors.goodFill else colors.warnFill),
            ),
            Modifier.padding(vertical = 8.dp),
            minWidth = 88.dp,
        )
        PmcChart(points = state.pmcPoints, cursorState = cursor, modifier = Modifier.fillMaxWidth().height(180.dp))
        Text(daftString("kmp.progress.formNote"), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        FormOutlook(state, onOpenDay)
    }
}

/** Last night against what is normal for the rider, over the trend of the nights. */
@Composable
private fun HealthCard(state: ProgressUiState, cursor: ChartCursorState, onIntent: (ProgressIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        CardHead(daftString("training.health"), state.healthRange) { onIntent(ProgressIntent.SetHealthRange(it)) }
        val night = state.night
        if (night != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (night.day == state.today) daftString("hc.lastNight") else dayText(night.day), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                when (night.readiness) {
                    "ready" -> Text(daftString("training.ready"), style = MaterialTheme.typography.labelMedium, color = colors.good)
                    "take-care" -> Text(daftString("training.takeCare"), style = MaterialTheme.typography.labelMedium, color = colors.warn)
                    "rest" -> Text(daftString("training.rest"), style = MaterialTheme.typography.labelMedium, color = colors.danger)
                }
            }
            val facts = buildList {
                night.hrv?.let {
                    val note = if (night.hrvState != null) {
                        "${daftString("hc.${night.hrvState}")} (${night.hrvLow?.roundToInt()}–${night.hrvHigh?.roundToInt()})"
                    } else daftString("hc.rangeAfter")
                    add(Fact(daftString("training.hrv"), "${it.roundToInt()} ms", note, warn = night.hrvState == "below"))
                }
                night.restingHr?.let {
                    add(Fact(daftString("training.restingHr"), "${it.roundToInt()} bpm", night.restingDiff?.let { d ->
                        val n = d.roundToInt()
                        "${if (n > 0) "+" else if (n < 0) "−" else "±"}${abs(n)} ${daftString("hc.vs30")}"
                    }))
                }
                night.sleepSeconds?.let { s ->
                    val min = (s / 60).roundToInt()
                    add(Fact(daftString("training.sleep"), "${min / 60}:${(min % 60).toString().padStart(2, '0')}", night.sleepScore?.let { daftString("hc.score", mapOf("n" to it.roundToInt())) }))
                }
                night.bodyBattery?.let { add(Fact(daftString("training.bodyBattery"), "${it.roundToInt()}")) }
                night.respiration?.let {
                    add(Fact(daftString("kmp.health.breathing"), "${oneDecimal(it)} /min", night.respirationDiff?.let { d -> "${signedOne(d)} ${daftString("hc.vs30")}" }))
                }
                night.spo2?.let { add(Fact(daftString("kmp.health.oxygen"), "${it.roundToInt()} %")) }
                night.skinTempDelta?.let { add(Fact(daftString("kmp.health.skinTemp"), "${signedOne(it)} °C", daftString("kmp.health.vsNormal"))) }
                night.vo2max?.let { add(Fact("VO2max", oneDecimal(it.value), changeNote(it))) }
                night.bodyFat?.let { add(Fact(daftString("kmp.health.bodyFat"), "${oneDecimal(it.value)} %", changeNote(it))) }
            }
            if (facts.isNotEmpty()) FactTiles(facts, Modifier.padding(vertical = 8.dp))
            if (night.stages.isNotEmpty()) SleepStages(night.stages)
        }
        if (state.healthPoints.any { it.hrv != null || it.restingHr != null }) {
            HealthTrendPanel(points = state.healthPoints, cursorState = cursor, smoothDays = state.healthSmoothDays)
        }
    }
}

private fun oneDecimal(v: Double): String = ((v * 10).roundToInt() / 10.0).toString()

private fun signedOne(v: Double): String {
    val r = (v * 10).roundToInt() / 10.0
    return "${if (r > 0) "+" else if (r < 0) "−" else "±"}${abs(r)}"
}

@Composable
private fun changeNote(v: BodyValue): String? =
    v.change?.let { daftString("kmp.health.since", mapOf("change" to signedOne(it), "day" to dayText(v.since.orEmpty()))) }

/** Deep, REM and light sleep as one bar, with their times under it. */
@Composable
private fun SleepStages(seconds: List<Double>) {
    val colors = DaftThemeTokens.colors
    val shades = listOf(1f, 0.6f, 0.3f).map { colors.accentFill.copy(alpha = it) }
    val names = listOf(daftString("kmp.health.deep"), daftString("kmp.health.rem"), daftString("kmp.health.light"))
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            seconds.forEachIndexed { i, s -> if (s > 0) Box(Modifier.weight(s.toFloat()).fillMaxHeight().background(shades[i])) }
        }
        ChartLegend(
            seconds.mapIndexedNotNull { i, s ->
                val min = (s / 60).roundToInt()
                if (min > 0) shades[i] to "${names[i]} ${min / 60}:${(min % 60).toString().padStart(2, '0')}" else null
            },
        )
    }
}

@Composable
private fun CardHead(title: String, range: ProgressRange, onRange: (ProgressRange) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = DaftThemeTokens.colors.ink)
        RangeSelect(range, onRange)
    }
}
