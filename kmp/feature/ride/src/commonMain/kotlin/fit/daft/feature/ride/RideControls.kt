package fit.daft.feature.ride

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.TimerStatus
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.dismissOnEscape
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** How long the ride controls stay after the last touch, as in the Capacitor app (`app-bar.js`). */
internal const val CONTROLS_AWAY_MS: Long = 2_000L

/** Room under the last tile, so it can be scrolled clear of the floating controls. */
internal val CONTROLS_CLEARANCE = 112.dp

/** Wakes the floating controls: any touch, mouse move or key on the Ride page. */
internal class RideControlsWaker {
    val wakes = Channel<Unit>(Channel.CONFLATED)
    fun wake() {
        wakes.trySend(Unit)
    }
}

/** Reports every touch, mouse move and key press on the page to [waker] without consuming it. */
internal fun Modifier.wakesRideControls(waker: RideControlsWaker): Modifier = this
    .onPreviewKeyEvent {
        waker.wake()
        false
    }
    .pointerInput(waker) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial)
                waker.wake()
            }
        }
    }

/**
 * The ride controls (Capacitor `watch-control`): round buttons floating over the tiles. They step
 * away [CONTROLS_AWAY_MS] after the last touch and come back at the next one. They stay while the
 * hold menu is open or a button has keyboard focus.
 *
 * Idle: Start. Riding: Pause and Lap. Paused: Resume, and End set apart. Previous interval shows
 * with a workout.
 */
@Composable
internal fun RideFloatingControls(
    state: RideUiState,
    onIntent: (RideIntent) -> Unit,
    waker: RideControlsWaker,
    modifier: Modifier = Modifier,
    onOpenPrivacy: (() -> Unit)? = null,
    heroSize: Dp = 88.dp,
) {
    val spacing = DaftThemeTokens.spacing
    val haptics = LocalHapticFeedback.current
    val inputMode = LocalInputModeManager.current
    // Riders who need more time to act (Android accessibility setting) get it here too.
    val awayMs = LocalAccessibilityManager.current
        ?.calculateRecommendedTimeoutMillis(CONTROLS_AWAY_MS, containsIcons = true, containsControls = true)
        ?: CONTROLS_AWAY_MS
    var shown by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var keyboardFocus by remember { mutableStateOf(false) }
    val held = menuOpen || keyboardFocus

    LaunchedEffect(state.watchStatus, held, awayMs) {
        shown = true
        if (held) return@LaunchedEffect
        while (true) {
            if (withTimeoutOrNull(awayMs) { waker.wakes.receive() } == null) {
                shown = false
                waker.wakes.receive()
                shown = true
            }
        }
    }

    val send: (RideIntent) -> Unit = { intent ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        onIntent(intent)
    }
    val hasWorkout = state.workout != null
    val motion = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = shown,
        modifier = modifier,
        enter = fadeIn(motion.fastEffectsSpec()) + slideInVertically(motion.fastSpatialSpec()) { it / 4 },
        exit = fadeOut(motion.fastEffectsSpec()) + slideOutVertically(motion.fastSpatialSpec()) { it / 4 },
    ) {
        Row(
            modifier = Modifier
                .padding(bottom = spacing.s3)
                .onFocusChanged { keyboardFocus = it.hasFocus && inputMode.inputMode == InputMode.Keyboard },
            horizontalArrangement = Arrangement.spacedBy(spacing.s3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (state.watchStatus) {
                TimerStatus.STARTED -> {
                    RoundControl(DaftIcons.Pause, daftString("ride.pauseRide"), hero = heroSize, onClick = { send(RideIntent.Pause) })
                    if (hasWorkout) {
                        RoundControl(DaftIcons.SkipPrevious, daftString("ride.prevInterval"), onClick = { onIntent(RideIntent.PreviousInterval) })
                    }
                    RoundControl(
                        DaftIcons.Timer,
                        if (hasWorkout) daftString("ride.lapNext") else daftString("rideSvc.lap"),
                        onClick = { send(RideIntent.Lap) },
                    )
                }
                TimerStatus.PAUSED -> {
                    StartControl(state, heroSize, menuOpen, { menuOpen = it }, { send(RideIntent.Resume) }, onIntent, onOpenPrivacy)
                    if (hasWorkout) {
                        RoundControl(DaftIcons.SkipPrevious, daftString("ride.prevInterval"), onClick = { onIntent(RideIntent.PreviousInterval) })
                    }
                    // Set apart, so a bump next to Resume can't end the ride; it only opens the Finish dialog.
                    Spacer(Modifier.width(spacing.s1))
                    RoundControl(
                        DaftIcons.Stop,
                        daftString("ride.endRide"),
                        tint = DaftThemeTokens.colors.danger,
                        onClick = { onIntent(RideIntent.RequestFinish) },
                    )
                }
                else -> StartControl(state, heroSize, menuOpen, { menuOpen = it }, { send(RideIntent.Start) }, onIntent, onOpenPrivacy)
            }
        }
    }
}

