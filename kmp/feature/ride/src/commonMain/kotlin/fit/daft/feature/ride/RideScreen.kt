package fit.daft.feature.ride

import kotlin.math.sqrt
import androidx.compose.ui.unit.DpSize
import fit.daft.ui.designsystem.tiles.TileText
import fit.daft.domain.workouts.isRun
import fit.daft.ui.designsystem.LocalSportsChoice
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.pager.PagerState
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import fit.daft.ui.charts.CourseProfilePoint
import fit.daft.ui.charts.CourseProfileGraph
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.domain.model.TimerStatus
import kotlin.math.max
import kotlinx.coroutines.flow.drop
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import fit.daft.ui.designsystem.daftFocusRing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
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
import fit.daft.ui.charts.ChartMath
import fit.daft.ui.charts.LiveTelemetryChart
import fit.daft.ui.charts.WorkoutProfileGraph
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftMetricTile
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.tiles.DaftTileEditorHost
import fit.daft.ui.designsystem.tiles.DaftTileGrid
import fit.daft.ui.designsystem.tiles.TileContent
import fit.daft.ui.designsystem.tiles.tileArea
import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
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
    /** Edit layout; null hides it. */
    layoutActions: RideLayoutActions? = null,
    fullScreen: Boolean = false,
    /** Toggles full screen; null where the app can't. */
    onFullScreen: (() -> Unit)? = null,
    /** Shown above the tiles (the readiness note). */
    noteSlot: @Composable () -> Unit = {},
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val screens = layoutScreens.ifEmpty { RideTileCatalog.defaultScreensFor(windowSizeClass) }
    val safeIndex = state.selectedScreenIndex.coerceIn(0, screens.lastIndex)
    val activeScreen = screens[safeIndex]
    val pager = rememberPagerState(initialPage = safeIndex) { screens.size }
    val canEdit = layoutActions != null && state.watchStatus !in RIDING
    val editing = canEdit && state.showLayoutEditor
    LaunchedEffect(editing) { if (!editing && state.showLayoutEditor) onIntent(RideIntent.ToggleLayoutEditor(false)) }
    val run = state.activityKind.isRun
    val editor = remember(windowSizeClass, run) { rideTileEditor(windowSizeClass) }
    editor.update(
        pages = remember(screens, windowSizeClass) { screens.map { s -> s.tiles.map { it.onGrid(windowSizeClass) } } },
        page = safeIndex,
        enabled = canEdit,
        editing = editing,
        onStart = { onIntent(RideIntent.ToggleLayoutEditor(true)) },
        onStop = { onIntent(RideIntent.ToggleLayoutEditor(false)) },
        onSave = { layoutActions?.save(withTiles(screens, it)) },
        onPage = { onIntent(RideIntent.SelectScreen(it)) },
        copy = { screens },
        restore = { old -> layoutActions?.save((old as List<*>).filterIsInstance<RideScreenConfig>()) },
    )
    LaunchedEffect(safeIndex, screens.size) {
        if (pager.currentPage != safeIndex) pager.animateScrollToPage(safeIndex)
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { onIntent(RideIntent.SelectScreen(it)) }
    }

    // Tiles grow with the text size chosen on the device, so the numbers aren't cut off.
    val textScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val rowHeight: Dp = when (windowSizeClass) {
        DaftWindowSizeClass.COMPACT -> 82.dp
        DaftWindowSizeClass.MEDIUM -> 74.dp
        DaftWindowSizeClass.EXPANDED -> 88.dp
    } * textScale
    fun tile(nativeMap: Boolean): TileContent = { t, m -> RideTileView(t.placement(), state, onIntent, rows = t.h, preferNativeMap = nativeMap, modifier = m) }

    val waker = remember { RideControlsWaker() }
    LaunchedEffect(state.watchStatus) { onIntent(RideIntent.RefreshBeaconChoices) }

    DaftTileEditorHost(
        editor = editor,
        offers = RIDE_TILE_OFFERS,
        nameOf = { rideTileName(it) },
        pageName = { i -> screens.getOrNull(i)?.let { screenLabel(it, i) }.orEmpty() },
        onReset = { layoutActions?.reset() },
        modifier = modifier,
        // A map that is in the hand or in the sheet is a drawing.
        tile = tile(nativeMap = false),
    ) {
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.bg).wakesRideControls(waker).daftPageInsets()) {
    // Phone landscape (e.g. 844x390): the header collapses to one line.
    val landscape = maxHeight < 480.dp && maxWidth > maxHeight
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(spacing.s2),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        // Header bar: embedded sensor-pill slot, outdoor/beacon/layout controls
        if (editing && layoutActions != null) RideEditHeader(
            editor = editor,
            screens = screens,
            index = safeIndex,
            actions = layoutActions,
            oneLine = landscape || windowSizeClass != DaftWindowSizeClass.COMPACT,
            onSelectScreen = { onIntent(RideIntent.SelectScreen(it)) },
        ) else RideHeaderBar(
            screens = screens,
            selectedIndex = safeIndex,
            state = state,
            windowSizeClass = windowSizeClass,
            onIntent = onIntent,
            sensorHeaderSlot = sensorHeaderSlot,
            collapsed = landscape,
            canEdit = canEdit,
            fullScreen = fullScreen,
            onFullScreen = onFullScreen,
        )

        // Dropout alert banner
        if (!editing && state.dropoutSensors.isNotEmpty()) {
            val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
            val alarm = colors.tone(colors.danger)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(alarm.container, shape)
                    .padding(horizontal = spacing.s3, vertical = spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
            ) {
                Icon(
                    imageVector = DaftIcons.Sensors,
                    contentDescription = null,
                    tint = alarm.content,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = daftString("kmp.ride.sensorDropout", mapOf("list" to state.dropoutSensors.joinToString(", "))),
                    style = MaterialTheme.typography.labelMedium,
                    color = alarm.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Active text cue banner from workout
        if (!editing && state.activeTextCue.isNotBlank()) {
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

        state.notice?.let { n ->
            DaftCard(accentStripeColor = colors.accent) { Text(daftString(n.key, n.params), style = MaterialTheme.typography.bodyMedium, color = colors.ink) }
        }

        if (!editing) noteSlot()

        // Side by side: swipe for the next.
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().tileArea(editor), key = { screens.getOrNull(it)?.id ?: it }, pageSpacing = spacing.s2, userScrollEnabled = !editing) { page ->
            DaftTileGrid(
                editor = editor,
                index = page,
                rowHeight = rowHeight,
                nameOf = { rideTileName(it) },
                // The controls float over the tiles: the last one can be scrolled clear of them.
                bottomRoom = if (editing) spacing.s5 else CONTROLS_CLEARANCE,
                empty = { Text(daftString("ride.emptyScreen"), style = MaterialTheme.typography.bodyMedium, color = colors.muted, modifier = Modifier.padding(spacing.s4)) },
                tile = tile(preferNativeMap),
            )
        }
    }
        if (!editing) RideScreenHint(pager, screens, Modifier.align(Alignment.TopCenter).padding(top = spacing.s2))
        if (!editing) RideFloatingControls(
            state = state,
            onIntent = onIntent,
            waker = waker,
            onOpenPrivacy = onOpenPrivacy,
            heroSize = if (landscape) 72.dp else 88.dp,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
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
        val sports = LocalSportsChoice.current
        // The workouts of the sport at hand come first; a sport the rider doesn't do is left out.
        val offered = remember(state.availableWorkouts, state.activityKind, sports) {
            state.availableWorkouts.filter { if (it.isRun) sports.running else sports.cycling }.sortedBy { it.isRun != state.activityKind.isRun }
        }
        WorkoutPickerSheet(onClose = { onIntent(RideIntent.ToggleWorkoutPicker(false)) }) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(spacing.s1),
            ) {
                item {
                    FilledTonalButton(
                        onClick = { onIntent(RideIntent.SelectWorkout(null)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(daftString("kmp.ride.freeRide"), color = colors.ink)
                    }
                }
                items(offered, key = { it.id ?: it.meta.name }) { w ->
                    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(colors.surface2, shape)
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
                            style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                            color = colors.muted,
                        )
                    }
                }
            }
        }
    }

    state.testOutcome?.let { TestResultDialog(it, onIntent) }
}

