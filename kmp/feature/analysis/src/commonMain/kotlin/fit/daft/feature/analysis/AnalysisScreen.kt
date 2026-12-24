package fit.daft.feature.analysis

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import fit.daft.ui.charts.hidesReadOut
import fit.daft.ui.designsystem.DaftFullScreen
import fit.daft.ui.designsystem.tone
import kotlin.math.abs
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftOverflowMenu
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.analysis.RunIntervals
import fit.daft.training.model.AiNote
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartViewportState
import fit.daft.ui.charts.PowerDurationChart
import fit.daft.ui.charts.RideAnalysisChart
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftErrorState
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftNumericStyles
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.vector.ImageVector
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.dismissOnEscape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import fit.daft.ui.charts.RideSeriesToggles
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.charts.ChartXMode
import fit.daft.ui.charts.hasDistanceAxis
import fit.daft.ui.designsystem.DaftSlimSwitch
import fit.daft.ui.maps.RouteMapPanel
import fit.daft.ui.maps.RouteMapStyle
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Stateful post-ride analysis entry point (`<ride-page>`) backed by [AnalysisController].
 * All cross-feature actions are exposed as pure callbacks.
 */
@Composable
fun AnalysisScreen(
    controller: AnalysisController,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onBack: () -> Unit = {},
    onShareRide: (String) -> Unit = {},
    onCreateSegment: (rideId: String, startSec: Int, endSec: Int) -> Unit = { _, _, _ -> },
    onExportFit: (rideId: String, fileName: String, fitBytes: ByteArray) -> Unit = { _, _, _ -> },
    onDeleteRide: (String) -> Unit = {},
    preferNativeMap: Boolean = true,
    headerLeading: (@Composable () -> Unit)? = null,
    /** Under the notes: the challenges this ride completes. */
    challengesSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(state.deleted) {
        if (state.deleted) onDeleteRide(state.rideId)
    }

    AnalysisContent(
        state = state,
        cursorState = controller.cursorState,
        viewportState = controller.viewportState,
        windowSizeClass = windowSizeClass,
        onIntent = { intent -> scope.launch { controller.handle(intent) } },
        onBack = onBack,
        onShareRide = onShareRide,
        onCreateSegment = {
            val (startSec, endSec) = controller.currentSegmentBounds()
            onCreateSegment(state.rideId, startSec, endSec)
        },
        onExportFit = {
            val payload = controller.exportFitPayload()
            if (payload != null) {
                onExportFit(state.rideId, payload.first, payload.second)
            }
        },
        onDeleteRide = {
            scope.launch {
                controller.handle(AnalysisIntent.DeleteCurrentRide)
            }
        },
        preferNativeMap = preferNativeMap,
        headerLeading = headerLeading,
        challengesSlot = challengesSlot,
        modifier = modifier,
    )
}

/**
 * Stateless post-ride analysis screen supporting `COMPACT`, `MEDIUM`, and `EXPANDED` layouts.
 * Used directly by headless render smoke tests.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnalysisContent(
    state: AnalysisUiState,
    cursorState: ChartCursorState,
    viewportState: ChartViewportState,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onIntent: (AnalysisIntent) -> Unit = {},
    onBack: () -> Unit = {},
    onShareRide: (String) -> Unit = {},
    onCreateSegment: () -> Unit = {},
    onExportFit: () -> Unit = {},
    onDeleteRide: () -> Unit = {},
    preferNativeMap: Boolean = true,
    headerLeading: (@Composable () -> Unit)? = null,
    /** Under the notes: the challenges this ride completes. */
    challengesSlot: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val summary = state.summary
    val isExpanded = windowSizeClass == DaftWindowSizeClass.EXPANDED
    val isCompact = windowSizeClass == DaftWindowSizeClass.COMPACT

    if (state.crop.isOpen) {
        CropRideDialog(
            crop = state.crop,
            onUpdateBounds = { s, e -> onIntent(AnalysisIntent.UpdateCropBounds(s, e)) },
            onRequestConfirm = { onIntent(AnalysisIntent.RequestCropConfirm) },
            onCancelConfirm = { onIntent(AnalysisIntent.CancelCropConfirm) },
            onConfirmApply = { onIntent(AnalysisIntent.ConfirmApplyCrop) },
            onDismiss = { onIntent(AnalysisIntent.DismissCropDialog) },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .hidesReadOut(cursorState)
            .verticalScroll(rememberScrollState())
            .daftPageInsets()
            .padding(if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        // Header + Action Bar
        HeaderBar(
            state = state,
            isCompact = isCompact,
            headerLeading = headerLeading,
            onBack = onBack,
            onShareRide = { onShareRide(state.rideId) },
            onCreateSegment = onCreateSegment,
            onExportFit = onExportFit,
            onCrop = { onIntent(AnalysisIntent.OpenCropDialog) },
            onUndoCrop = { onIntent(AnalysisIntent.UndoCrop) },
            onDelete = onDeleteRide,
        )

        if (state.statusMessage != null) {
            StatusBanner(
                message = state.statusMessage,
                onDismiss = { onIntent(AnalysisIntent.DismissStatus) },
            )
        }

        if (state.isLoading) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = colors.accent)
            }
            return@Column
        }

        if (state.errorMessage != null || summary == null) {
            DaftErrorState(
                title = daftString("kmp.analysis.unavailable"),
                message = state.errorMessage ?: daftString("kmp.analysis.rideNotFound"),
                retryLabel = if (state.rideId.isNotBlank()) "Retry" else null,
                onRetry = if (state.rideId.isNotBlank()) {
                    { onIntent(AnalysisIntent.Load(state.rideId)) }
                } else {
                    null
                },
            )
            return@Column
        }

        // Summary-only notice when raw FIT telemetry is absent/trimmed
        if (!state.hasSamples) {
            SummaryOnlyBanner()
        }

        // Hero KPI strip
        if (state.isRun) {
            RunKpiGrid(summary = summary, run = state.runAnalysis, windowSizeClass = windowSizeClass)
        } else {
            CyclingKpiGrid(summary = summary, ride = state.rideAnalysis, windowSizeClass = windowSizeClass)
        }

        // Notes right under the tiles, as in the Capacitor app.
        NotesCard(state.rideId, state.riderNotes, state.aiNotes, { onIntent(AnalysisIntent.SaveRiderNotes(it)) }, { onIntent(AnalysisIntent.RemoveAiNote(it)) })

        challengesSlot()

        ActivitySections(state, cursorState, viewportState, isExpanded, preferNativeMap, onIntent)
    }
}