@Composable
private fun RoundControl(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = DaftThemeTokens.colors.ink,
    /** Set for the main button: its size, in the shape and colour only that button has. */
    hero: Dp? = null,
) {
    val colors = DaftThemeTokens.colors
    val shape = if (hero != null) heroShape() else CircleShape
    Box(
        modifier = Modifier
            .size(hero ?: 56.dp)
            .daftFocusRing(shape)
            .clip(shape)
            .background(if (hero != null) colors.accentFill else colors.surface3, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (hero != null) colors.onAccentFill else tint, modifier = Modifier.size(if (hero != null) 36.dp else 26.dp))
    }
}

/**
 * Start (or Resume). A tap starts; a hold, a right click, or Shift+F10 / the menu key opens the
 * menu with the activity type and Live Beacon. The badge shows the activity type and goes red
 * while the beacon is on.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StartControl(
    state: RideUiState,
    size: Dp,
    menuOpen: Boolean,
    onMenuOpen: (Boolean) -> Unit,
    onStart: () -> Unit,
    onIntent: (RideIntent) -> Unit,
    onOpenPrivacy: (() -> Unit)?,
) {
    val colors = DaftThemeTokens.colors
    val shape = heroShape()
    val paused = state.watchStatus == TimerStatus.PAUSED
    // The activity type is fixed once the ride runs; Live Beacon stays open during a pause.
    val canOpen = !paused || state.liveBeaconActive || state.beaconCircles.isNotEmpty()
    val label = daftString(if (paused) "kmp.ride.resume" else "ride.startRide")
    val kind = activityLabel(state.activityKind)
    val open: () -> Unit = {
        onIntent(RideIntent.RefreshBeaconChoices)
        onMenuOpen(true)
    }
    Box {
        Box(
            modifier = Modifier
                .size(size)
                .onPreviewKeyEvent { e ->
                    val menuKey = e.key == Key.Menu || (e.key == Key.F10 && e.isShiftPressed)
                    if (canOpen && menuKey && e.type == KeyEventType.KeyDown) {
                        open()
                        true
                    } else {
                        false
                    }
                }
                .pointerInput(canOpen) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            if (canOpen && e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                                e.changes.forEach { it.consume() }
                                open()
                            }
                        }
                    }
                }
                .daftFocusRing(shape)
                .clip(shape)
                .background(colors.accentFill, shape)
                .combinedClickable(
                    role = Role.Button,
                    onLongClickLabel = if (canOpen) daftString("activityKind.holdHint") else null,
                    onLongClick = if (canOpen) open else null,
                    onClick = onStart,
                )
                .semantics {
                    contentDescription = label
                    stateDescription = kind
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(DaftIcons.PlayArrow, contentDescription = null, tint = colors.onAccentFill, modifier = Modifier.size(40.dp))
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(30.dp)
                .background(colors.bg, CircleShape)
                .padding(3.dp)
                .background(if (state.liveBeaconActive) colors.dangerFill else colors.surface3, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                activityIcon(state.activityKind),
                contentDescription = null,
                tint = if (state.liveBeaconActive) colors.onDanger else colors.ink,
                modifier = Modifier.size(16.dp),
            )
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { onMenuOpen(false) },
            modifier = Modifier.dismissOnEscape { onMenuOpen(false) },
            shape = RoundedCornerShape(DaftThemeTokens.radii.card),
            containerColor = colors.surface2,
        ) {
            StartMenuContent(state, kinds = !paused, onIntent = onIntent, onOpenPrivacy = onOpenPrivacy, onClose = { onMenuOpen(false) })
        }
    }
}

/** The scalloped shape of the ride's main button; nothing else on the page has it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun heroShape(): Shape = MaterialShapes.Cookie9Sided.toShape()

/** What the hold menu offers: the four activity types (before a ride), then the circles to share live with. */
@Composable
internal fun StartMenuContent(
    state: RideUiState,
    kinds: Boolean,
    onIntent: (RideIntent) -> Unit,
    onOpenPrivacy: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    if (kinds) {
        for (kind in LocalSportsChoice.current.kinds(state.activityKind)) {
            val selected = kind == state.activityKind
            DropdownMenuItem(
                text = { Text(activityLabel(kind), color = colors.ink, fontWeight = if (selected) FontWeight.Bold else null) },
                leadingIcon = { Icon(activityIcon(kind), contentDescription = null, tint = colors.ink, modifier = Modifier.size(20.dp)) },
                trailingIcon = if (selected) {
                    { Icon(DaftIcons.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp)) }
                } else {
                    null
                },
                onClick = {
                    onClose()
                    onIntent(RideIntent.SetActivityKind(kind))
                },
            )
        }
        HorizontalDivider(color = colors.line)
    }
    MenuNote(
        if (state.liveBeaconActive) beaconPill(state) else daftString("beacon.toggle"),
        heading = true,
    )
    if (state.liveBeaconActive) {
        DropdownMenuItem(
            text = { Text(daftString("beacon.stop"), color = colors.danger) },
            leadingIcon = { Icon(DaftIcons.Sensors, contentDescription = null, tint = colors.danger, modifier = Modifier.size(20.dp)) },
            onClick = {
                onClose()
                onIntent(RideIntent.SetLiveBeacon(false))
            },
        )
        return
    }
    if (state.beaconCircles.isEmpty()) {
        MenuNote(daftString("beacon.noCircle"))
        return
    }
    for (circle in state.beaconCircles) {
        DropdownMenuItem(
            text = { Text(circle.name, color = colors.ink) },
            leadingIcon = { Icon(DaftIcons.Sensors, contentDescription = null, tint = colors.ink, modifier = Modifier.size(20.dp)) },
            onClick = {
                onClose()
                onIntent(RideIntent.SetLiveBeacon(true, circle.id))
            },
        )
    }
    if (!state.hasPrivateArea) {
        if (onOpenPrivacy != null) {
            DropdownMenuItem(
                text = { MenuNote(daftString("beacon.noZone"), padded = false) },
                onClick = {
                    onClose()
                    onOpenPrivacy()
                },
            )
        } else {
            MenuNote(daftString("beacon.noZone"))
        }
    }
}

@Composable
private fun MenuNote(text: String, heading: Boolean = false, padded: Boolean = true) {
    Text(
        text = text,
        style = if (heading) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
        color = DaftThemeTokens.colors.muted,
        modifier = Modifier
            .widthIn(max = 260.dp)
            .then(if (padded) Modifier.padding(horizontal = 12.dp, vertical = 8.dp) else Modifier),
    )
}

/** "Live with {circle}". */
@Composable
internal fun beaconPill(state: RideUiState): String =
    daftString("beacon.pill", mapOf("circle" to state.beaconCircleName.orEmpty()))

@Composable
internal fun activityLabel(kind: ActivityKind): String = daftString("activityKind.${kind.wireName}")

internal fun activityIcon(kind: ActivityKind): ImageVector = when (kind) {
    ActivityKind.RIDE_INDOOR -> DaftIcons.Trainer
    ActivityKind.RIDE_OUTDOOR -> DaftIcons.DirectionsBike
    ActivityKind.RUN_INDOOR -> DaftIcons.Treadmill
    ActivityKind.RUN_OUTDOOR -> DaftIcons.DirectionsRun
}