private val RIDING = setOf(TimerStatus.STARTED, TimerStatus.PAUSED)

/** The screen's name in the rider's language, unless the rider named it (`screenLabel` in tiles.js). */
@Composable
internal fun screenLabel(screen: RideScreenConfig, index: Int): String {
    val name = screen.name.trim()
    val number = Regex("^Screen (\\d+)$").find(name)?.groupValues?.get(1)
    return when {
        name.isEmpty() || number != null -> daftString("ride.screenN", mapOf("n" to (number ?: "${index + 1}")))
        BUILT_IN_NAMES[screen.id] == name -> daftString("ride.screenName.${screen.id}")
        else -> name
    }
}

private val BUILT_IN_NAMES = mapOf("ride" to "Ride", "run" to "Run", "big" to "Big numbers", "chart" to "Chart")

@Composable
private fun RideHeaderBar(
    screens: List<RideScreenConfig>,
    selectedIndex: Int,
    state: RideUiState,
    windowSizeClass: DaftWindowSizeClass,
    onIntent: (RideIntent) -> Unit,
    sensorHeaderSlot: @Composable () -> Unit,
    collapsed: Boolean = false,
    canEdit: Boolean = true,
    fullScreen: Boolean = false,
    onFullScreen: (() -> Unit)? = null,
) {
    val spacing = DaftThemeTokens.spacing
    val names = screens.mapIndexed { i, s -> screenLabel(s, i) }
    val screenSwitcher: @Composable (Modifier) -> Unit = { m ->
        val pick: (Int) -> Unit = { onIntent(RideIntent.SelectScreen(it)) }
        if (screens.size <= MAX_SEGMENTS) {
            DaftSegmentedControl(options = screens.indices.toList(), selected = selectedIndex, onSelect = pick, labelOf = { names[it] }, modifier = m)
        } else {
            // Too many names for one row of segments.
            DaftChipSelect(options = screens.indices.toList(), selected = selectedIndex, onSelect = pick, labelOf = { names[it] }, contentDescription = daftString("ride.screens"), modifier = m)
        }
    }
    when {
        collapsed -> {
            // Phone landscape: everything on one line, the sensor pills scroll inside it.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { sensorHeaderSlot() }
                RideOverflow(state, onIntent, canEdit, fullScreen, onFullScreen, inline = false)
            }
        }
        else -> {
            // Its own 48dp row, so its touch target cannot reach into the row below.
            // Capacitor order: photo pill and sensors on the left, Edit layout and the look menu on the right.
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { sensorHeaderSlot() }
                // A mouse can't swipe, so a wide window keeps the names to click.
                if (windowSizeClass == DaftWindowSizeClass.EXPANDED && screens.size > 1) screenSwitcher(Modifier.width(320.dp))
                RideOverflow(state, onIntent, canEdit, fullScreen, onFullScreen)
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
                style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                color = colors.danger,
            )
        }
    }
}

