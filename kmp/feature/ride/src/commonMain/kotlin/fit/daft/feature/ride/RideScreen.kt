package fit.daft.feature.ride

import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import androidx.compose.material3.Surface
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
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
import fit.daft.ui.designsystem.daftFocusRing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
    onOpenPrivacy: (() -> Unit)? = null,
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
                                onIntent = onIntent,
                                rows = RideTileCatalog.effectiveRows(placement, windowSizeClass),
                                preferNativeMap = preferNativeMap,
                                modifier = Modifier
                                    .weight(cols.toFloat())
                                    .fillMaxSize(),
                            )
                        }
                    }
                }
                // The controls float over the tiles: the last one can be scrolled clear of them.
                Spacer(Modifier.height(CONTROLS_CLEARANCE))
            }

    }

    val waker = remember { RideControlsWaker() }
    LaunchedEffect(state.watchStatus) { onIntent(RideIntent.RefreshBeaconChoices) }

    BoxWithConstraints(modifier.fillMaxSize().background(colors.bg).wakesRideControls(waker)) {
    // Phone landscape (e.g. 844x390): the header collapses to one line.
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
                    text = daftString("kmp.ride.sensorDropout", mapOf("list" to state.dropoutSensors.joinToString(", "))),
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
                        text = daftString("kmp.common.dismiss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.ink,
                        modifier = Modifier.clickable { onIntent(RideIntent.DismissError) }.padding(spacing.s1),
                    )
                }
            }
        }

        tileGrid(Modifier.weight(1f).fillMaxWidth())
    }
        RideFloatingControls(
            state = state,
            onIntent = onIntent,
            waker = waker,
            onOpenPrivacy = onOpenPrivacy,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (state.showFinishDialog) {
        var confirmDiscard by remember { mutableStateOf(false) }
        DaftDialog(
            title = daftString("kmp.ride.finishTitle"),
            onDismissRequest = { onIntent(RideIntent.DismissFinish) },
            confirmLabel = daftString("kmp.ride.finishSave"),
            onConfirm = { onIntent(RideIntent.FinishAndSave()) },
            dismissLabel = daftString("kmp.ride.keepRiding"),
            // Discard sits bottom-left, away from Save, as a danger text button that asks first.
            leadingAction = {
                TextButton(onClick = { confirmDiscard = true }) {
                    Text(daftString("kmp.ride.discard"), color = colors.danger)
                }
            },
        ) {
            Text(
                text = daftString(
                    "kmp.ride.finishBody",
                    mapOf("time" to formatDuration(state.elapsedSec), "distance" to "${formatDistance(state.distanceM, LocalDaftUnits.current)} ${LocalDaftUnits.current.distance}"),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
        }
        if (confirmDiscard) {
            DaftDialog(
                title = daftString("kmp.ride.discardTitle"),
                onDismissRequest = { confirmDiscard = false },
                confirmLabel = daftString("kmp.ride.discard"),
                onConfirm = {
                    confirmDiscard = false
                    onIntent(RideIntent.DiscardRide)
                },
                dismissLabel = daftString("common.cancel"),
                confirmDestructive = true,
            ) {
                Text(daftString("kmp.ride.discardBody"), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
            }
        }
    }

    if (state.showWorkoutPicker) {
        WorkoutPickerSheet(onClose = { onIntent(RideIntent.ToggleWorkoutPicker(false)) }) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(spacing.s1),
            ) {
                item {
                    OutlinedButton(
                        onClick = { onIntent(RideIntent.SelectWorkout(null)) },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text(daftString("kmp.ride.freeRide"), color = colors.ink)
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
                            text = daftString("kmp.ride.intervalsCount", mapOf("n" to w.intervals.size)),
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
                RideWorkoutButton(state, onIntent, Modifier.widthIn(max = 140.dp))
                screenSwitcher(Modifier.weight(1f))
                Box(modifier = Modifier.widthIn(max = 200.dp)) { sensorHeaderSlot() }
                RideOverflow(state, onIntent, inline = false)
            }
        }
        isCompact -> {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                // Its own 48dp row, so its touch target cannot reach into the row below.
                // Capacitor order: photo pill and sensors on the left, Edit layout and the look menu on the right.
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { sensorHeaderSlot() }
                    RideOverflow(state, onIntent)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.s1),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RideWorkoutButton(state, onIntent, Modifier.weight(1f))
                }
                screenSwitcher(Modifier.fillMaxWidth())
            }
        }
        else -> {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s1)) {
                // Its own 48dp row, so its touch target cannot reach into the row below.
                // Capacitor order: photo pill and sensors on the left, Edit layout and the look menu on the right.
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { sensorHeaderSlot() }
                    RideOverflow(state, onIntent)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    screenSwitcher(Modifier.width(320.dp))
                    RideWorkoutButton(state, onIntent, Modifier.weight(1f))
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
                text = beaconPill(state),
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.danger,
            )
        }
    }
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
            text = state.workout?.meta?.name ?: daftString("kmp.ride.freeRide"),
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    }
}

