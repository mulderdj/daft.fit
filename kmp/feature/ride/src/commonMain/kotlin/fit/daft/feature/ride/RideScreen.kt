package fit.daft.feature.ride

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import fit.daft.domain.model.ActivityKind
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftTargetStepper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.layout.RideScreenConfig
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.feature.ride.layout.RideTileSize
import fit.daft.ui.charts.ChartMath
import fit.daft.ui.charts.LiveTelemetryChart
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.DaftZoneBadge
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.maps.RouteMap
import fit.daft.ui.maps.RouteMapStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Responsive live ride screen rendering customizable 12-column tile screens across
 * `COMPACT` (portrait phone), `MEDIUM` (handlebar landscape), and `EXPANDED` (desktop).
 *
 * Strictly zero emojis; all icons come from [DaftIcons] and all numbers use
 * `Barlow Condensed` / `JetBrains Mono` tabular figures.
 */
@Composable
fun RideScreen(
    state: RideUiState,
    layoutScreens: List<RideScreenConfig>,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (RideIntent) -> Unit,
    modifier: Modifier = Modifier,
    sensorHeaderSlot: @Composable () -> Unit = {},
    preferNativeMap: Boolean = true,
    onAddTile: ((screenId: String, tileId: String) -> Unit)? = null,
    onRemoveTile: ((screenId: String, tileId: String) -> Unit)? = null,
    onMoveTile: ((screenId: String, fromIndex: Int, toIndex: Int) -> Unit)? = null,
    onResizeTile: ((screenId: String, tileId: String, size: RideTileSize) -> Unit)? = null,
    onResetLayout: (() -> Unit)? = null,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val screens = layoutScreens.ifEmpty { RideTileCatalog.defaultScreensFor(windowSizeClass) }
    val safeIndex = state.selectedScreenIndex.coerceIn(0, screens.lastIndex)
    val activeScreen = screens[safeIndex]

    // 12-column packed tile grid
    val tileGrid: @Composable (Modifier) -> Unit = { gridModifier ->
            Column(
                modifier = gridModifier
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                val rows = packIntoRows(activeScreen.tiles, windowSizeClass)
                for (rowTiles in rows) {
                    val maxRows = rowTiles.maxOf { RideTileCatalog.effectiveRows(it, windowSizeClass) }
                    val baseUnit: Dp = when (windowSizeClass) {
                        DaftWindowSizeClass.COMPACT -> 82.dp
                        DaftWindowSizeClass.MEDIUM -> 74.dp
                        DaftWindowSizeClass.EXPANDED -> 88.dp
                    }
                    val rowHeight = baseUnit * maxRows + spacing.s2 * (maxRows - 1).coerceAtLeast(0)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(rowHeight),
                        horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    ) {
                        for (placement in rowTiles) {
                            val cols = RideTileCatalog.effectiveCols(placement, windowSizeClass)
                            RideTileView(
                                placement = placement,
                                state = state,
                                preferNativeMap = preferNativeMap,
                                modifier = Modifier
                                    .weight(cols.toFloat())
                                    .fillMaxSize(),
                            )
                        }
                    }
                }
            }

    }

    BoxWithConstraints(modifier.fillMaxSize().background(colors.bg)) {
    // Phone landscape (e.g. 844x390): the dock becomes a right-hand (thumb side) column.
    val landscape = maxHeight < 480.dp && maxWidth > maxHeight
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.s2),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        // Header bar: screen tabs, embedded sensor-pill slot, outdoor/beacon/layout controls
        RideHeaderBar(
            screens = screens,
            selectedIndex = safeIndex,
            state = state,
            windowSizeClass = windowSizeClass,
            onIntent = onIntent,
            sensorHeaderSlot = sensorHeaderSlot,
            collapsed = landscape,
        )

        // Dropout alert banner
        if (state.dropoutSensors.isNotEmpty()) {
            val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.dangerFill.copy(alpha = 0.16f), shape)
                    .border(1.dp, colors.danger, shape)
                    .padding(horizontal = spacing.s3, vertical = spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Icon(
                    imageVector = DaftIcons.Sensors,
                    contentDescription = null,
                    tint = colors.danger,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Sensor dropout: ${state.dropoutSensors.joinToString(", ")}",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.danger,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Active text cue banner from workout
        if (state.activeTextCue.isNotBlank()) {
            DaftCard(
                accentStripeColor = colors.accent,
                contentPadding = true,
            ) {
                Text(
                    text = state.activeTextCue,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Error banner
        val err = state.errorMessage
        if (err != null) {
            DaftCard(accentStripeColor = colors.danger) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(err, style = MaterialTheme.typography.bodySmall, color = colors.danger, modifier = Modifier.weight(1f))
                    Text(
                        text = "Dismiss",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.ink,
                        modifier = Modifier.clickable { onIntent(RideIntent.DismissError) }.padding(spacing.s1),
                    )
                }
            }
        }

        if (landscape) {
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                tileGrid(Modifier.weight(1f).fillMaxHeight())
                RideControlDock(
                    state = state,
                    onIntent = onIntent,
                    vertical = true,
                    modifier = Modifier.width(248.dp).fillMaxHeight(),
                )
            }
        } else {
            tileGrid(Modifier.weight(1f).fillMaxWidth())
            RideControlDock(
                state = state,
                onIntent = onIntent,
                wide = windowSizeClass == DaftWindowSizeClass.EXPANDED,
            )
        }
    }
    }

    if (state.showFinishDialog) {
        DaftDialog(
            title = "Finish Ride",
            onDismissRequest = { onIntent(RideIntent.DismissFinish) },
            confirmLabel = "Finish & Save",
            onConfirm = { onIntent(RideIntent.FinishAndSave()) },
            dismissLabel = "Keep Riding",
        ) {
            Text(
                text = "Save ${formatDuration(state.elapsedSec)} ride (${formatDistanceKm(state.distanceM)} km) to history?",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
            OutlinedButton(
                onClick = { onIntent(RideIntent.DiscardRide) },
                border = BorderStroke(1.dp, colors.danger),
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
            ) {
                Text("Discard Ride", color = colors.danger)
            }
        }
    }

    if (state.showWorkoutPicker) {
        DaftDialog(
            title = "Select Workout",
            onDismissRequest = { onIntent(RideIntent.ToggleWorkoutPicker(false)) },
            dismissLabel = "Close",
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(spacing.s1),
            ) {
                item {
                    OutlinedButton(
                        onClick = { onIntent(RideIntent.SelectWorkout(null)) },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("Free Ride (No Workout)", color = colors.ink)
                    }
                }
                items(state.availableWorkouts, key = { it.meta.name }) { w ->
                    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(colors.surface2, shape)
                            .border(1.dp, colors.line, shape)
                            .clickable { onIntent(RideIntent.SelectWorkout(w)) }
                            .padding(spacing.s3),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = w.meta.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "${w.intervals.size} iv",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                }
            }
        }
    }

    if (state.showLayoutEditor) {
        LayoutEditorDialog(
            screen = activeScreen,
            sizeClass = windowSizeClass,
            onAddTile = { tileId -> onAddTile?.invoke(activeScreen.id, tileId) },
            onRemoveTile = { tileId -> onRemoveTile?.invoke(activeScreen.id, tileId) },
            onMoveTile = { from, to -> onMoveTile?.invoke(activeScreen.id, from, to) },
            onCycleTileSize = { tileId, next -> onResizeTile?.invoke(activeScreen.id, tileId, next) },
            onResetDefault = { onResetLayout?.invoke() },
            onDismiss = { onIntent(RideIntent.ToggleLayoutEditor(false)) },
        )
    }
}