/**
 * Someone else's ride as [AnalysisController.showShared] reads it: the same chart, map and cards as
 * the rider's own page, without anything to change. The page around it scrolls.
 */
@Composable
fun SharedRideSections(controller: AnalysisController, windowSizeClass: DaftWindowSizeClass, preferNativeMap: Boolean = true) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        ActivitySections(
            state, controller.cursorState, controller.viewportState, windowSizeClass == DaftWindowSizeClass.EXPANDED, preferNativeMap,
        ) { intent -> scope.launch { controller.handle(intent) } }
    }
}

/** Chart, map and intervals, then the cards of the sport; side by side when [isExpanded]. */
@Composable
private fun ActivitySections(
    state: AnalysisUiState,
    cursorState: ChartCursorState,
    viewportState: ChartViewportState,
    isExpanded: Boolean,
    preferNativeMap: Boolean,
    onIntent: (AnalysisIntent) -> Unit,
) {
    val telemetryAndIntervals: @Composable () -> Unit = {
        // Synchronized telemetry chart + GPS map + elevation
        if (state.hasSamples) {
            TelemetrySection(
                state = state,
                cursorState = cursorState,
                viewportState = viewportState,
                isExpanded = isExpanded,
                preferNativeMap = preferNativeMap,
                onIntent = onIntent,
            )
        }

        // Interval Accordion (cycling & running)
        if (state.hasSamples && state.rideAnalysis != null) {
            IntervalAccordionCard(
                state = state,
                onIntent = onIntent,
            )
        }

    }
    val insightsAndNotes: @Composable () -> Unit = {
        // Sport-specific analytical cards
        if (state.isRun) {
            RunAnalysisSections(
                state = state,
                onFocusRange = { a, b -> onIntent(AnalysisIntent.FocusRange(a, b)) },
            )
        } else {
            CyclingAnalysisSections(
                state = state,
                isExpanded = false, // single-column layout: the desktop right pane is narrow
                onSelectClimb = { idx -> onIntent(AnalysisIntent.SelectClimb(idx)) },
                onFocusRange = { a, b -> onIntent(AnalysisIntent.FocusRange(a, b)) },
            )
        }

        // Ratings and gear (notes sit under the tiles, as in the Capacitor app)
        if (!state.readOnly) RatingsNotesGearSection(
            state = state,
            isExpanded = false, // single-column layout: the desktop right pane is narrow
            onSetRpe = { onIntent(AnalysisIntent.SetRpe(it)) },
            onSetFeel = { onIntent(AnalysisIntent.SetFeelRating(it)) },
            onAssignBike = { onIntent(AnalysisIntent.AssignBike(it)) },
            onAssignShoe = { onIntent(AnalysisIntent.AssignShoe(it)) },
        )
    }
    if (isExpanded) {
        // Desktop: two panes. Chart, map and intervals on the left; analysis cards and notes on the right.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) { telemetryAndIntervals() }
            Column(Modifier.weight(2f), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) { insightsAndNotes() }
        }
    } else {
        telemetryAndIntervals()
        insightsAndNotes()
    }
}

/** "2026-12-15 · 18:43 · Indoor ride": the day, the start time and the kind of activity (Capacitor header). */
@Composable
internal fun activityHeaderLine(state: AnalysisUiState): String {
    val summary = state.summary ?: return ""
    val family = if (state.isRun) "running" else "cycling"
    val locale = fit.daft.ui.designsystem.i18n.LocalDaftLocale.current
    fun known(key: String): String? = fit.daft.ui.designsystem.i18n.DaftStrings.t(key, locale = locale).takeIf { it != key }
    val kind = summary.subSport?.takeIf { it.isNotBlank() }?.let { known("sport.sub.$family.${it.lowercase()}") }
        ?: summary.sport?.let { known("sport.${it.lowercase()}") }
        ?: known("sport.$family")
        ?: if (state.isRun) "Running" else "Cycling"
    val time = summary.start.takeIf { it > 0L }?.let { AnalysisFormatters.clockOfDay(it) }
    return listOfNotNull(summary.day, time, kind).joinToString(" · ")
}