/** Right side of the ride header (Capacitor order): Edit layout, then the outdoor high-contrast look. */
@Composable
private fun RideOverflow(state: RideUiState, onIntent: (RideIntent) -> Unit, inline: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
    if (inline) IconButton(onClick = { onIntent(RideIntent.ToggleLayoutEditor(true)) }, modifier = Modifier.daftFocusRing(CircleShape)) {
        Icon(DaftIcons.Dashboard, contentDescription = daftString("layout.editLayout"), tint = DaftThemeTokens.colors.ink)
    }
    DaftOverflowMenu(
        contentDescription = daftString("kmp.ride.moreRideOptions"),
        items = listOfNotNull(
            // Phone landscape has no room for the icon, so Edit layout stays in the menu there.
            if (inline) null else DaftMenuItem(label = daftString("layout.editLayout"), icon = DaftIcons.Dashboard, onClick = { onIntent(RideIntent.ToggleLayoutEditor(true)) }),
            DaftMenuItem(
                label = if (state.outdoorHighContrast) daftString("kmp.ride.indoorLook") else daftString("kmp.ride.outdoorLookHighContrast"),
                icon = if (state.outdoorHighContrast) DaftIcons.FullscreenExit else DaftIcons.Fullscreen,
                onClick = { onIntent(RideIntent.ToggleOutdoorTheme) },
            ),
        ),
    )
    }
}