@Composable
private fun RideHeaderBar(
    screens: List<RideScreenConfig>,
    selectedIndex: Int,
    state: RideUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (RideIntent) -> Unit,
    sensorHeaderSlot: @Composable () -> Unit,
    collapsed: Boolean = false,
) {
    val spacing = DaftThemeTokens.spacing
    val isCompact = windowSizeClass == DaftWindowSizeClass.COMPACT
    val screenSwitcher: @Composable (Modifier) -> Unit = { m ->
        DaftSegmentedControl(
            options = screens.indices.toList(),
            selected = selectedIndex,
            onSelect = { onIntent(RideIntent.SelectScreen(it)) },
            labelOf = { screens[it].name },
            modifier = m,
        )
    }
    when {
        collapsed -> {
            // Phone landscape: everything on one line, the sensor pills scroll inside it.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RideActivityMenu(state, onIntent)
                RideWorkoutButton(state, onIntent, Modifier.widthIn(max = 140.dp))
                screenSwitcher(Modifier.weight(1f))
                Box(modifier = Modifier.widthIn(max = 200.dp)) { sensorHeaderSlot() }
                RideOverflow(state, onIntent)
            }
        }
        isCompact -> {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                // Its own 48dp row, so its touch target cannot reach into the row below.
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { sensorHeaderSlot() }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.s1),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RideActivityMenu(state, onIntent)
                    RideWorkoutButton(state, onIntent, Modifier.weight(1f))
                    RideOverflow(state, onIntent)
                }
                screenSwitcher(Modifier.fillMaxWidth())
            }
        }
        else -> {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                // Its own 48dp row, so its touch target cannot reach into the row below.
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { sensorHeaderSlot() }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    screenSwitcher(Modifier.width(320.dp))
                    RideActivityMenu(state, onIntent)
                    RideWorkoutButton(state, onIntent, Modifier.weight(1f))
                    RideOverflow(state, onIntent)
                }
            }
        }
    }
    if (state.liveBeaconActive) {
        val colors = DaftThemeTokens.colors
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = spacing.s1),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(colors.danger, CircleShape),
            )
            Text(
                text = "Live Beacon ON (redacted)",
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.danger,
            )
        }
    }
}