@OptIn(ExperimentalLayoutApi::class)
/** When, what sport and where the activity came from. */
@Composable
private fun HeaderDetails(state: AnalysisUiState, source: String) {
    val colors = DaftThemeTokens.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = activityHeaderLine(state),
            style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
            color = colors.muted,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = source,
            style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
            color = colors.ink,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(colors.surface2)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun HeaderBar(
    state: AnalysisUiState,
    isCompact: Boolean,
    headerLeading: (@Composable () -> Unit)?,
    onBack: () -> Unit,
    onShareRide: () -> Unit,
    onCreateSegment: () -> Unit,
    onExportFit: () -> Unit,
    onCrop: () -> Unit,
    onUndoCrop: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val summary = state.summary
    val title = summary?.name?.takeIf { it.isNotBlank() } ?: if (state.isRun) "Run" else "Ride"
    val source = if (state.isExternal) (summary?.source ?: "External") else "DAFT.fit"
    var confirmDelete by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = if (isCompact) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = DaftIcons.ArrowBack,
                contentDescription = daftString("analysis.back"),
                tint = colors.ink,
            )
        }
        Column(modifier = Modifier.weight(1f).padding(top = if (isCompact) 0.dp else 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary != null) {
                if (!isCompact) HeaderDetails(state, source)
            }
        }
        if (headerLeading != null) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { headerLeading() }
        }
        if (summary != null) {
            IconButton(onClick = onShareRide) {
                Icon(DaftIcons.Share, contentDescription = daftString("kmp.analysis.shareRide"), tint = colors.ink)
            }
            IconButton(onClick = { confirmDelete = true }) {
                Icon(DaftIcons.Delete, contentDescription = daftString("kmp.analysis.deleteRide"), tint = colors.ink)
            }
            val more = analysisMenuItems(state, onCreateSegment, onExportFit, onCrop, onUndoCrop)
            if (more.isNotEmpty()) {
                DaftOverflowMenu(
                    contentDescription = daftString("kmp.analysis.moreRideActions"),
                    items = more,
                )
            }
        }
    }
    // On a phone the buttons leave too little room beside them.
    if (isCompact && summary != null) {
        Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { HeaderDetails(state, source) }
    }
    if (confirmDelete) {
        DaftDialog(
            title = daftString("kmp.analysis.deleteThisRide"),
            onDismissRequest = { confirmDelete = false },
            confirmLabel = daftString("common.delete"),
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) {
            Text(daftString("kmp.analysis.theRideAndIts"), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
    }
}

/** Secondary ride actions (Delete has its own button in the header, as in the Capacitor app). */
@Composable
internal fun analysisMenuItems(
    state: AnalysisUiState,
    onCreateSegment: () -> Unit,
    onExportFit: () -> Unit,
    onCrop: () -> Unit,
    onUndoCrop: () -> Unit = {},
): List<DaftMenuItem> = buildList {
    if (state.hasGps && state.hasSamples) add(DaftMenuItem(daftString("kmp.analysis.createSegment"), DaftIcons.LocationOn, onClick = onCreateSegment))
    if (state.hasRawFit) add(DaftMenuItem(daftString("kmp.analysis.exportFit"), DaftIcons.Download, onClick = onExportFit))
    if (state.canCrop) add(DaftMenuItem(daftString("rcrop.save"), DaftIcons.Edit, onClick = onCrop))
    if (state.canUndoCrop) add(DaftMenuItem(daftString("rcrop.undo"), DaftIcons.SkipPrevious, onClick = onUndoCrop))
}

@Composable
private fun StatusBanner(message: String, onDismiss: () -> Unit) {
    val tone = DaftThemeTokens.colors.let { it.tone(it.accent) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tone.container, RoundedCornerShape(DaftThemeTokens.radii.medium))
            .padding(start = DaftThemeTokens.spacing.s3),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = message, style = MaterialTheme.typography.bodySmall, color = tone.content, modifier = Modifier.weight(1f))
        IconButton(onClick = onDismiss) {
            Icon(DaftIcons.Close, contentDescription = daftString("kmp.common.dismiss"), tint = tone.content, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun SummaryOnlyBanner() {
    val tone = DaftThemeTokens.colors.let { it.tone(it.warn) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tone.container, RoundedCornerShape(DaftThemeTokens.radii.medium))
            .padding(DaftThemeTokens.spacing.s3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
    ) {
        Icon(
            imageVector = DaftIcons.Description,
            contentDescription = null,
            tint = tone.content,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = daftString("kmp.analysis.rawTelemetryUnavailableShowing"),
            style = MaterialTheme.typography.bodySmall,
            color = tone.content,
        )
    }
}

@Composable
private fun CyclingKpiGrid(
    summary: fit.daft.training.model.RideSummary,
    ride: RideAnalysis.RideAnalysisResult?,
    windowSizeClass: DaftWindowSizeClass,
) {
    val units = LocalDaftUnits.current
    val np = ride?.np?.toDouble() ?: summary.np
    val avgHr = ride?.avgHr?.toDouble() ?: summary.avgHr
    val ef = ride?.ef ?: summary.ef
    val dec = ride?.decoupling ?: summary.decoupling
    val items = listOf(
        Triple("Duration", AnalysisFormatters.hoursMinutes(summary.duration.roundToInt()), null),
        Triple("Distance", summary.distance?.let { AnalysisFormatters.formatOneDec(units.ofMeters(it)) } ?: "--", units.distance),
        Triple("Work", summary.kj?.let { it.roundToInt().toString() } ?: "--", "kJ"),
        Triple(daftString("kmp.analysis.avgPower"), summary.avgPower?.let { it.roundToInt().toString() } ?: "--", "W"),
        Triple("NP", np?.let { it.roundToInt().toString() } ?: "--", "W"),
        Triple("IF", summary.intensity?.let { AnalysisFormatters.formatTwoDec(it) } ?: "--", null),
        Triple("TSS", summary.tss?.let { AnalysisFormatters.formatOneDec(it) } ?: "--", null),
        Triple("VI", summary.vi?.let { AnalysisFormatters.formatTwoDec(it) } ?: "--", null),
        Triple(daftString("kmp.analysis.avgHr"), avgHr?.let { it.roundToInt().toString() } ?: "--", "bpm"),
        Triple("EF", ef?.let { AnalysisFormatters.formatTwoDec(it) } ?: "--", null),
        Triple("Decoupling", dec?.let { "${AnalysisFormatters.formatOneDec(it)}%" } ?: "--", null),
    )
    KpiGrid(items, windowSizeClass)
}

@Composable
private fun RunKpiGrid(
    summary: fit.daft.training.model.RideSummary,
    run: RunAnalysis.RunAnalysisResult?,
    windowSizeClass: DaftWindowSizeClass,
) {
    val units = LocalDaftUnits.current
    val avgPace = run?.pace ?: summary.avgSpeed?.takeIf { it > 0.5 }?.let { 1000.0 / it }
        ?: summary.distance?.takeIf { it > 0.0 && summary.duration > 0.0 }?.let { summary.duration / it * 1000.0 }
    val gapPace = run?.gapPace ?: summary.gapSpeed?.takeIf { it > 0.5 }?.let { 1000.0 / it }
    val ngp = run?.ngpPace ?: summary.ngp?.takeIf { it > 0.5 }?.let { 1000.0 / it }
    val avgHr = run?.avgHr?.toDouble() ?: summary.avgHr
    val gain = run?.gain?.toDouble() ?: summary.elevationGain
    val dec = run?.decoupling ?: summary.runDecoupling
    val items = listOf(
        Triple("Duration", AnalysisFormatters.hoursMinutes(run?.movingSeconds ?: summary.duration.roundToInt()), null),
        Triple("Distance", summary.distance?.let { AnalysisFormatters.formatOneDec(units.ofMeters(it)) } ?: "--", units.distance),
        Triple(daftString("kmp.analysis.avgPace"), AnalysisFormatters.formatPaceFromSeconds(avgPace?.let(units::ofSecPerKm)), units.pace),
        Triple("GAP", AnalysisFormatters.formatPaceFromSeconds(gapPace?.let(units::ofSecPerKm)), units.pace),
        Triple("NGP", AnalysisFormatters.formatPaceFromSeconds(ngp?.let(units::ofSecPerKm)), units.pace),
        Triple(daftString("kmp.analysis.avgHr"), avgHr?.let { it.roundToInt().toString() } ?: "--", "bpm"),
        Triple(daftString("kmp.analysis.elevGain"), gain?.let { units.ofHeight(it).roundToInt().toString() } ?: "--", units.height),
        Triple("Decoupling", dec?.let { "${AnalysisFormatters.formatOneDec(it)}%" } ?: "--", null),
    )
    KpiGrid(items, windowSizeClass)
}

@Composable
private fun KpiGrid(
    items: List<Triple<String, String, String?>>,
    windowSizeClass: DaftWindowSizeClass,
) {
    val columns = when (windowSizeClass) {
        DaftWindowSizeClass.COMPACT -> 3
        DaftWindowSizeClass.MEDIUM -> 4
        DaftWindowSizeClass.EXPANDED -> 6
    }
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        items.chunked(columns).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                row.forEach { (label, value, unit) ->
                    DaftMetricTile(
                        label = label,
                        value = value,
                        unit = unit,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        explain = true,
                    )
                }
                repeat(columns - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** One chart series the rider can show or hide. */
internal data class SeriesOption(val key: String, val label: String, val toggle: (RideSeriesToggles) -> RideSeriesToggles, val isOn: (RideSeriesToggles) -> Boolean)

/** The series this ride has data for, in the Capacitor order (run: pace + GAP; ride: power, target, W'bal, speed), then HR, cadence, elevation, SmO2, core temp. */
internal fun availableSeries(state: AnalysisUiState): List<SeriesOption> = buildList {
    if (state.isRun) {
        add(SeriesOption("speed", "Pace", { it.copy(speed = !it.speed) }, { it.speed }))
        add(SeriesOption("gap", "GAP", { it.copy(gap = !it.gap) }, { it.gap }))
    } else {
        add(SeriesOption("power", "Power", { it.copy(power = !it.power) }, { it.power }))
        if (state.hasTarget) add(SeriesOption("target", "Target", { it.copy(target = !it.target) }, { it.target }))
        add(SeriesOption("wbal", "W'bal", { it.copy(wbal = !it.wbal) }, { it.wbal }))
        add(SeriesOption("speed", "Speed", { it.copy(speed = !it.speed) }, { it.speed }))
    }
    if (state.hasHr) add(SeriesOption("hr", "HR", { it.copy(heartRate = !it.heartRate) }, { it.heartRate }))
    if (state.hasCadence) add(SeriesOption("cadence", "Cadence", { it.copy(cadence = !it.cadence) }, { it.cadence }))
    if (state.elevations.any { it != null }) add(SeriesOption("elevation", "Elevation", { it.copy(elevation = !it.elevation) }, { it.elevation }))
    if (state.hasSmo2) add(SeriesOption("smo2", "SmO2", { it.copy(smo2 = !it.smo2) }, { it.smo2 }))
    if (state.hasCoreTemp) add(SeriesOption("coreTemp", "CoreTemp", { it.copy(coreTemp = !it.coreTemp) }, { it.coreTemp }))
}

/** "Series · n" button; its popover holds check-mark filter chips, one per series. */
@Composable
internal fun SeriesMenu(
    series: List<SeriesOption>,
    toggles: RideSeriesToggles,
    onIntent: (AnalysisIntent) -> Unit,
    initiallyOpen: Boolean = false,
) {
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf(initiallyOpen) }
    val count = series.count { it.isOn(toggles) }
    val label = daftString("kmp.analysis.series", mapOf("n" to count, "total" to series.size))
    // Series names stay English on the option (tests, files) and are shown in the rider's language here.
    val seriesText = mapOf(
        "Pace" to daftString("analysis.pace"),
        "Power" to daftString("analysis.power"),
        "Target" to daftString("ride.target"),
        "W'bal" to daftString("kmp.ride.wBal"),
        "Speed" to daftString("ride.speed"),
        "HR" to daftString("analysis.hr"),
        "Cadence" to daftString("analysis.cadence"),
        "Elevation" to daftString("analysis.elevation"),
        "CoreTemp" to daftString("kmp.analysis.coreTemp"),
    )
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.DropdownList }) {
            Text(label, color = colors.ink, style = MaterialTheme.typography.labelMedium)
            Icon(DaftIcons.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.surface, modifier = Modifier.dismissOnEscape { open = false }) {
            DaftFilterChips(
                options = series,
                isSelected = { it.isOn(toggles) },
                onToggle = { opt -> onIntent(AnalysisIntent.ToggleSeries(opt.toggle)) },
                labelOf = { seriesText[it.label] ?: it.label },
                wrap = true,
                modifier = Modifier.widthIn(max = 320.dp).padding(horizontal = DaftThemeTokens.spacing.s3, vertical = DaftThemeTokens.spacing.s1),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TelemetrySection(
    state: AnalysisUiState,
    cursorState: ChartCursorState,
    viewportState: ChartViewportState,
    isExpanded: Boolean,
    preferNativeMap: Boolean,
    onIntent: (AnalysisIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val toggles = state.seriesToggles
    val isDark = DaftThemeTokens.colors.bg.red < 0.5f
    var fullScreen by remember { mutableStateOf(false) }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            val series = availableSeries(state)
            val chart: @Composable (Modifier) -> Unit = { m ->
                Box(m) {
                    RideAnalysisChart(
                        samples = state.chartSamples,
                        ftp = state.ftp,
                        toggles = toggles,
                        intervalBands = state.intervalBands,
                        viewportState = viewportState,
                        cursorState = cursorState,
                        climbBands = state.climbBands,
                        xMode = state.chartX,
                        combined = state.chartCombined,
                        isRun = state.isRun,
                        onPick = { onIntent(AnalysisIntent.TapChart(it)) },
                    )
                }
            }
            if (fullScreen) {
                DaftFullScreen(onClose = { fullScreen = false }) {
                    Column(Modifier.fillMaxSize().background(colors.bg).hidesReadOut(cursorState).windowInsetsPadding(WindowInsets.safeDrawing).padding(DaftThemeTokens.spacing.s2)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(state.summary?.name.orEmpty(), style = MaterialTheme.typography.titleMedium, color = colors.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            SeriesMenu(series, toggles, onIntent)
                            ChartAxisControls(state, onIntent)
                            IconButton(onClick = { fullScreen = false }) {
                                Icon(DaftIcons.Close, contentDescription = daftString("common.close"), tint = colors.ink)
                            }
                        }
                        chart(Modifier.fillMaxWidth().weight(1f))
                    }
                }
            }

            // Map and elevation above the chart, as in the Capacitor app (hidden entirely when no GPS)
            if (state.hasGps) {
                DaftSectionHeader(
                    title = daftString("analysis.route"),
                    trailing = {
                        AnalysisTextAction(
                            daftString(if (state.mapCollapsed) "kmp.analysis.showMap" else "kmp.analysis.hideMap"),
                            DaftIcons.LocationOn,
                        ) { onIntent(AnalysisIntent.ToggleMapCollapsed) }
                    },
                )
                if (!state.mapCollapsed) {
                    val mapStyle = if (isDark) RouteMapStyle.DARK else RouteMapStyle.LIGHT
                    val track = state.routeTrack
                    if (track != null) {
                        // The Route card as in the Capacitor app: the trace coloured by a metric, its pickers,
                        // Full screen and the colour scale on the map; the height profile is in full screen.
                        RouteMapPanel(
                            track = track,
                            style = mapStyle,
                            modifier = Modifier.fillMaxWidth().height(if (isExpanded) 320.dp else 280.dp),
                            cursorState = cursorState,
                            segmentHandles = state.activeMapHandles,
                            preferNativeMap = preferNativeMap,
                        )
                    }
                }
            }
            // Chart controls on their own row, as in the Capacitor app: Data menu left, zoom and Full screen right.
            DaftSectionHeader(daftString(if (state.isRun) "kmp.analysis.paceTelemetry" else "kmp.analysis.powerTelemetry"))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
                SeriesMenu(series, toggles, onIntent)
                ChartAxisControls(state, onIntent)
                Spacer(Modifier.weight(1f))
                if (viewportState.zoom > 1.01f || state.selectedRange != null) {
                    AnalysisTextAction(daftString("kmp.analysis.resetZoom"), DaftIcons.ZoomOut) { onIntent(AnalysisIntent.ClearRangeSelection) }
                }
                IconButton(onClick = { fullScreen = true }) {
                    Icon(DaftIcons.Fullscreen, contentDescription = daftString("layout.fullScreen"), tint = colors.ink)
                }
            }
            chart(Modifier.fillMaxWidth().height(if (isExpanded) 240.dp else 190.dp))
        }
    }
}

@Composable
private fun CyclingAnalysisSections(
    state: AnalysisUiState,
    isExpanded: Boolean,
    onSelectClimb: (Int) -> Unit,
    onFocusRange: (Int, Int) -> Unit,
) {
    val ride = state.rideAnalysis

    // Capacitor order: Rep by rep, Heart-rate recovery, Power curve, Power and heart rate,
    // (bike), Endurance, W′ balance and matches, Best efforts, Time in zones.
    RepByRepCard(state.cyclingEfforts, state.cyclingReps)
    HrRecoveryCard(state.cyclingHrRecovery)
    if (state.rideCurve.isNotEmpty() || state.curve90Day.isNotEmpty()) {
        PowerDurationCard(state)
    }
    PowerHrCard(state.powerHr)

    // Planned-vs-Actual Workout Adherence Table
    if (ride != null && ride.reps.isNotEmpty()) {
        PlannedVsActualCard(ride.reps)
    }

    // Climbs List (tap to zoom chart & highlight map)
    if (ride != null && ride.climbs.isNotEmpty()) {
        ClimbsCard(
            climbs = ride.climbs,
            selectedIndex = state.selectedClimbIndex,
            chartTaps = state.chartTaps,
            isRun = state.isRun,
            onSelectClimb = onSelectClimb,
        )
    }

    EnduranceCard(ride?.ef ?: state.summary?.ef, ride?.decoupling ?: state.summary?.decoupling)
    WbalCard(ride?.wbal, state.ftp, onFocusRange)
    DurabilityCard(ride?.durability.orEmpty())
    BestEffortsCard(ride?.bests.orEmpty())
    TimeInZonesCard(ride?.powerZones, ride?.hrZones)

    // Cycling Insights
    if (state.cyclingEfforts.isNotEmpty() || state.cyclingHrRecovery.isNotEmpty()) {
        CyclingInsightsCard(
            efforts = state.cyclingEfforts,
            reps = state.cyclingReps,
            hrRecovery = state.cyclingHrRecovery,
        )
    }
}

@Composable
private fun PowerDurationCard(
    state: AnalysisUiState,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = daftString(if (state.isRun) "analysis.runPowerCurveTitle" else "analysis.rideCurveTitle"),
                trailing = {
                    if (state.cpModel != null) {
                        Text(
                            text = daftString("kmp.analysis.cpW", mapOf("w" to "${state.cpModel.cpWatts.roundToInt()}")),
                            style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
                            color = colors.accent,
                        )
                    }
                },
            )
            Box(modifier = Modifier.fillMaxWidth().height(180.dp)) {
                PowerDurationChart(
                    rideCurve = state.rideCurve,
                    curve90Day = state.curve90Day,
                    allTimeCurve = state.curveAllTime,
                    cpModel = state.cpModel,
                    primaryLabel = if (state.isRun) daftString("analysis.thisRun") else null,
                )
            }
        }
    }
}

@Composable
private fun PlannedVsActualCard(reps: List<RideAnalysis.PlannedRepComparison>) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.analysis.plannedVsActual"))
            reps.forEachIndexed { idx, rep ->
                val statusColor = when (rep.status.lowercase()) {
                    "hit", "on_target" -> colors.goodFill
                    "over" -> colors.warnFill
                    else -> colors.danger
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = daftString("kmp.analysis.rep", mapOf("n" to "${rep.rep ?: (idx + 1)}")),
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = colors.ink,
                        modifier = Modifier.width(64.dp),
                    )
                    Text(
                        text = daftString("kmp.analysis.planW", mapOf("w" to "${rep.planned.roundToInt()}")),
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = colors.muted,
                    )
                    Text(
                        text = daftString("kmp.analysis.actualW", mapOf("w" to "${rep.actual ?: "--"}")),
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = colors.ink,
                    )
                    Text(
                        text = rep.delta?.let { "${if (it >= 0) "+" else ""}$it W" } ?: "--",
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = statusColor,
                    )
                }
                if (idx < reps.lastIndex) {
                    HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

@Composable
private fun ClimbsCard(
    climbs: List<RideAnalysis.AnalysedClimb>,
    selectedIndex: Int?,
    chartTaps: Int,
    isRun: Boolean,
    onSelectClimb: (Int) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.analysis.climbsN", mapOf("n" to "${climbs.size}")))
            IntervalNote(daftString("it.climbRule"))
            climbs.forEachIndexed { idx, ac ->
                val c = ac.climb
                val selected = selectedIndex == idx
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewOnChartTap(selected, chartTaps)
                        .clip(shape)
                        .background(colors.surface2, shape)
                        .then(if (selected) Modifier.border(2.dp, colors.accent, shape) else Modifier)
                        .clickable { onSelectClimb(idx) }
                        .padding(DaftThemeTokens.spacing.s2),
                ) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = daftString("kmp.analysis.climbN", mapOf("n" to "${idx + 1}")) + (c.category?.let { "  |  " + daftString("kmp.analysis.climbCat", mapOf("cat" to it)) }.orEmpty()),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.ink,
                        )
                        Text(
                            text = "${AnalysisFormatters.formatKm(c.length.toDouble())}  |  +${c.gain} m  |  ${AnalysisFormatters.formatOneDec(c.grade)}%",
                            style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                            color = colors.muted,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = ac.stats?.avgPower?.let { "$it W" } ?: AnalysisFormatters.formatDuration(c.seconds),
                            style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                            color = colors.ink,
                        )
                    }
                }
                if (selected) IntervalDetails(climbDetailItems(ac, isRun))
                }
            }
        }
    }
}