@Composable
private fun RideTileView(
    placement: RideTilePlacement,
    state: RideUiState,
    onIntent: (RideIntent) -> Unit,
    rows: Int,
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
            // the virtual partner's dot, as on the Capacitor ride map
            partnerPosition = state.partnerUpdate?.let { p ->
                val lat = p.lat; val lon = p.lon
                if (lat != null && lon != null) fit.daft.ui.maps.RouteMapPoint(lat, lon) else null
            },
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
                label = daftString("analysis.power"),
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
            label = daftString("ride.power3s"),
            value = state.power3s?.roundToInt()?.toString() ?: "--",
            unit = "W",
            accentColor = state.power3s?.let { zones.textColor(ChartMath.powerZoneFor(it, state.ftp)) },
            modifier = modifier,
        )
        "power-10s" -> DaftMetricTile(
            label = daftString("kmp.ride.power10s"),
            value = state.power10s?.roundToInt()?.toString() ?: "--",
            unit = "W",
            modifier = modifier,
        )
        "power-30s" -> DaftMetricTile(
            label = daftString("kmp.ride.power30s"),
            value = state.power30s?.roundToInt()?.toString() ?: "--",
            unit = "W",
            modifier = modifier,
        )
        "np" -> DaftMetricTile(
            label = daftString("analysis.np"),
            value = state.summary?.np?.takeIf { it > 0 }?.roundToInt()?.toString() ?: "--",
            unit = "W",
            modifier = modifier,
        )
        "heart-rate" -> DaftMetricTile(
            label = daftString("analysis.heartRate"),
            value = state.heartRate?.roundToInt()?.toString() ?: "--",
            unit = "bpm",
            accentColor = colors.hr,
            modifier = modifier,
        )
        "cadence" -> DaftMetricTile(
            label = daftString("analysis.cadence"),
            value = state.cadence?.roundToInt()?.toString() ?: "--",
            unit = "rpm",
            accentColor = colors.cadence,
            modifier = modifier,
        )
        "speed" -> DaftMetricTile(
            label = daftString("ride.speed"),
            value = state.speedMps?.let { formatOneDecimal(LocalDaftUnits.current.ofMps(it)) } ?: "--",
            unit = LocalDaftUnits.current.speed,
            modifier = modifier,
        )
        "distance" -> DaftMetricTile(
            label = daftString("analysis.distance"),
            value = formatDistance(state.distanceM, LocalDaftUnits.current),
            unit = LocalDaftUnits.current.distance,
            modifier = modifier,
        )
        "elapsed-time" -> DaftMetricTile(
            label = daftString("kmp.ride.elapsed"),
            value = formatDuration(state.elapsedSec),
            modifier = modifier,
        )
        "lap-time" -> DaftMetricTile(
            label = daftString("rideSvc.lap"),
            value = formatDuration(state.lapTimeSec),
            modifier = modifier,
        )
        "interval-time" -> DaftMetricTile(
            label = daftString("kmp.ride.interval"),
            value = formatDuration(state.stepTimeSec),
            modifier = modifier,
        )
        "target" -> DaftMetricTile(
            label = when (state.controlMode) {
                ControlMode.ERG -> daftString("tile.target.name")
                ControlMode.RESISTANCE -> daftString("kmp.ride.resist")
                ControlMode.SIM -> daftString("ride.grade")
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
            label = daftString("kmp.ride.wBal"),
            value = state.summary?.wbal?.let { formatOneDecimal(it / 1000.0) } ?: "--",
            unit = "kJ",
            accentColor = colors.wbal,
            modifier = modifier,
        )
        "tss" -> DaftMetricTile(
            label = daftString("analysis.tss"),
            value = state.summary?.tss?.let { formatOneDecimal(it) } ?: "--",
            modifier = modifier,
        )
        "if" -> DaftMetricTile(
            label = daftString("analysis.if"),
            value = state.summary?.intensity?.let { formatTwoDecimals(it) } ?: "--",
            modifier = modifier,
        )
        "grade" -> DaftMetricTile(
            label = daftString("ride.grade"),
            value = state.gradePct?.let { formatOneDecimal(it) } ?: "--",
            unit = "%",
            modifier = modifier,
        )
        "smo2" -> DaftMetricTile(
            label = daftString("tile.smo2.name"),
            value = state.smo2?.let { formatOneDecimal(it) } ?: "--",
            unit = "%",
            modifier = modifier,
        )
        "core-temp" -> DaftMetricTile(
            label = daftString("kmp.ride.coreTemp"),
            value = state.coreTempC?.let { formatOneDecimal(it) } ?: "--",
            unit = "°C",
            modifier = modifier,
        )
        "fuelling" -> DaftMetricTile(
            label = daftString("kmp.ride.fuelling"),
            value = state.fuelling?.intake?.targetGh?.toString() ?: "--",
            unit = "g/h",
            modifier = modifier,
        )
        "trainer" -> RideTrainerTile(state = state, onIntent = onIntent, tall = rows >= 2, modifier = modifier)
        "partner" -> DaftMetricTile(
            label = daftString("tile.partner-gap.name"),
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

private fun formatDistance(meters: Double, units: DaftUnits): String = formatTwoDecimals(units.ofMeters(meters))

private fun signedInt(v: Int): String = if (v > 0) "+$v" else "$v"

/**
 * The workout list. On a short window (phone landscape, under 480dp tall) it is a full-height
 * sheet so the list gets the whole height; otherwise a dialog with a list of at most 300dp.
 */
@Composable
private fun WorkoutPickerSheet(onClose: () -> Unit, list: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    val density = LocalDensity.current
    val heightDp = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    if (heightDp < 480.dp) {
        Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(color = colors.surface, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().padding(horizontal = DaftThemeTokens.spacing.s3)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            daftString("kmp.ride.selectWorkout"),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onClose) {
                            Icon(DaftIcons.Close, contentDescription = daftString("common.close"), tint = colors.ink)
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) { list() }
                }
            }
        }
    } else {
        DaftDialog(
            title = daftString("kmp.ride.selectWorkout"),
            onDismissRequest = onClose,
            dismissLabel = daftString("common.close"),
        ) {
            Box(Modifier.fillMaxWidth().heightIn(max = 300.dp)) { list() }
        }
    }
}
