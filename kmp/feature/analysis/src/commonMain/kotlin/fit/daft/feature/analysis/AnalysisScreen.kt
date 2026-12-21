package fit.daft.feature.analysis

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.analysis.RunInsights
import fit.daft.training.analysis.RunIntervals
import fit.daft.training.model.AiNote
import fit.daft.training.model.Bike
import fit.daft.training.model.Shoe
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartViewportState
import fit.daft.ui.charts.PowerDurationChart
import fit.daft.ui.charts.RideAnalysisChart
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftEmptyState
import fit.daft.ui.designsystem.DaftErrorState
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.DaftZoneBadge
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.maps.ElevationProfile
import fit.daft.ui.maps.RouteMap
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
            .verticalScroll(rememberScrollState())
            .padding(if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        // Header + Action Bar
        HeaderBar(
            state = state,
            isCompact = isCompact,
            onBack = onBack,
            onShareRide = { onShareRide(state.rideId) },
            onCreateSegment = onCreateSegment,
            onExportFit = onExportFit,
            onCrop = { onIntent(AnalysisIntent.OpenCropDialog) },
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
                title = "Unavailable",
                message = state.errorMessage ?: "Ride not found",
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

        // Sport-specific analytical cards
        if (state.isRun) {
            RunAnalysisSections(
                runAnalysis = state.runAnalysis,
                runRepSets = state.runRepSets,
                paceCurve = state.runPaceCurve,
                dynamicsByGrade = state.runDynamicsByGrade,
                thirds = state.runThirds,
            )
        } else {
            CyclingAnalysisSections(
                state = state,
                isExpanded = isExpanded,
                onSelectClimb = { idx -> onIntent(AnalysisIntent.SelectClimb(idx)) },
            )
        }

        // Interval Accordion (cycling & running)
        if (state.hasSamples && state.rideAnalysis != null) {
            IntervalAccordionCard(
                state = state,
                onSelectMode = { mode -> onIntent(AnalysisIntent.SelectIntervalMode(mode)) },
                onToggleInterval = { idx -> onIntent(AnalysisIntent.ToggleIntervalExpanded(idx)) },
                onClearSelection = { onIntent(AnalysisIntent.ClearRangeSelection) },
            )
        }

        // Ratings, Rider Notes (editable), AI Notes (read-only), and Gear Assignment
        RatingsNotesGearSection(
            state = state,
            isExpanded = isExpanded,
            onSetRpe = { onIntent(AnalysisIntent.SetRpe(it)) },
            onSetFeel = { onIntent(AnalysisIntent.SetFeelRating(it)) },
            onSaveNotes = { onIntent(AnalysisIntent.SaveRiderNotes(it)) },
            onAssignBike = { onIntent(AnalysisIntent.AssignBike(it)) },
            onAssignShoe = { onIntent(AnalysisIntent.AssignShoe(it)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeaderBar(
    state: AnalysisUiState,
    isCompact: Boolean,
    onBack: () -> Unit,
    onShareRide: () -> Unit,
    onCreateSegment: () -> Unit,
    onExportFit: () -> Unit,
    onCrop: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val summary = state.summary
    val title = summary?.name?.takeIf { it.isNotBlank() } ?: if (state.isRun) "Run" else "Ride"
    val subtitle = buildList {
        if (summary != null) add(summary.day)
        add(if (state.isRun) "Running" else "Cycling")
        summary?.subSport?.takeIf { it.isNotBlank() }?.let { add(it.replaceFirstChar { c -> c.uppercase() }) }
        if (state.isExternal) add(summary?.source?.uppercase() ?: "EXTERNAL")
    }.joinToString("  |  ")

    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = DaftIcons.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.ink,
                )
            }
            Icon(
                imageVector = if (state.isRun) DaftIcons.DirectionsRun else DaftIcons.DirectionsBike,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            if (summary != null) {
                DaftPillToggle(
                    label = "Share",
                    selected = false,
                    onClick = onShareRide,
                    icon = DaftIcons.Share,
                )
                if (state.hasGps && state.hasSamples) {
                    DaftPillToggle(
                        label = "Create Segment",
                        selected = false,
                        onClick = onCreateSegment,
                        icon = DaftIcons.LocationOn,
                    )
                }
                if (state.hasRawFit) {
                    DaftPillToggle(
                        label = "Export FIT",
                        selected = false,
                        onClick = onExportFit,
                        icon = DaftIcons.Download,
                    )
                }
                if (state.canCrop) {
                    DaftPillToggle(
                        label = "Crop",
                        selected = state.crop.isOpen,
                        onClick = onCrop,
                        icon = DaftIcons.Edit,
                    )
                }
                DaftPillToggle(
                    label = "Delete",
                    selected = false,
                    onClick = onDelete,
                    icon = DaftIcons.Delete,
                    accentColor = colors.danger,
                )
            }
        }
    }
}

@Composable
private fun StatusBanner(message: String, onDismiss: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface2, shape)
            .border(1.dp, colors.accent, shape)
            .padding(horizontal = DaftThemeTokens.spacing.s3, vertical = DaftThemeTokens.spacing.s2),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = message, style = MaterialTheme.typography.bodySmall, color = colors.ink)
        IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
            Icon(DaftIcons.Close, contentDescription = "Dismiss", tint = colors.muted, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun SummaryOnlyBanner() {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface2, shape)
            .border(1.dp, colors.warnFill, shape)
            .padding(DaftThemeTokens.spacing.s3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
    ) {
        Icon(
            imageVector = DaftIcons.Description,
            contentDescription = null,
            tint = colors.warnFill,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = "Raw telemetry unavailable — showing summary metrics only. Charts, map, and cropping are disabled.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.ink,
        )
    }
}

@Composable
private fun CyclingKpiGrid(
    summary: fit.daft.training.model.RideSummary,
    ride: RideAnalysis.RideAnalysisResult?,
    windowSizeClass: DaftWindowSizeClass,
) {
    val np = ride?.np?.toDouble() ?: summary.np
    val avgHr = ride?.avgHr?.toDouble() ?: summary.avgHr
    val ef = ride?.ef ?: summary.ef
    val dec = ride?.decoupling ?: summary.decoupling
    val items = listOf(
        Triple("Duration", AnalysisFormatters.formatDuration(summary.duration.roundToInt()), null),
        Triple("Distance", summary.distance?.let { AnalysisFormatters.formatOneDec(it / 1000.0) } ?: "--", "km"),
        Triple("Work", summary.kj?.let { it.roundToInt().toString() } ?: "--", "kJ"),
        Triple("Avg Power", summary.avgPower?.let { it.roundToInt().toString() } ?: "--", "W"),
        Triple("NP", np?.let { it.roundToInt().toString() } ?: "--", "W"),
        Triple("IF", summary.intensity?.let { AnalysisFormatters.formatTwoDec(it) } ?: "--", null),
        Triple("TSS", summary.tss?.let { AnalysisFormatters.formatOneDec(it) } ?: "--", null),
        Triple("VI", summary.vi?.let { AnalysisFormatters.formatTwoDec(it) } ?: "--", null),
        Triple("Avg HR", avgHr?.let { it.roundToInt().toString() } ?: "--", "bpm"),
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
    val avgPace = run?.pace ?: summary.avgSpeed?.takeIf { it > 0.5 }?.let { 1000.0 / it }
    val gapPace = run?.gapPace ?: summary.gapSpeed?.takeIf { it > 0.5 }?.let { 1000.0 / it }
    val ngp = run?.ngpPace ?: summary.ngp?.takeIf { it > 0.5 }?.let { 1000.0 / it }
    val avgHr = run?.avgHr?.toDouble() ?: summary.avgHr
    val gain = run?.gain?.toDouble() ?: summary.elevationGain
    val dec = run?.decoupling ?: summary.runDecoupling
    val items = listOf(
        Triple("Duration", AnalysisFormatters.formatDuration((run?.movingSeconds ?: summary.duration.roundToInt())), null),
        Triple("Distance", summary.distance?.let { AnalysisFormatters.formatOneDec(it / 1000.0) } ?: "--", "km"),
        Triple("Avg Pace", AnalysisFormatters.formatPaceFromSeconds(avgPace), "/km"),
        Triple("GAP", AnalysisFormatters.formatPaceFromSeconds(gapPace), "/km"),
        Triple("NGP", AnalysisFormatters.formatPaceFromSeconds(ngp), "/km"),
        Triple("Avg HR", avgHr?.let { it.roundToInt().toString() } ?: "--", "bpm"),
        Triple("Elev Gain", gain?.let { it.roundToInt().toString() } ?: "--", "m"),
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
        DaftWindowSizeClass.COMPACT -> 2
        DaftWindowSizeClass.MEDIUM -> 4
        DaftWindowSizeClass.EXPANDED -> 6
    }
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        items.chunked(columns).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                row.forEach { (label, value, unit) ->
                    DaftMetricTile(
                        label = label,
                        value = value,
                        unit = unit,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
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

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = if (state.isRun) "Pace & Telemetry" else "Power & Telemetry",
                trailing = {
                    if (viewportState.zoom > 1.01f || state.selectedRange != null) {
                        DaftPillToggle(
                            label = "Reset Zoom",
                            selected = false,
                            onClick = { onIntent(AnalysisIntent.ClearRangeSelection) },
                            icon = DaftIcons.ZoomOut,
                        )
                    }
                },
            )

            // Series toggles
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
            ) {
                if (state.isRun) {
                    DaftPillToggle("Pace/Speed", toggles.speed, { onIntent(AnalysisIntent.ToggleSeries { it.copy(speed = !it.speed) }) })
                    DaftPillToggle("GAP", toggles.gap, { onIntent(AnalysisIntent.ToggleSeries { it.copy(gap = !it.gap) }) })
                } else {
                    DaftPillToggle("Power", toggles.power, { onIntent(AnalysisIntent.ToggleSeries { it.copy(power = !it.power) }) })
                    if (state.hasTarget) {
                        DaftPillToggle("Target", toggles.target, { onIntent(AnalysisIntent.ToggleSeries { it.copy(target = !it.target) }) })
                    }
                    DaftPillToggle("W'bal", toggles.wbal, { onIntent(AnalysisIntent.ToggleSeries { it.copy(wbal = !it.wbal) }) })
                    DaftPillToggle("Speed", toggles.speed, { onIntent(AnalysisIntent.ToggleSeries { it.copy(speed = !it.speed) }) })
                }
                if (state.hasHr) {
                    DaftPillToggle("HR", toggles.heartRate, { onIntent(AnalysisIntent.ToggleSeries { it.copy(heartRate = !it.heartRate) }) })
                }
                if (state.hasCadence) {
                    DaftPillToggle("Cadence", toggles.cadence, { onIntent(AnalysisIntent.ToggleSeries { it.copy(cadence = !it.cadence) }) })
                }
                if (state.elevations.any { it != null }) {
                    DaftPillToggle("Elevation", toggles.elevation, { onIntent(AnalysisIntent.ToggleSeries { it.copy(elevation = !it.elevation) }) })
                }
                if (state.hasSmo2) {
                    DaftPillToggle("SmO2", toggles.smo2, { onIntent(AnalysisIntent.ToggleSeries { it.copy(smo2 = !it.smo2) }) })
                }
                if (state.hasCoreTemp) {
                    DaftPillToggle("CoreTemp", toggles.coreTemp, { onIntent(AnalysisIntent.ToggleSeries { it.copy(coreTemp = !it.coreTemp) }) })
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isExpanded) 240.dp else 190.dp),
            ) {
                RideAnalysisChart(
                    samples = state.chartSamples,
                    ftp = state.ftp,
                    toggles = toggles,
                    intervalBands = state.intervalBands,
                    viewportState = viewportState,
                    cursorState = cursorState,
                )
            }

            // Collapsible GPS map + synchronized elevation profile (hidden entirely when no GPS)
            if (state.hasGps) {
                Spacer(Modifier.height(DaftThemeTokens.spacing.s1))
                DaftSectionHeader(
                    title = "Route & Elevation",
                    trailing = {
                        DaftPillToggle(
                            label = if (state.mapCollapsed) "Show Map" else "Hide Map",
                            selected = !state.mapCollapsed,
                            onClick = { onIntent(AnalysisIntent.ToggleMapCollapsed) },
                            icon = DaftIcons.LocationOn,
                        )
                    },
                )
                if (!state.mapCollapsed) {
                    val mapStyle = if (isDark) RouteMapStyle.DARK else RouteMapStyle.LIGHT
                    val handles = state.activeMapHandles
                    if (isExpanded) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
                        ) {
                            Box(modifier = Modifier.weight(1f).height(220.dp)) {
                                RouteMap(
                                    points = state.routePoints,
                                    style = mapStyle,
                                    strokeColor = colors.accent,
                                    cursorState = cursorState,
                                    segmentHandles = handles,
                                    preferNativeMap = preferNativeMap,
                                )
                            }
                            Box(modifier = Modifier.weight(1f).height(220.dp)) {
                                ElevationProfile(
                                    elevationsMeters = state.elevations,
                                    cursorState = cursorState,
                                    segmentHandles = handles,
                                )
                            }
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                            RouteMap(
                                points = state.routePoints,
                                style = mapStyle,
                                strokeColor = colors.accent,
                                cursorState = cursorState,
                                segmentHandles = handles,
                                preferNativeMap = preferNativeMap,
                            )
                        }
                        Box(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                            ElevationProfile(
                                elevationsMeters = state.elevations,
                                cursorState = cursorState,
                                segmentHandles = handles,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CyclingAnalysisSections(
    state: AnalysisUiState,
    isExpanded: Boolean,
    onSelectClimb: (Int) -> Unit,
) {
    val ride = state.rideAnalysis
    val powerZones = ride?.powerZones

    // Power Zones + Power Duration Chart
    if (!powerZones.isNullOrEmpty() || state.rideCurve.isNotEmpty() || state.curve90Day.isNotEmpty()) {
        if (isExpanded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
            ) {
                if (!powerZones.isNullOrEmpty()) {
                    PowerZonesCard(powerZones, Modifier.weight(1f))
                }
                if (state.rideCurve.isNotEmpty() || state.curve90Day.isNotEmpty()) {
                    PowerDurationCard(state, Modifier.weight(1f))
                }
            }
        } else {
            if (!powerZones.isNullOrEmpty()) {
                PowerZonesCard(powerZones)
            }
            if (state.rideCurve.isNotEmpty() || state.curve90Day.isNotEmpty()) {
                PowerDurationCard(state)
            }
        }
    }

    // Planned-vs-Actual Workout Adherence Table
    if (ride != null && ride.reps.isNotEmpty()) {
        PlannedVsActualCard(ride.reps)
    }

    // Climbs List (tap to zoom chart & highlight map)
    if (ride != null && ride.climbs.isNotEmpty()) {
        ClimbsCard(
            climbs = ride.climbs,
            selectedIndex = state.selectedClimbIndex,
            onSelectClimb = onSelectClimb,
        )
    }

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
private fun PowerZonesCard(
    zones: List<RideAnalysis.ZoneBucket>,
    modifier: Modifier = Modifier,
) {
    val palette = DaftThemeTokens.zones
    val colors = DaftThemeTokens.colors
    val maxSec = zones.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    val totalSec = zones.sumOf { it.seconds }.coerceAtLeast(1)

    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Power Zones")
            zones.forEachIndexed { idx, bucket ->
                val zoneNum = idx + 1
                val frac = bucket.seconds.toFloat() / maxSec.toFloat()
                val pct = (bucket.seconds * 100f / totalSec.toFloat()).roundToInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                ) {
                    DaftZoneBadge(zone = zoneNum, label = bucket.short)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.recessed),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(frac.coerceIn(0f, 1f))
                                .height(12.dp)
                                .background(palette.fillColor(zoneNum)),
                        )
                    }
                    Text(
                        text = "${AnalysisFormatters.formatDurationShort(bucket.seconds)} ($pct%)",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                        modifier = Modifier.width(92.dp),
                    )
                }
            }
        }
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
                title = "Power Duration",
                trailing = {
                    if (state.cpModel != null) {
                        Text(
                            text = "CP ${state.cpModel.cpWatts.roundToInt()} W",
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.accent,
                        )
                    }
                },
            )
            Box(modifier = Modifier.fillMaxWidth().height(180.dp)) {
                PowerDurationChart(
                    rideCurve = state.rideCurve,
                    curve90Day = state.curve90Day,
                    cpModel = state.cpModel,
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
            DaftSectionHeader("Planned vs Actual")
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
                        text = "Rep ${rep.rep ?: (idx + 1)}",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                        modifier = Modifier.width(64.dp),
                    )
                    Text(
                        text = "Plan ${rep.planned.roundToInt()} W",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.muted,
                    )
                    Text(
                        text = "Actual ${rep.actual ?: "--"} W",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                    Text(
                        text = rep.delta?.let { "${if (it >= 0) "+" else ""}$it W" } ?: "--",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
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
    onSelectClimb: (Int) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Climbs (${climbs.size})")
            climbs.forEachIndexed { idx, ac ->
                val c = ac.climb
                val selected = selectedIndex == idx
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(if (selected) colors.surface2 else Color.Transparent, shape)
                        .border(1.dp, if (selected) colors.accent else colors.line, shape)
                        .clickable { onSelectClimb(idx) }
                        .padding(DaftThemeTokens.spacing.s2),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Climb ${idx + 1}${c.category?.let { "  |  Cat $it" }.orEmpty()}",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.ink,
                        )
                        Text(
                            text = "${AnalysisFormatters.formatKm(c.length.toDouble())}  |  +${c.gain} m  |  ${AnalysisFormatters.formatOneDec(c.grade)}%",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = ac.stats?.avgPower?.let { "$it W" } ?: AnalysisFormatters.formatDuration(c.seconds),
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                        if (ac.vam != null || ac.wkg != null) {
                            Text(
                                text = listOfNotNull(
                                    ac.vam?.let { "$it VAM" },
                                    ac.wkg?.let { "${AnalysisFormatters.formatTwoDec(it)} W/kg" },
                                ).joinToString("  "),
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                    }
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
            DaftSectionHeader("Insights")
            if (efforts.isNotEmpty()) {
                val top = efforts.maxByOrNull { it.avgPower ?: 0 }
                if (top != null) {
                    Text(
                        text = "Peak work interval: ${top.avgPower ?: "--"} W (${top.pctFtp ?: "--"}% FTP) for ${AnalysisFormatters.formatDurationShort(top.duration)}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                }
            }
            if (reps.isNotEmpty()) {
                val lastFade = reps.lastOrNull { it.fadePct != null }?.fadePct
                if (lastFade != null) {
                    Text(
                        text = "Rep fade: ${AnalysisFormatters.formatOneDec(lastFade)}% from first to last work rep.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                }
            }
            if (hrRecovery.isNotEmpty()) {
                val bestDrop = hrRecovery.mapNotNull { it.drop60s }.maxOrNull()
                if (bestDrop != null) {
                    Text(
                        text = "Best 60 s HR recovery: -$bestDrop bpm.",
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
    runAnalysis: RunAnalysis.RunAnalysisResult?,
    runRepSets: List<RunIntervals.RepSet>,
    paceCurve: List<RunInsights.PaceCurvePoint>,
    dynamicsByGrade: List<RunInsights.GradeDynamicsBucket>,
    thirds: List<RunInsights.ThirdSummary>,
) {
    val colors = DaftThemeTokens.colors
    if (runAnalysis != null && runAnalysis.splits.isNotEmpty()) {
        DaftCard {
            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                DaftSectionHeader("Kilometre Splits")
                runAnalysis.splits.forEachIndexed { idx, sp ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "KM ${sp.index}",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                            modifier = Modifier.width(56.dp),
                        )
                        Text(
                            text = AnalysisFormatters.formatPaceFromSeconds(sp.pace),
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                        Text(
                            text = "GAP ${AnalysisFormatters.formatPaceFromSeconds(sp.gapPace)}",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.accent,
                        )
                        Text(
                            text = sp.avgHr?.let { "$it bpm" } ?: "--",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                    if (idx < runAnalysis.splits.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }

    if (runRepSets.isNotEmpty()) {
        DaftCard {
            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                DaftSectionHeader("Detected Run Sets")
                runRepSets.forEach { rs ->
                    Text(
                        text = "${rs.reps} x ${rs.distanceM?.let { "${it}m" } ?: AnalysisFormatters.formatDurationShort(rs.durationS)}" +
                            " @ ${AnalysisFormatters.formatPaceFromSpeed(rs.avgSpeed)} /km" +
                            (rs.restS?.let { " (rest ${AnalysisFormatters.formatDurationShort(it)})" }.orEmpty()),
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                }
            }
        }
    }

    if (paceCurve.isNotEmpty() || dynamicsByGrade.any { it.seconds > 0 } || thirds.isNotEmpty()) {
        DaftCard {
            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                DaftSectionHeader("Run Insights")
                val records = paceCurve.count { it.isRecord }
                if (records > 0) {
                    Text(
                        text = "$records new GAP best effort${if (records == 1) "" else "s"} in this run.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.accent,
                    )
                }
                if (thirds.size == 3) {
                    Text(
                        text = "Thirds GAP: ${thirds.joinToString("  |  ") { AnalysisFormatters.formatPaceFromSpeed(it.gapSpeed) }}",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                }
                dynamicsByGrade.filter { it.seconds > 0 }.forEach { b ->
                    Text(
                        text = "${b.key.uppercase()}: ${AnalysisFormatters.formatDurationShort(b.seconds)}" +
                            (b.gapSpeed?.let { "  GAP ${AnalysisFormatters.formatPaceFromSpeed(it)}" }.orEmpty()) +
                            (b.cadence?.let { "  ${it.roundToInt()} spm" }.orEmpty()),
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun IntervalAccordionCard(
    state: AnalysisUiState,
    onSelectMode: (IntervalMode) -> Unit,
    onToggleInterval: (Int) -> Unit,
    onClearSelection: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val intervals = state.rideAnalysis?.intervals.orEmpty()
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = "Intervals (${state.activeIntervalSource})",
                trailing = {
                    if (state.expandedIntervalIndex != null) {
                        DaftPillToggle(
                            label = "Clear Focus",
                            selected = false,
                            onClick = onClearSelection,
                            icon = DaftIcons.ZoomOut,
                        )
                    }
                },
            )

            if (state.availableIntervalModes.size > 1) {
                DaftSegmentedControl(
                    options = state.availableIntervalModes,
                    selected = state.intervalChoice,
                    onSelect = onSelectMode,
                    labelOf = { it.label },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (intervals.isEmpty()) {
                DaftEmptyState(
                    title = "No intervals detected",
                    message = "Switch modes or record laps/workout steps to inspect segments.",
                    icon = DaftIcons.Timer,
                )
            } else {
                intervals.forEachIndexed { idx, ai ->
                    val iv = ai.interval
                    val st = ai.stats
                    val expanded = state.expandedIntervalIndex == idx
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(if (expanded) colors.surface2 else Color.Transparent, shape)
                            .border(1.dp, if (expanded) colors.accent else colors.line, shape)
                            .clickable { onToggleInterval(idx) }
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
                                    iv.rep != null -> "${iv.kind.replaceFirstChar { it.uppercase() }} ${iv.rep}"
                                    iv.lap != null -> "Lap ${iv.lap}"
                                    else -> iv.kind.replaceFirstChar { it.uppercase() }
                                }
                                Text(label, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            }
                            Text(
                                text = st?.duration?.let { AnalysisFormatters.formatDuration(it) } ?: "--",
                                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                            Text(
                                text = if (state.isRun) {
                                    "${AnalysisFormatters.formatPaceFromSpeed(st?.avgSpeed)} /km"
                                } else {
                                    st?.avgPower?.let { "$it W" } ?: "--"
                                },
                                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                color = colors.ink,
                            )
                        }

                        if (expanded && st != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 24.dp, top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s4),
                            ) {
                                st.np?.let {
                                    Text("NP $it W", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
                                }
                                st.avgHr?.let {
                                    Text("HR $it bpm", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
                                }
                                st.avgCadence?.let {
                                    Text("Cad $it", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.muted)
                                }
                                st.adherence?.let {
                                    Text("Target $it%", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.accent)
                                }
                            }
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
    onSaveNotes: (String) -> Unit,
    onAssignBike: (String?) -> Unit,
    onAssignShoe: (String?) -> Unit,
) {
    if (isExpanded) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            RatingsAndGearCard(state, onSetRpe, onSetFeel, onAssignBike, onAssignShoe, Modifier.weight(1f))
            NotesCard(state.rideId, state.riderNotes, state.aiNotes, onSaveNotes, Modifier.weight(1f))
        }
    } else {
        RatingsAndGearCard(state, onSetRpe, onSetFeel, onAssignBike, onAssignShoe)
        NotesCard(state.rideId, state.riderNotes, state.aiNotes, onSaveNotes)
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
            DaftSectionHeader("Ratings & Gear")

            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
                Text("RPE (1–10)", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    (1..10).forEach { value ->
                        DaftPillToggle(
                            label = "$value",
                            selected = state.rpe == value,
                            onClick = { onSetRpe(if (state.rpe == value) null else value) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
                Text("FEEL (1–5)", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { value ->
                        DaftPillToggle(
                            label = "$value",
                            selected = state.feelRating == value,
                            onClick = { onSetFeel(if (state.feelRating == value) null else value) },
                            icon = DaftIcons.StarFill,
                        )
                    }
                }
            }

            if (state.isRun) {
                ShoePicker(state.shoes, state.assignedShoeId, onAssignShoe)
            } else {
                BikePicker(state.bikes, state.assignedBikeId, onAssignBike)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BikePicker(
    bikes: List<Bike>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        Text("BIKE", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
        if (bikes.isEmpty()) {
            Text("No bikes configured.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DaftPillToggle(
                    label = "None",
                    selected = selectedId == null,
                    onClick = { onSelect(null) },
                )
                bikes.forEach { bike ->
                    DaftPillToggle(
                        label = bike.name,
                        selected = selectedId == bike.id,
                        onClick = { onSelect(bike.id) },
                        icon = DaftIcons.DirectionsBike,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShoePicker(
    shoes: List<Shoe>,
    selectedId: String?,
    onSelect: (String?) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        Text("SHOES", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
        if (shoes.isEmpty()) {
            Text("No shoes configured.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DaftPillToggle(
                    label = "None",
                    selected = selectedId == null,
                    onClick = { onSelect(null) },
                )
                shoes.forEach { shoe ->
                    DaftPillToggle(
                        label = shoe.name,
                        selected = selectedId == shoe.id,
                        onClick = { onSelect(shoe.id) },
                        icon = DaftIcons.DirectionsRun,
                    )
                }
            }
        }
    }
}

@Composable
private fun NotesCard(
    rideId: String,
    riderNotes: String,
    aiNotes: List<AiNote>,
    onSaveNotes: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var draft by remember(rideId, riderNotes) { mutableStateOf(riderNotes) }

    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            DaftSectionHeader("Rider Notes")
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                placeholder = { Text("Add private notes about this activity", color = colors.muted) },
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
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentFill,
                        contentColor = colors.onAccentFill,
                    ),
                ) {
                    Icon(DaftIcons.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save Notes")
                }
            }

            if (aiNotes.isNotEmpty()) {
                HorizontalDivider(color = colors.line)
                DaftSectionHeader("AI Ride Notes (Read-Only)")
                aiNotes.forEach { note ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.recessed, shape)
                            .border(1.dp, colors.line, shape)
                            .padding(DaftThemeTokens.spacing.s3),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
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