@Composable
private fun CyclingInsightsCard(
    efforts: List<Insights.EffortSummary>,
    reps: List<Insights.RepSummary>,
    hrRecovery: List<Insights.HrRecoveryItem>,
) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.analysis.insights"))
            if (efforts.isNotEmpty()) {
                val top = efforts.maxByOrNull { it.avgPower ?: 0 }
                if (top != null) {
                    Text(
                        text = daftString("kmp.analysis.peakWork", mapOf("w" to "${top.avgPower ?: "--"}", "pct" to "${top.pctFtp ?: "--"}", "dur" to AnalysisFormatters.formatDurationShort(top.duration))),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                }
            }
            if (reps.isNotEmpty()) {
                val lastFade = reps.lastOrNull { it.fadePct != null }?.fadePct
                if (lastFade != null) {
                    Text(
                        text = daftString("kmp.analysis.repFade", mapOf("pct" to AnalysisFormatters.formatOneDec(lastFade))),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                }
            }
            if (hrRecovery.isNotEmpty()) {
                val bestDrop = hrRecovery.mapNotNull { it.drop60s }.maxOrNull()
                if (bestDrop != null) {
                    Text(
                        text = daftString("kmp.analysis.hrRecovery", mapOf("bpm" to "$bestDrop")),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                }
            }
        }
    }
}