/** The workout name; tap to pick another workout or free ride. */
/** The screen's name and its place among the others, for a moment while swiping (`hint()` in ride-screens.js). */
@Composable
private fun RideScreenHint(pager: PagerState, screens: List<RideScreenConfig>, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress }.collectLatest { moving ->
            if (moving) {
                shown = true
            } else if (shown) {
                delay(HINT_MS)
                shown = false
            }
        }
    }
    val colors = DaftThemeTokens.colors
    val current = pager.currentPage.coerceIn(0, screens.lastIndex)
    AnimatedVisibility(
        visible = shown && screens.size > 1,
        modifier = modifier,
        enter = fadeIn() + scaleIn(initialScale = 0.95f),
        exit = fadeOut() + scaleOut(targetScale = 0.95f),
    ) {
        Column(
            Modifier
                .background(colors.ink, RoundedCornerShape(DaftThemeTokens.radii.medium))
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                screenLabel(screens[current], current),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = colors.bg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 200.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(screens.size) { i ->
                    Box(Modifier.size(width = if (i == current) 16.dp else 6.dp, height = 6.dp).background(colors.bg.copy(alpha = if (i == current) 1f else 0.5f), CircleShape))
                }
            }
        }
    }
}

/** Right side of the ride header (Capacitor order): Edit layout, Full screen, then the outdoor high-contrast look. */
@Composable
private fun RideOverflow(
    state: RideUiState,
    onIntent: (RideIntent) -> Unit,
    canEdit: Boolean,
    fullScreen: Boolean,
    onFullScreen: (() -> Unit)?,
    inline: Boolean = true,
) {
    val fullLabel = daftString(if (fullScreen) "layout.exitFullScreen" else "layout.fullScreen")
    val fullIcon = if (fullScreen) DaftIcons.FullscreenExit else DaftIcons.Fullscreen
    Row(verticalAlignment = Alignment.CenterVertically) {
    if (inline && canEdit) IconButton(onClick = { onIntent(RideIntent.ToggleLayoutEditor(true)) }, modifier = Modifier.daftFocusRing(CircleShape)) {
        Icon(DaftIcons.Dashboard, contentDescription = daftString("layout.editLayout"), tint = DaftThemeTokens.colors.ink)
    }
    if (inline && onFullScreen != null) IconButton(onClick = onFullScreen, modifier = Modifier.daftFocusRing(CircleShape)) {
        Icon(fullIcon, contentDescription = fullLabel, tint = DaftThemeTokens.colors.ink)
    }
    DaftOverflowMenu(
        contentDescription = daftString("kmp.ride.moreRideOptions"),
        items = listOfNotNull(
            DaftMenuItem(
                label = "${daftString("tile.workout.name")}: ${state.workout?.meta?.name ?: daftString("kmp.ride.freeRide")}",
                icon = DaftIcons.List,
                onClick = { onIntent(RideIntent.ToggleWorkoutPicker(true)) },
            ),
            // Phone landscape has no room for the icon, so Edit layout stays in the menu there.
            if (inline || onFullScreen == null) null else DaftMenuItem(label = fullLabel, icon = fullIcon, onClick = onFullScreen),
            if (inline || !canEdit) null else DaftMenuItem(label = daftString("layout.editLayout"), icon = DaftIcons.Dashboard, onClick = { onIntent(RideIntent.ToggleLayoutEditor(true)) }),
            DaftMenuItem(
                label = if (state.outdoorHighContrast) daftString("kmp.ride.indoorLook") else daftString("kmp.ride.outdoorLookHighContrast"),
                icon = if (state.outdoorHighContrast) DaftIcons.Home else DaftIcons.ZoomOut,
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
    val powerZone = state.powerHue(state.power)
    val powerAccent: Color? = powerZone?.let { zones.textColor(it) }
    val run = state.activityKind.isRun
    val zoneNames = (if (run) RUN_ZONE_KEYS else POWER_ZONE_KEYS).map { daftString(it) }
    val isHero = placement.id == "power" && (placement.h ?: 1) >= 2

    when (placement.id) {
        "chart" -> LiveTelemetryChart(
            samples = state.liveChartSamples,
            ftp = if (run) state.runThresholdPower?.toDouble() ?: state.ftp else state.ftp,
            modifier = modifier,
        )
        "workout" -> if ((state.workout?.points?.size ?: 0) > 1) CourseProfileGraph(
            points = remember(state.workout) {
                state.workout?.let { it.pointsSimplified?.takeIf { p -> p.size > 1 } ?: it.points }.orEmpty().map { CourseProfilePoint(it.distance, it.y, it.slope) }
            },
            positionM = state.courseProgress?.distance,
            background = colors.surface,
            modifier = modifier,
        ) else RideWorkoutTile(state, modifier)
        "map" -> RouteMap(
            points = state.routePoints,
            style = if (colors.isDark) RouteMapStyle.DARK else RouteMapStyle.LIGHT,
            liveBeaconPosition = state.livePosition,
            preferNativeMap = preferNativeMap,
            modifier = modifier,
            coursePoints = state.coursePoints,
            // the virtual partner's dot, as on the Capacitor ride map
            partnerPosition = state.partnerUpdate?.let { p ->
                val lat = p.lat; val lon = p.lon
                if (lat != null && lon != null) fit.daft.ui.maps.RouteMapPoint(lat, lon) else null
            },
        )
        "stats" -> TileText(300.dp, 172.dp, modifier, max = 2f) { RideStatsTile(state = state, modifier = Modifier.fillMaxSize(), scale = it) }
        "power" -> {
            fun zoneText(z: Int?): String? = z?.takeIf { isHero }?.let {
                // The fifth zone of a run has the sixth hue.
                val n = if (run && it == 6) 5 else it
                "Z$n ${zoneNames[n - 1]}"
            }
            fun solid(z: Int?): Color? = z?.takeIf { isHero }?.let { zones.fillColor(it) }
            val zone3s = state.powerHue(state.power3s)
            val wkg = state.power?.takeIf { isHero && state.weightKg > 0 }?.let { "${formatOneDecimal(it / state.weightKg)} W/kg" }
            FacesTile(
                placement.id,
                listOf(
                    Face(daftString("ride.power"), whole(state.power), "W", powerAccent, if (state.powerMatchActive) "Match ${signedInt(state.powerMatchOffset)} W" else zoneText(powerZone), solid(powerZone), wkg),
                    Face(daftString("ride.power3s"), whole(state.power3s), "W", zone3s?.let { zones.textColor(it) }, zoneText(zone3s), solid(zone3s)),
                ),
                modifier,
                hero = isHero,
            )
        }
        "target" -> TileText(NUMBER_TILE.width, NUMBER_TILE.height, modifier) { scale -> if (run) {
            val units = LocalDaftUnits.current
            DaftMetricTile(
                labelScale = labelScale(scale),
                label = daftString("kmp.ride.targetPace"),
                value = state.speedTargetMps?.let { formatPace(units.ofSecPerKm(1000.0 / it)) } ?: "--",
                unit = units.pace,
                accentColor = colors.accent,
                modifier = Modifier.fillMaxSize(),
            )
        } else DaftMetricTile(
                labelScale = labelScale(scale),
            label = when (state.controlMode) {
                ControlMode.ERG -> daftString("tile.target.name")
                ControlMode.RESISTANCE -> daftString("kmp.ride.resist")
                ControlMode.SIM -> daftString("ride.slope")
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
            modifier = Modifier.fillMaxSize(),
        ) }
        "trainer" -> TileText(320.dp, if (rows >= 2) 172.dp else 82.dp, modifier, max = 1.6f) { RideTrainerTile(state = state, onIntent = onIntent, tall = rows >= 2, modifier = Modifier.fillMaxSize()) }
        else -> {
            val gauge = IndicatorKind.ofTile(placement.id)
            if (gauge != null) {
                TileText(NUMBER_TILE.width, NUMBER_TILE.height, modifier) { RideIndicatorTile(gauge, state, onIntent, Modifier.fillMaxSize()) }
            } else {
                FacesTile(placement.id, metricFaces(placement.id, state), modifier, hero = placement.id == "pace" && rows >= 2)
            }
        }
    }
}

/** The workout's blocks with the current step over them: a wave that fills up as the step goes by. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RideWorkoutTile(state: RideUiState, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val blocks = state.workoutBlocks.filter { it.durationSeconds > 0 }
    var start = 0.0
    var step = -1
    for ((i, b) in blocks.withIndex()) {
        if (state.workoutPlayheadSec < start + b.durationSeconds || i == blocks.lastIndex) {
            step = i
            break
        }
        start += b.durationSeconds
    }
    val block = blocks.getOrNull(step)
    BoxWithConstraints(modifier.background(colors.surface, RoundedCornerShape(DaftThemeTokens.radii.card)).padding(horizontal = 14.dp, vertical = 10.dp)) {
        // A one-row tile only has room for the blocks.
        val roomy = maxHeight >= 96.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (roomy && block != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(daftString("tile.workout.name"), style = MaterialTheme.typography.titleSmall, color = colors.ink)
                    Text(
                        daftString("kmp.ride.stepOf", mapOf("n" to "${step + 1}", "total" to "${blocks.size}")),
                        style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
                        color = colors.muted,
                    )
                }
                val zone = ChartMath.powerZoneFor((block.startPowerPct + block.endPowerPct) / 2, 1.0)
                LinearWavyProgressIndicator(
                    progress = { ((state.workoutPlayheadSec - start) / block.durationSeconds).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = DaftThemeTokens.zones.fillColor(zone),
                    trackColor = colors.surface3,
                    // Still while paused.
                    waveSpeed = if (state.watchStatus == TimerStatus.STARTED) WavyProgressIndicatorDefaults.LinearDeterminateWavelength / 2 else 0.dp,
                )
            }
            WorkoutProfileGraph(blocks = state.workoutBlocks, playheadSeconds = state.workoutPlayheadSec, background = Color.Transparent, modifier = Modifier.weight(1f))
        }
    }
}

/** One face of a metric tile. A tile with more than one shows the next at a tap, as in the web app. */
private class Face(
    val label: String,
    val value: String,
    val unit: String = "",
    val accent: Color? = null,
    val subtext: String? = null,
    val solid: Color? = null,
    val trailing: String? = null,
)

@Composable
private fun FacesTile(id: String, faces: List<Face>, modifier: Modifier, hero: Boolean = false) {
    var shown by rememberSaveable(id) { mutableStateOf(0) }
    val face = faces[shown.coerceIn(faces.indices)]
    val size = if (hero) HERO_TILE else NUMBER_TILE
    TileText(size.width, size.height, modifier) { scale ->
    DaftMetricTile(
        labelScale = labelScale(scale, hero),
        label = face.label,
        value = face.value,
        unit = face.unit,
        accentColor = face.accent,
        subtext = face.subtext,
        solidColor = face.solid,
        trailing = face.trailing,
        hero = hero,
        modifier = if (faces.size > 1) {
            Modifier.fillMaxSize().clip(RoundedCornerShape(if (hero) DaftThemeTokens.radii.large else DaftThemeTokens.radii.medium)).clickable { shown = (shown + 1) % faces.size }
        } else {
            Modifier.fillMaxSize()
        },
    )
    }
}

/** The tiles the text sizes were made for: a number on a phone, and Power at the top of it. */
private val NUMBER_TILE = DpSize(126.dp, 82.dp)
private val HERO_TILE = DpSize(260.dp, 172.dp)

/** Small texts grow with the root of the tile's size, the same on Power as on the other tiles; [scale] is what all its text got. */
private fun labelScale(scale: Float, hero: Boolean = false): Float = sqrt(if (hero) scale * (HERO_TILE.height / NUMBER_TILE.height) else scale) / scale

/** What each number tile shows (`src/views/ride-metric.js` and the tiles in `index.html`). */
@Composable
private fun metricFaces(id: String, state: RideUiState): List<Face> {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val s = state.summary
    val f = state.figures
    val steps = if (state.activityKind.isRun) "spm" else "rpm"
    val name = daftString(RideTileCatalog.find(id)?.labelKey ?: id)
    fun pace(mps: Double?): String = mps?.takeIf { it > MIN_PACE_MPS }?.let { formatPace(units.ofSecPerKm(1000.0 / it)) } ?: "--"
    fun speed(mps: Double?): String = mps?.let { formatOneDecimal(units.ofMps(it)) } ?: "--"
    fun metres(m: Double?): String = m?.let { units.ofHeight(max(0.0, it)).roundToInt().toString() } ?: "--"
    val course = state.courseProgress
    return when (id) {
        "power-3s" -> listOf(Face(name, whole(state.power3s), "W", state.powerHue(state.power3s)?.let { DaftThemeTokens.zones.textColor(it) }))
        "power-10s" -> listOf(Face(name, whole(state.power10s), "W"))
        "power-30s" -> listOf(Face(name, whole(state.power30s), "W"))
        "power-lap" -> listOf(Face(name, whole(f.lapPower), "W"))
        "power-avg" -> listOf(
            Face(daftString("ride.powerLap"), whole(f.lapPower), "W"),
            Face(daftString("ride.powerAvg"), whole(s?.avgPower), "W"),
            Face(daftString("ride.kcal"), whole(s?.kj), "kcal"),
        )
        "power-np" -> listOf(Face(name, whole(s?.np), "W"))
        "power-max" -> listOf(Face(name, whole(s?.maxPower), "W"))
        "power-wkg" -> listOf(Face(name, state.power?.takeIf { it > 0 && state.weightKg > 0 }?.let { formatTwoDecimals(it / state.weightKg) } ?: "--", "W/kg"))
        "heart-rate" -> listOf(
            Face(name, whole(state.heartRate), "bpm", colors.hr),
            Face(daftString("tile.hr-avg.name"), whole(s?.avgHR), "bpm", colors.hr),
            Face(daftString("tile.hr-max.name"), whole(s?.maxHR), "bpm", colors.hr),
        )
        "hr-avg" -> listOf(Face(name, whole(s?.avgHR), "bpm"))
        "hr-lap" -> listOf(Face(name, whole(f.lapHr), "bpm"))
        "hr-max" -> listOf(Face(name, whole(s?.maxHR), "bpm"))
        "cadence" -> listOf(
            Face(name, whole(state.cadence), steps, colors.cadence, state.cadenceTarget?.let { "→ ${it.roundToInt()}" }),
            Face(daftString("ride.cadenceLap"), whole(f.lapCadence), steps, colors.cadence),
            Face(daftString("ride.cadenceAvg"), whole(s?.avgCadence), steps, colors.cadence),
            Face(daftString("ride.cadenceTarget"), whole(state.cadenceTarget), steps, colors.cadence),
        )
        "cadence-avg" -> listOf(Face(name, whole(s?.avgCadence), steps))
        "cadence-lap" -> listOf(Face(name, whole(f.lapCadence), steps))
        "speed" -> listOf(Face(name, speed(state.speedMps), units.speed))
        "speed-avg" -> listOf(Face(name, speed(f.avgSpeedMps), units.speed))
        "pace" -> listOf(Face(name, pace(state.speedMps), units.pace, colors.accent, state.speedTargetMps?.let { "→ ${pace(it)}" }))
        "pace-avg" -> listOf(Face(name, pace(f.avgSpeedMps), units.pace))
        "pace-lap" -> listOf(Face(name, pace(f.lapSpeedMps), units.pace))
        "pace-gap" -> listOf(Face(name, pace(f.gapSpeedMps), units.pace))
        "distance" -> listOf(Face(name, formatDistance(state.distanceM, units), units.distance))
        "partner-gap" -> {
            val gap = state.partnerUpdate?.gap?.takeIf { it.isFinite() }
            val sec = gap?.let { abs(it).roundToInt() }
            val unit = when {
                sec == null -> ""
                sec == 0 -> daftString("kmp.ride.level")
                gap > 0 -> daftString("kmp.ride.behind")
                else -> daftString("kmp.ride.ahead")
            }
            listOf(Face(name, sec?.let { if (it >= 60) formatPace(it.toDouble()) else "$it s" } ?: "--", unit, if (sec == null || sec == 0 || gap > 0) null else colors.good))
        }
        "route-left" -> listOf(Face(name, course?.left?.let { v -> units.ofMeters(v).let { if (it < 10) formatTwoDecimals(it) else formatOneDecimal(it) } } ?: "--", units.distance))
        "slope" -> listOf(Face(name, state.gradePct?.let(::formatOneDecimal) ?: "--", "%"))
        "ascent" -> listOf(Face(name, metres(state.ascentM), units.height))
        "route-climb" -> listOf(Face(name, course?.let { "${metres(it.climb)} / ${metres(it.climbTotal)}" } ?: "--", units.height))
        "climb-left" -> listOf(Face(name, metres(course?.climbLeft), units.height))
        "vam" -> listOf(Face(name, f.vam30?.roundToInt()?.toString() ?: "--", "m/h"))
        "vam-3s" -> listOf(Face(name, f.vam3?.roundToInt()?.toString() ?: "--", "m/h"))
        "interval-time" -> listOf(
            state.intervalMetersLeft?.let { m ->
                val inMetres = m < 1000.0 && units == DaftUnits.METRIC
                Face(daftString("kmp.ride.distanceLeft"), if (inMetres) "${m.roundToInt()}" else formatDistance(m, units), if (inMetres) "m" else units.distance)
            } ?: Face(name, formatDuration(state.intervalTimeSec)),
        )
        "elapsed-time" -> listOf(Face(name, formatDuration(state.elapsedSec)))
        "lap-time" -> listOf(Face(name, formatDuration(state.lapTimeSec)))
        "tss" -> listOf(Face(name, whole(s?.tss)))
        "if" -> listOf(Face(name, s?.intensity?.takeIf { it > 0 }?.let(::formatTwoDecimals) ?: "--"))
        "kj" -> listOf(Face(daftString("tile.kj.label"), whole(s?.kj), "kJ"))
        "fuelling" -> listOf(
            Face(name, state.fuelling?.burnedGrams?.toString() ?: "--", "g"),
            Face(daftString("kmp.ride.fuelling"), state.fuelling?.intake?.targetGh?.toString() ?: "--", "g/h"),
        )
        "smo2" -> listOf(Face(name, state.smo2?.let(::formatOneDecimal) ?: "--", "%"))
        "thb" -> listOf(Face(name, state.thb?.let(::formatOneDecimal) ?: "--", "g/dL"))
        "core-body-temperature" -> listOf(Face(name, state.coreTempC?.let(::formatOneDecimal) ?: "--", "°C"))
        "skin-temperature" -> listOf(Face(name, state.skinTempC?.let(::formatOneDecimal) ?: "--", "°C"))
        "wbal" -> listOf(Face(name, s?.wbal?.let { formatOneDecimal(it / 1000.0) } ?: "--", "kJ", colors.wbal))
        else -> listOf(Face(name, "--"))
    }
}

private const val MAX_SEGMENTS = 4
private const val HINT_MS = 1200L
/** Slower than this is standing still, not a pace. */
private const val MIN_PACE_MPS = 0.3

private fun whole(v: Double?): String = v?.takeIf { it.isFinite() && it > 0 }?.roundToInt()?.toString() ?: "--"

/** Seconds as m:ss. */
internal fun formatPace(sec: Double): String {
    val n = sec.roundToInt()
    return "${n / 60}:${(n % 60).toString().padStart(2, '0')}"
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