private fun activityLabel(kind: ActivityKind): String = when (kind) {
    ActivityKind.RIDE_INDOOR -> "Indoor ride"
    ActivityKind.RIDE_OUTDOOR -> "Outdoor ride"
    ActivityKind.RUN_INDOOR -> "Indoor run"
    ActivityKind.RUN_OUTDOOR -> "Outdoor run"
}

/** The activity menu: what is being recorded, and the Live Beacon (asks before it broadcasts). */
@Composable
private fun RideActivityMenu(state: RideUiState, onIntent: (RideIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val beaconItem = if (state.liveBeaconActive) {
        DaftMenuItem(label = "Stop Live Beacon", icon = DaftIcons.Share, onClick = { onIntent(RideIntent.SetLiveBeacon(false)) })
    } else {
        DaftMenuItem(
            label = "Start Live Beacon\u2026",
            icon = DaftIcons.Share,
            confirm = DaftConfirm(
                title = "Start Live Beacon?",
                message = "Your live position and ride numbers are broadcast while you ride. " +
                    "Privacy zones and your redaction settings still apply. You can stop it from this menu at any time.",
                confirmLabel = "Start broadcasting",
            ),
            onClick = { onIntent(RideIntent.SetLiveBeacon(true)) },
        )
    }
    DaftOverflowMenu(
        items = listOf(beaconItem),
        contentDescription = "Activity menu",
        anchor = { open ->
            TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(
                    imageVector = if (state.activityKind.isRun) DaftIcons.DirectionsRun else DaftIcons.DirectionsBike,
                    contentDescription = null,
                    tint = if (state.liveBeaconActive) colors.danger else colors.ink,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(activityLabel(state.activityKind), color = colors.ink, maxLines = 1)
                Icon(DaftIcons.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
            }
        },
    )
}

/** The workout name; tap to pick another workout or free ride. */
@Composable
private fun RideWorkoutButton(state: RideUiState, onIntent: (RideIntent) -> Unit, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    Box(modifier, contentAlignment = Alignment.CenterStart) {
    TextButton(
        onClick = { onIntent(RideIntent.ToggleWorkoutPicker(true)) },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(DaftIcons.List, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = state.workout?.meta?.name ?: "Free ride",
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    }
}

/** Secondary ride actions: layout editor and the outdoor high-contrast look. */
@Composable
private fun RideOverflow(state: RideUiState, onIntent: (RideIntent) -> Unit) {
    DaftOverflowMenu(
        contentDescription = "More ride options",
        items = listOf(
            DaftMenuItem(label = "Edit layout", icon = DaftIcons.Dashboard, onClick = { onIntent(RideIntent.ToggleLayoutEditor(true)) }),
            DaftMenuItem(
                label = if (state.outdoorHighContrast) "Indoor look" else "Outdoor look (high contrast)",
                icon = if (state.outdoorHighContrast) DaftIcons.FullscreenExit else DaftIcons.Fullscreen,
                onClick = { onIntent(RideIntent.ToggleOutdoorTheme) },
            ),
        ),
    )
}

@Composable
private fun RideTileView(
    placement: RideTilePlacement,
    state: RideUiState,
    preferNativeMap: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    val powerZone = state.power?.let { ChartMath.powerZoneFor(it, state.ftp) }
    val powerAccent: Color? = powerZone?.let { zones.textColor(it) }
    val isHero = placement.id == "power" && (placement.h ?: 1) >= 2

    when (placement.id) {
        "chart" -> LiveTelemetryChart(
            samples = state.liveChartSamples,
            ftp = state.ftp,
            modifier = modifier,
        )
        "workout" -> WorkoutProfileGraph(
            blocks = state.workoutBlocks,
            playheadSeconds = state.workoutPlayheadSec,
            modifier = modifier,
        )
        "map" -> RouteMap(
            points = state.routePoints,
            style = if (colors.isDark) RouteMapStyle.DARK else RouteMapStyle.LIGHT,
            liveBeaconPosition = state.livePosition,
            preferNativeMap = preferNativeMap,
            modifier = modifier,
        )
        "stats" -> {
            val s = state.summary
            DaftCard(modifier = modifier) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    StatColumn("NP", s?.np?.takeIf { it > 0 }?.roundToInt()?.toString() ?: "--", "W")
                    StatColumn("IF", s?.intensity?.takeIf { it > 0 }?.let { formatTwoDecimals(it) } ?: "--", "")
                    StatColumn("TSS", s?.tss?.takeIf { it > 0 }?.let { formatOneDecimal(it) } ?: "--", "")
                    StatColumn("kJ", s?.kj?.takeIf { it > 0 }?.roundToInt()?.toString() ?: "--", "kJ")
                    StatColumn("AVG HR", s?.avgHR?.takeIf { it > 0 }?.roundToInt()?.toString() ?: "--", "bpm")
                }
            }
        }
        "power" -> Box(modifier = modifier) {
            DaftMetricTile(
                label = "Power",
                value = state.power?.roundToInt()?.toString() ?: "--",
                unit = "W",
                accentColor = powerAccent,
                subtext = if (state.powerMatchActive) "Match ${signedInt(state.powerMatchOffset)} W" else null,
                hero = isHero,
                modifier = Modifier.fillMaxSize(),
            )
            if (powerZone != null) {
                DaftZoneBadge(
                    zone = powerZone,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                )
            }
        }
        "power-3s" -> DaftMetricTile(
            label = "Power 3s",
            value = state.power3s?.roundToInt()?.toString() ?: "--",
            unit = "W",
            accentColor = state.power3s?.let { zones.textColor(ChartMath.powerZoneFor(it, state.ftp)) },
            modifier = modifier,
        )
        "power-10s" -> DaftMetricTile(
            label = "Power 10s",
            value = state.power10s?.roundToInt()?.toString() ?: "--",
            unit = "W",
            modifier = modifier,
        )
        "power-30s" -> DaftMetricTile(
            label = "Power 30s",
            value = state.power30s?.roundToInt()?.toString() ?: "--",
            unit = "W",
            modifier = modifier,
        )
        "np" -> DaftMetricTile(
            label = "NP",
            value = state.summary?.np?.takeIf { it > 0 }?.roundToInt()?.toString() ?: "--",
            unit = "W",
            modifier = modifier,
        )
        "heart-rate" -> DaftMetricTile(
            label = "Heart Rate",
            value = state.heartRate?.roundToInt()?.toString() ?: "--",
            unit = "bpm",
            accentColor = colors.hr,
            modifier = modifier,
        )
        "cadence" -> DaftMetricTile(
            label = "Cadence",
            value = state.cadence?.roundToInt()?.toString() ?: "--",
            unit = "rpm",
            accentColor = colors.cadence,
            modifier = modifier,
        )
        "speed" -> DaftMetricTile(
            label = "Speed",
            value = state.speedMps?.let { formatOneDecimal(it * 3.6) } ?: "--",
            unit = "km/h",
            modifier = modifier,
        )
        "distance" -> DaftMetricTile(
            label = "Distance",
            value = formatDistanceKm(state.distanceM),
            unit = "km",
            modifier = modifier,
        )
        "elapsed-time" -> DaftMetricTile(
            label = "Elapsed",
            value = formatDuration(state.elapsedSec),
            modifier = modifier,
        )
        "lap-time" -> DaftMetricTile(
            label = "Lap",
            value = formatDuration(state.lapTimeSec),
            modifier = modifier,
        )
        "interval-time" -> DaftMetricTile(
            label = "Interval",
            value = formatDuration(state.stepTimeSec),
            modifier = modifier,
        )
        "target" -> DaftMetricTile(
            label = when (state.controlMode) {
                ControlMode.ERG -> "Target"
                ControlMode.RESISTANCE -> "Resist"
                ControlMode.SIM -> "Grade"
            },
            value = when (state.controlMode) {
                ControlMode.ERG -> if (state.powerTarget > 0.0) state.powerTarget.roundToInt().toString() else "--"
                ControlMode.RESISTANCE -> state.resistanceTarget.roundToInt().toString()
                ControlMode.SIM -> formatOneDecimal(state.slopeTarget)
            },
            unit = when (state.controlMode) {
                ControlMode.ERG -> "W"
                ControlMode.RESISTANCE, ControlMode.SIM -> "%"
            },
            subtext = if (state.controlMode == ControlMode.ERG && state.powerMatchActive) {
                "Trainer ${state.effectiveErgSetpoint} W"
            } else if (state.workoutScalePercent != 100) {
                "${state.workoutScalePercent}%"
            } else null,
            accentColor = colors.accent,
            modifier = modifier,
        )
        "wbal" -> DaftMetricTile(
            label = "W'bal",
            value = state.summary?.wbal?.let { formatOneDecimal(it / 1000.0) } ?: "--",
            unit = "kJ",
            accentColor = colors.wbal,
            modifier = modifier,
        )
        "tss" -> DaftMetricTile(
            label = "TSS",
            value = state.summary?.tss?.let { formatOneDecimal(it) } ?: "--",
            modifier = modifier,
        )
        "if" -> DaftMetricTile(
            label = "IF",
            value = state.summary?.intensity?.let { formatTwoDecimals(it) } ?: "--",
            modifier = modifier,
        )
        "grade" -> DaftMetricTile(
            label = "Grade",
            value = state.gradePct?.let { formatOneDecimal(it) } ?: "--",
            unit = "%",
            modifier = modifier,
        )
        "smo2" -> DaftMetricTile(
            label = "SmO2",
            value = state.smo2?.let { formatOneDecimal(it) } ?: "--",
            unit = "%",
            modifier = modifier,
        )
        "core-temp" -> DaftMetricTile(
            label = "Core Temp",
            value = state.coreTempC?.let { formatOneDecimal(it) } ?: "--",
            unit = "°C",
            modifier = modifier,
        )
        "fuelling" -> DaftMetricTile(
            label = "Fuelling",
            value = state.fuelling?.intake?.targetGh?.toString() ?: "--",
            unit = "g/h",
            modifier = modifier,
        )
        "partner" -> DaftMetricTile(
            label = "Partner",
            value = state.partnerUpdate?.gap?.let { signedInt(it.roundToInt()) } ?: "--",
            unit = "s",
            modifier = modifier,
        )
        else -> DaftMetricTile(label = placement.id, value = "--", modifier = modifier)
    }
}

@Composable
private fun StatColumn(label: String, value: String, unit: String) {
    val colors = DaftThemeTokens.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
            color = colors.muted,
        )
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = value,
                style = DaftNumericStyles.tile(DaftThemeTokens.displayFont),
                color = colors.ink,
            )
            if (unit.isNotEmpty()) {
                Text(text = unit, style = MaterialTheme.typography.labelSmall, color = colors.muted)
            }
        }
    }
}