@Composable
private fun RunAnalysisSections(
    state: AnalysisUiState,
    onFocusRange: (Int, Int) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val ride = state.rideAnalysis
    val run = state.runAnalysis
    // Capacitor order for a run: the ride insights (rep by rep, heart-rate recovery, power curve,
    // power and heart rate), the run insights (pace curve, form by gradient, thirds), the run cards
    // (pace, running dynamics, splits) and the ride cards (endurance, W′, durability, bests, zones).
    ride?.let { RunRepByRepCard(it) }
    HrRecoveryCard(state.cyclingHrRecovery)
    if (state.rideCurve.isNotEmpty()) PowerDurationCard(state)
    PowerHrCard(state.powerHr)
    RunCurveCard(state.runCurve)
    RunGradeCard(state.runGrade)
    RunThirdsCard(state.runThirdsRows)
    if (run != null) {
        RunPaceCard(run, state.runPowerThreshold?.watts)
        RunDynamicsCard(run.dynamics)
        RunSplitsCard(run, onFocusRange)
    }
    EnduranceCard(ride?.ef, ride?.decoupling)
    WbalCard(ride?.wbal, state.ftp, onFocusRange)
    DurabilityCard(ride?.durability.orEmpty())
    BestEffortsCard(ride?.bests.orEmpty())
    TimeInZonesCard(ride?.powerZones, ride?.hrZones, runPower = state.runPowerThreshold, isRun = true, hasRunPower = run?.avgPower != null)
}

