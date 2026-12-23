package fit.daft.app.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.ride.RideUiState
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftShortcuts
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftShortcuts
import fit.daft.ui.designsystem.i18n.daftString

private val PAGE_KEYS = mapOf(
    Key.One to DaftTabs.RIDE, Key.Two to DaftTabs.FEED, Key.Three to DaftTabs.PLAN, Key.Four to DaftTabs.PROGRESS, Key.Five to DaftTabs.YOU,
)

/**
 * Holds the keyboard while no field, button or dialog does, so the shortcuts of [onKey] (and of any
 * `OnShortcut` on the page) work wherever the rider is. Keys a control uses itself never get here, and
 * plain keys are left alone while a text field is being typed in.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ShortcutRoot(modifier: Modifier, onKey: (KeyEvent, typing: Boolean) -> Boolean, content: @Composable BoxScope.() -> Unit) {
    val shortcuts = remember { DaftShortcuts() }
    val focus = remember { FocusRequester() }
    var fields by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (!focused) runCatching { focus.requestFocus() } }
    Box(
        modifier
            .onFocusChanged { focused = it.hasFocus }
            .onKeyEvent { e -> e.type == KeyEventType.KeyDown && (fields == 0 && shortcuts.handle(e) || onKey(e, fields > 0)) }
            .focusRequester(focus)
            .focusTarget(),
    ) {
        InterceptPlatformTextInput(
            interceptor = { request, next ->
                fields++
                try {
                    next.startInputMethod(request)
                } finally {
                    fields--
                }
            },
        ) {
            CompositionLocalProvider(LocalDaftShortcuts provides shortcuts) { content() }
        }
    }
}

/** The page a shortcut opens: Alt+1–5 (Ctrl+1–5 on the computer), Ctrl+comma for Settings. */
internal fun pageForKey(e: KeyEvent, desktop: Boolean): String? {
    if (e.isShiftPressed) return null
    val ctrl = e.isCtrlPressed || e.isMetaPressed
    return when {
        e.isAltPressed && !ctrl -> PAGE_KEYS[e.key]
        ctrl && !e.isAltPressed && e.key == Key.Comma -> DaftTabs.SETTINGS
        ctrl && !e.isAltPressed && desktop -> PAGE_KEYS[e.key]
        else -> null
    }
}

internal fun isHelpKey(e: KeyEvent): Boolean =
    !e.isCtrlPressed && !e.isMetaPressed && !e.isAltPressed && (e.utf16CodePoint == '?'.code || (e.key == Key.Slash && e.isShiftPressed))

/** What a key does on the Ride page, and the message that says so. Null: nothing. */
internal data class RideKey(val intent: RideIntent, val messageKey: String? = null)

internal fun rideKey(e: KeyEvent, ride: RideUiState, screens: Int): RideKey? {
    if (e.isCtrlPressed || e.isShiftPressed || e.isAltPressed || e.isMetaPressed) return null
    fun mode(mode: ControlMode, message: String) = if (ride.trainerModeLocked) null else RideKey(RideIntent.SetControlMode(mode), message)
    fun step(dir: Int) = RideKey(
        when (ride.controlMode) {
            ControlMode.ERG -> RideIntent.AdjustPowerTarget(5 * dir)
            ControlMode.RESISTANCE -> RideIntent.SetResistanceTarget(ride.resistanceTarget + 5.0 * dir)
            else -> RideIntent.SetSlopeTarget(ride.slopeTarget + 0.5 * dir)
        },
    )
    fun screen(by: Int) = (ride.selectedScreenIndex + by).takeIf { it in 0 until screens }?.let { RideKey(RideIntent.SelectScreen(it)) }
    return when (e.key) {
        Key.Spacebar -> RideKey(
            when (ride.watchStatus) {
                TimerStatus.STARTED -> RideIntent.Pause
                TimerStatus.PAUSED -> RideIntent.Resume
                else -> RideIntent.Start
            },
        )
        Key.DirectionUp -> step(1)
        Key.DirectionDown -> step(-1)
        Key.DirectionLeft -> screen(-1)
        Key.DirectionRight -> screen(1)
        Key.E -> mode(ControlMode.ERG, "kb.erg")
        Key.R -> mode(ControlMode.RESISTANCE, "kb.resistance")
        Key.S -> mode(ControlMode.SIM, "kb.slope")
        Key.L -> if (ride.watchStatus == TimerStatus.STARTED) RideKey(RideIntent.Lap) else null
        else -> null
    }
}

/** "?": every shortcut and what it does. */
@Composable
internal fun ShortcutsDialog(desktop: Boolean, onClose: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val tabs = listOf("nav.ride", "nav.feed", "nav.plan", "nav.progress", "nav.you").map { daftString(it) }.joinToString(" / ")
    val rows = listOfNotNull(
        daftString("kb.keySpace") to daftString("kb.startPause"),
        "↑ / ↓" to daftString("kb.target"),
        "← / →" to daftString("kb.screens"),
        "E" to daftString("kb.erg"),
        "R" to daftString("kb.resistance"),
        "S" to daftString("kb.slopeSim"),
        "L" to daftString("kb.lap"),
        "Ctrl+," to daftString("kb.settings"),
        "Ctrl+S" to daftString("kb.save"),
        "Alt+1–5" to daftString("kb.tabs", mapOf("tabs" to tabs)),
        if (desktop) "Ctrl+1–5" to daftString("kb.desktop") else null,
        "?" to daftString("kb.help"),
        daftString("kb.keyEsc") to daftString("kb.esc"),
    )
    DaftDialog(title = daftString("kb.title"), onDismissRequest = onClose, dismissLabel = daftString("common.close")) {
        rows.forEach { (keys, does) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
                Text(keys, Modifier.width(80.dp), style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
                Text(does, style = MaterialTheme.typography.bodyMedium, color = colors.muted)
            }
        }
        Text(daftString("kb.note"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
    }
}