@Composable
private fun RideControlDock(
    state: RideUiState,
    onIntent: (RideIntent) -> Unit,
    vertical: Boolean = false,
    wide: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val haptics = LocalHapticFeedback.current
    // Mode lock (Capacitor `mode-lock-toggle`): a UI guard against changing mode by accident.
    var modeLocked by rememberSaveable { mutableStateOf(false) }
    val send: (RideIntent) -> Unit = { intent ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        onIntent(intent)
    }

    val modeRow: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.s1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DaftSegmentedControl(
                options = listOf(ControlMode.ERG, ControlMode.RESISTANCE, ControlMode.SIM),
                selected = state.controlMode,
                onSelect = { onIntent(RideIntent.SetControlMode(it)) },
                labelOf = { modeLabel(it, short = vertical) },
                enabled = !modeLocked,
                modifier = Modifier.weight(1f),
            )
            IconToggleButton(checked = modeLocked, onCheckedChange = { modeLocked = it }) {
                Icon(
                    imageVector = if (modeLocked) DaftIcons.Lock else DaftIcons.LockOpen,
                    contentDescription = if (modeLocked) "Unlock trainer mode" else "Lock trainer mode",
                    tint = if (modeLocked) colors.accent else colors.muted,
                )
            }
        }
    }
    val stepper: @Composable () -> Unit = {
        when (state.controlMode) {
            ControlMode.ERG -> DaftTargetStepper(
                value = state.powerTarget,
                unit = "W",
                stepLabel = "5 W",
                label = "Power target",
                onStep = { dir -> onIntent(RideIntent.AdjustPowerTarget(5 * dir)) },
                onSet = { onIntent(RideIntent.SetPowerTarget(it.coerceAtLeast(0.0))) },
                modifier = Modifier.fillMaxWidth(),
            )
            ControlMode.RESISTANCE -> DaftTargetStepper(
                value = state.resistanceTarget,
                unit = "%",
                stepLabel = "5 %",
                label = "Resistance",
                onStep = { dir -> onIntent(RideIntent.SetResistanceTarget(state.resistanceTarget + 5.0 * dir)) },
                onSet = { onIntent(RideIntent.SetResistanceTarget(it)) },
                modifier = Modifier.fillMaxWidth(),
            )
            ControlMode.SIM -> DaftTargetStepper(
                value = state.slopeTarget,
                unit = "%",
                stepLabel = "0.5 %",
                label = "Slope",
                decimals = 1,
                onStep = { dir -> onIntent(RideIntent.SetSlopeTarget(state.slopeTarget + 0.5 * dir)) },
                onSet = { onIntent(RideIntent.SetSlopeTarget(it)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    val started = state.watchStatus == TimerStatus.STARTED
    val running = state.watchStatus != TimerStatus.STOPPED
    val primary: @Composable (Modifier) -> Unit = { m ->
        val (label, icon, fill) = when (state.watchStatus) {
            TimerStatus.STARTED -> Triple("Pause", DaftIcons.Pause, colors.warn)
            TimerStatus.PAUSED -> Triple("Resume", DaftIcons.PlayArrow, colors.good)
            else -> Triple("Start", DaftIcons.PlayArrow, colors.accentFill)
        }
        val intent = when (state.watchStatus) {
            TimerStatus.STARTED -> RideIntent.Pause
            TimerStatus.PAUSED -> RideIntent.Resume
            else -> RideIntent.Start
        }
        Button(
            onClick = { send(intent) },
            shape = shape,
            colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = colors.bg),
            modifier = m.heightIn(min = 56.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(label)
        }
    }
    val lap: @Composable (Modifier) -> Unit = { m ->
        OutlinedButton(
            onClick = { send(RideIntent.Lap) },
            shape = shape,
            border = BorderStroke(1.dp, colors.borderControl),
            modifier = m.heightIn(min = 48.dp),
        ) {
            Icon(DaftIcons.Timer, contentDescription = null, tint = colors.ink, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Lap", color = colors.ink)
        }
    }
    val intervalNav: @Composable () -> Unit = {
        IconButton(onClick = { onIntent(RideIntent.PreviousInterval) }) {
            Icon(DaftIcons.SkipPrevious, contentDescription = "Previous interval", tint = colors.ink)
        }
        IconButton(onClick = { onIntent(RideIntent.SkipInterval) }) {
            Icon(DaftIcons.ChevronRight, contentDescription = "Next interval", tint = colors.ink)
        }
    }
    val stop: @Composable (Modifier) -> Unit = { m ->
        // Stop only asks to finish (the Finish dialog guards saving and discarding).
        OutlinedButton(
            onClick = { onIntent(RideIntent.RequestFinish) },
            shape = shape,
            border = BorderStroke(1.dp, colors.danger),
            modifier = m.heightIn(min = 48.dp),
        ) {
            Icon(DaftIcons.Stop, contentDescription = null, tint = colors.danger, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Stop", color = colors.danger)
        }
    }
    val hasWorkout = state.workout != null && running

    if (vertical) {
        // Landscape: a thumb-side column. Primary on top, Stop alone at the bottom.
        Column(
            modifier = modifier
                .background(colors.surface, shape)
                .border(1.dp, colors.line, shape)
                .padding(spacing.s2),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            modeRow()
            stepper()
            primary(Modifier.fillMaxWidth())
            if (started || hasWorkout) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (started) lap(Modifier.weight(1f))
                    if (hasWorkout) intervalNav()
                }
            }
            Spacer(Modifier.weight(1f))
            if (running) stop(Modifier.fillMaxWidth())
        }
    } else if (wide) {
        // Desktop: one row; controls keep their natural width instead of stretching.
        Row(
            modifier = modifier
                .fillMaxWidth()
                .background(colors.surface, shape)
                .border(1.dp, colors.line, shape)
                .padding(spacing.s2),
            horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(360.dp)) { modeRow() }
            Box(Modifier.width(240.dp)) { stepper() }
            Spacer(Modifier.weight(1f))
            if (running) {
                stop(Modifier)
                Box(Modifier.padding(horizontal = spacing.s1).width(1.dp).height(32.dp).background(colors.line))
            }
            if (started) lap(Modifier)
            if (hasWorkout) intervalNav()
            primary(Modifier.width(240.dp))
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .background(colors.surface, shape)
                .border(1.dp, colors.line, shape)
                .padding(spacing.s2),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            modeRow()
            stepper()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Stop sits on the far left, out of the thumb zone and fenced off from Lap.
                if (running) {
                    stop(Modifier)
                    Box(Modifier.padding(horizontal = spacing.s1).width(1.dp).height(32.dp).background(colors.line))
                }
                if (started) lap(Modifier)
                if (hasWorkout) intervalNav()
                primary(Modifier.weight(1f))
            }
        }
    }
}

private fun modeLabel(mode: ControlMode, short: Boolean): String = when (mode) {
    ControlMode.ERG -> "ERG"
    ControlMode.RESISTANCE -> if (short) "Res." else "Resistance"
    ControlMode.SIM -> "Slope"
}

private fun packIntoRows(
    tiles: List<RideTilePlacement>,
    sizeClass: DaftWindowSizeClass,
): List<List<RideTilePlacement>> {
    val rows = ArrayList<List<RideTilePlacement>>()
    var current = ArrayList<RideTilePlacement>()
    var usedCols = 0
    for (tile in tiles) {
        val cols = RideTileCatalog.effectiveCols(tile, sizeClass)
        if (current.isNotEmpty() && usedCols + cols > RideTileCatalog.GRID_COLS) {
            rows.add(current)
            current = ArrayList()
            usedCols = 0
        }
        current.add(tile)
        usedCols += cols
    }
    if (current.isNotEmpty()) rows.add(current)
    return rows
}

private fun formatDuration(totalSec: Int): String {
    val s = totalSec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) {
        "$h:${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    } else {
        "${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    }
}

private fun formatOneDecimal(v: Double): String {
    val scaled = (v * 10.0).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val a = abs(scaled)
    return "$sign${a / 10}.${a % 10}"
}

private fun formatTwoDecimals(v: Double): String {
    val scaled = (v * 100.0).roundToInt()
    val sign = if (scaled < 0) "-" else ""
    val a = abs(scaled)
    return "$sign${a / 100}.${(a % 100).toString().padStart(2, '0')}"
}

private fun formatDistanceKm(meters: Double): String = formatTwoDecimals(meters / 1000.0)

private fun signedInt(v: Int): String = if (v > 0) "+$v" else "$v"