private val INTERVAL_SOURCES = mapOf(
    "workout" to "it.src.workout",
    "laps" to "it.src.laps",
    "detected" to "it.src.detected",
    "detected-pace" to "it.src.detectedPace",
    "splits" to "it.src.splits",
    "mine" to "it.src.mine",
)

/** A set of similar reps in one line: 6 × 800 m @ 3:42 /km, 1:30 recovery, last 3 % slower than the first. */
@Composable
internal fun setLine(set: RunIntervals.RepSet): String {
    val speed = set.avgSpeed
    val fade = set.fade
    return "${set.reps} × ${set.label}" +
        (if (speed != null && speed > 0) " @ ${AnalysisFormatters.formatPaceFromSpeed(speed)} /km" else "") +
        (set.restS?.takeIf { it > 0 }?.let { daftString("it.recoveryAfter", mapOf("time" to AnalysisFormatters.clock(it))) } ?: "") +
        (if (fade != null && abs(fade) >= 1) daftString(if (fade > 0) "it.fadeSlower" else "it.fadeFaster", mapOf("pct" to "${abs(fade).roundToInt()}")) else "")
}

/** Brings its row into view when a tap on the chart opened it, not when the row itself was tapped. */
@Composable
private fun Modifier.bringIntoViewOnChartTap(open: Boolean, taps: Int): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var seen by remember { mutableIntStateOf(taps) }
    LaunchedEffect(taps) {
        if (taps != seen && open) requester.bringIntoView()
        seen = taps
    }
    return bringIntoViewRequester(requester)
}

@Composable
private fun IntervalAccordionCard(state: AnalysisUiState, onIntent: (AnalysisIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val intervals = state.rideAnalysis?.intervals.orEmpty()
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val hasPower = state.rideAnalysis?.hasPower == true
    val planned = state.rideAnalysis?.intervalSource == "workout"
    val repsByNumber = state.rideAnalysis?.reps.orEmpty().filter { it.rep != null }.associateBy { it.rep }
    val marking = state.editingIntervals && state.intervalChoice == IntervalMode.MINE

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = daftString("analysis.intervals"),
                trailing = {
                    Row {
                        if (state.expandedIntervalIndex != null) {
                            AnalysisTextAction(daftString("kmp.analysis.clearFocus"), DaftIcons.ZoomOut) { onIntent(AnalysisIntent.ClearRangeSelection) }
                        }
                        if (!state.readOnly) {
                            AnalysisTextAction(
                                daftString(if (state.editingIntervals) "ride.done" else "dialog.edit"),
                                if (state.editingIntervals) DaftIcons.Check else DaftIcons.Edit,
                            ) { onIntent(AnalysisIntent.ToggleIntervalEditing) }
                        }
                    }
                },
            )

            if (state.editingIntervals) {
                val modeLabels = IntervalMode.entries.associateWith { daftString(it.key) }
                DaftChipSelect(
                    options = IntervalMode.entries,
                    selected = state.intervalChoice,
                    onSelect = { onIntent(AnalysisIntent.SelectIntervalMode(it)) },
                    labelOf = { modeLabels.getValue(it) },
                    contentDescription = daftString("analysis.intervalsFrom"),
                )
                if (marking) IntervalNote(daftString(if (state.markedStart != null) "it.tapEnd" else "it.tapStart"))
            }
            if (intervals.isNotEmpty()) {
                state.rideAnalysis?.sets.orEmpty().forEach { set ->
                    Text(setLine(set), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.ink)
                }
                IntervalNote(listOfNotNull(INTERVAL_SOURCES[state.activeIntervalSource]?.let { daftString(it) }, daftString("it.tapInterval")).joinToString(" "))
            }

            if (intervals.isEmpty()) {
                IntervalNote(
                    daftString(
                        when {
                            state.intervalChoice == IntervalMode.MINE -> "it.noneMarked"
                            state.intervalChoice == IntervalMode.NONE -> "it.noneChosen"
                            state.isRun -> "it.noneRun"
                            hasPower -> "it.noneRide"
                            else -> "it.noneRideNoPower"
                        },
                    ),
                )
            } else {
                // As the web app: recoveries fold away behind "Show recoveries (n)".
                val rests = intervals.count { it.interval.kind == "rest" }
                var showRests by remember { mutableStateOf(false) }
                if (rests > 0) {
                    AnalysisTextAction(
                        daftString(if (showRests) "analysis.hideRecoveries" else "analysis.showRecoveries", mapOf("count" to "$rests")),
                        DaftIcons.KeyboardArrowDown,
                    ) { showRests = !showRests }
                }
                intervals.forEachIndexed { idx, ai ->
                    val iv = ai.interval
                    val st = ai.stats
                    if (iv.kind == "rest" && !showRests && state.expandedIntervalIndex != idx) return@forEachIndexed
                    val expanded = state.expandedIntervalIndex == idx
                    val rep = if (iv.kind == "work") repsByNumber[iv.rep] else null
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .bringIntoViewOnChartTap(expanded, state.chartTaps)
                            .clip(shape)
                            .background(colors.surface2, shape)
                            .then(if (expanded) Modifier.border(2.dp, colors.accent, shape) else Modifier)
                            .clickable { onIntent(AnalysisIntent.ToggleIntervalExpanded(idx)) }
                            .padding(DaftThemeTokens.spacing.s2),
                        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                            ) {
                                Icon(
                                    imageVector = if (expanded) DaftIcons.KeyboardArrowDown else DaftIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = colors.muted,
                                    modifier = Modifier.size(16.dp),
                                )
                                val label = when {
                                    iv.kind == "work" && iv.rep != null -> daftString("it.rep", mapOf("n" to "${iv.rep}"))
                                    iv.lap != null -> daftString("it.lap", mapOf("n" to "${iv.lap}"))
                                    iv.kind == "rest" -> daftString("analysis.recovery")
                                    else -> iv.kind.replaceFirstChar { it.uppercase() }
                                }
                                Text(label, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            }
                            if (rep != null && rep.status != "done") {
                                Text(
                                    daftString(if (rep.status == "skipped") "analysis.statusSkipped" else "analysis.statusCutShort").uppercase(),
                                    style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.warn,
                                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(colors.recessed).padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = st?.duration?.let { AnalysisFormatters.formatDuration(it) } ?: "--",
                                style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                                color = colors.muted,
                            )
                            // The headline: a run's pace, else watts (against the target), else heart rate.
                            val target = iv.target?.takeIf { it > 0.0 && planned }
                            Text(
                                text = when {
                                    state.isRun && st?.pace != null -> "${AnalysisFormatters.formatPaceFromSeconds(st?.pace)} /km"
                                    state.isRun && st?.avgSpeed != null -> "${AnalysisFormatters.formatPaceFromSpeed(st.avgSpeed)} /km"
                                    hasPower -> (st?.avgPower?.toString() ?: "–") + (target?.let { " / ${it.roundToInt()}" } ?: "") + " W"
                                    else -> "${st?.avgHr ?: "–"} bpm"
                                },
                                style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                                color = colors.ink,
                            )
                            if (marking && iv.kind == "work") {
                                IconButton(onClick = { onIntent(AnalysisIntent.RemoveInterval(idx)) }) {
                                    Icon(DaftIcons.Close, contentDescription = daftString("it.remove", mapOf("n" to "${iv.rep}")), tint = colors.muted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }

                        if (expanded && st != null) {
                            IntervalDetails(intervalDetailItems(st, rep, isWork = iv.kind == "work", isRun = state.isRun, hasPower = hasPower, planned = planned))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RatingsNotesGearSection(
    state: AnalysisUiState,
    isExpanded: Boolean,
    onSetRpe: (Int?) -> Unit,
    onSetFeel: (Int?) -> Unit,
    onAssignBike: (String?) -> Unit,
    onAssignShoe: (String?) -> Unit,
) {
    if (isExpanded) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            RatingsAndGearCard(state, onSetRpe, onSetFeel, onAssignBike, onAssignShoe, Modifier.weight(1f))
        }
    } else {
        RatingsAndGearCard(state, onSetRpe, onSetFeel, onAssignBike, onAssignShoe)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RatingsAndGearCard(
    state: AnalysisUiState,
    onSetRpe: (Int?) -> Unit,
    onSetFeel: (Int?) -> Unit,
    onAssignBike: (String?) -> Unit,
    onAssignShoe: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            DaftSectionHeader(daftString("kmp.analysis.ratingsGear"))

            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(daftString("kmp.analysis.rpe110"), style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, modifier = Modifier.weight(1f))
                    Text(state.rpe?.toString() ?: "–", style = DaftNumericStyles.value(DaftThemeTokens.labelFont), color = colors.ink)
                    if (state.rpe != null) {
                        TextButton(onClick = { onSetRpe(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(daftString("picker.clear"), color = colors.muted)
                        }
                    }
                }
                val rpeLabel = daftString("kmp.analysis.rpe")
                Slider(
                    value = (state.rpe ?: 1).toFloat(),
                    onValueChange = { v -> onSetRpe(v.roundToInt().coerceIn(1, 10)) },
                    valueRange = 1f..10f,
                    steps = 8,
                    colors = SliderDefaults.colors(
                        thumbColor = if (state.rpe != null) colors.accent else colors.muted,
                        activeTrackColor = if (state.rpe != null) colors.accent else colors.borderControl,
                        inactiveTrackColor = colors.surface2,
                        activeTickColor = colors.onAccentFill,
                        inactiveTickColor = colors.muted,
                    ),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = rpeLabel },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
                Text(daftString("kmp.analysis.feel15"), style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted)
                // 0 = not rated yet; tapping the chosen step again clears it.
                DaftSegmentedControl(
                    options = (1..5).toList(),
                    selected = state.feelRating ?: 0,
                    onSelect = { value -> onSetFeel(if (state.feelRating == value) null else value) },
                    labelOf = { "$it" },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.isRun) {
                GearPicker(
                    label = daftString("shoes.title"),
                    items = state.shoes.filter { it.retiredAt == null || it.id == state.assignedShoeId }.map { it.id to it.name },
                    default = state.defaultShoe?.let { daftString("shoes.auto", mapOf("name" to it)) } ?: daftString("shoes.autoNone"),
                    none = daftString("shoes.none"),
                    empty = daftString("kmp.analysis.noShoesConfigured"),
                    selectedId = state.assignedShoeId,
                    onSelect = onAssignShoe,
                )
            } else {
                GearPicker(
                    label = daftString("bikes.bike"),
                    items = state.bikes.filter { it.retiredAt == null || it.id == state.assignedBikeId }.map { it.id to it.name },
                    default = state.defaultBike?.let { daftString("bikes.auto", mapOf("name" to it)) } ?: daftString("bikes.autoNone"),
                    none = daftString("bikes.none"),
                    empty = daftString("kmp.analysis.noBikesConfigured"),
                    selectedId = state.assignedBikeId,
                    onSelect = onAssignBike,
                )
            }
        }
    }
}

/** The bike or shoes a ride counts for: the default of its day, one the rider picks, or none. */
@Composable
private fun GearPicker(
    label: String,
    items: List<Pair<String, String>>,
    default: String,
    none: String,
    empty: String,
    selectedId: String?,
    onSelect: (String?) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, modifier = Modifier.weight(1f))
        if (items.isEmpty()) {
            Text(empty, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        } else {
            val names = items.toMap()
            DaftChipSelect(
                options = listOf<String?>(null) + items.map { it.first } + NO_GEAR,
                selected = selectedId?.takeIf { it == NO_GEAR || it in names },
                onSelect = onSelect,
                labelOf = { if (it == null) default else if (it == NO_GEAR) none else names[it].orEmpty() },
                contentDescription = label,
                modifier = Modifier.widthIn(max = 240.dp),
            )
        }
    }
}

private const val NO_GEAR = "none"

@Composable
private fun NotesCard(
    rideId: String,
    riderNotes: String,
    aiNotes: List<AiNote>,
    onSaveNotes: (String) -> Unit,
    onRemoveAiNote: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var draft by remember(rideId, riderNotes) { mutableStateOf(riderNotes) }

    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            DaftSectionHeader(daftString("kmp.analysis.riderNotes"))
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                placeholder = { Text(daftString("kmp.analysis.addPrivateNotesAbout"), color = colors.muted) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(
                    onClick = { onSaveNotes(draft) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentFill,
                        contentColor = colors.onAccentFill,
                    ),
                ) {
                    Icon(DaftIcons.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(daftString("kmp.analysis.saveNotes"))
                }
            }

            if (aiNotes.isNotEmpty()) {
                HorizontalDivider(color = colors.line)
                aiNotes.forEach { note ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.recessed, shape)
                            .padding(horizontal = DaftThemeTokens.spacing.s3)
                            .padding(bottom = DaftThemeTokens.spacing.s3),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${daftString("rnotes.byAi")} · ${AnalysisFormatters.dayAndTime(note.at)}",
                                style = MaterialTheme.typography.labelMedium, color = colors.muted, modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { onRemoveAiNote(note.id) }) {
                                Icon(DaftIcons.Delete, contentDescription = daftString("rnotes.delete"), tint = colors.muted, modifier = Modifier.size(18.dp))
                            }
                        }
                        Text(
                            text = note.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.ink,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IntervalNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
}

/** A secondary header action: a 48dp text button with a leading icon (not a toggle pill). */
@Composable
private fun AnalysisTextAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).daftFocusRing()) {
        Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = colors.accent, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Time | Dist (when the file has distance) and Combine / Split, as in the Capacitor chart's controls. */
@Composable
private fun ChartAxisControls(state: AnalysisUiState, onIntent: (AnalysisIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    if (hasDistanceAxis(state.chartSamples)) {
        val time = daftString("rc.time")
        val dist = daftString("rc.dist")
        DaftSlimSwitch(
            options = ChartXMode.entries,
            selected = state.chartX,
            onSelect = { onIntent(AnalysisIntent.SetChartX(it)) },
            labelOf = { if (it == ChartXMode.TIME) time else dist },
            contentDescription = daftString("rc.along"),
        )
    }
    val t = state.seriesToggles
    val hasTop = t.power && state.chartSamples.any { it.power != null }
    val hasOther = (t.heartRate && state.chartSamples.any { (it.heartRate ?: 0.0) > 0 }) || t.cadence || t.speed || t.elevation || t.wbal
    if (hasTop && hasOther) {
        val label = daftString(if (state.chartCombined) "rc.split" else "rc.combineOne")
        IconButton(onClick = { onIntent(AnalysisIntent.ToggleChartCombine) }) {
            Icon(DaftIcons.Splitscreen, contentDescription = label, tint = if (state.chartCombined) colors.muted else colors.ink)
        }
    }
}
