package fit.daft.ui.designsystem

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp

/**
 * The visible keyboard-focus ring: a [DaftSizeTokens.focus]-wide line in [DaftColorTokens.focusRing]
 * around the control while it (or a child) holds focus. Put it before the control's
 * `clickable`/`selectable`/`toggleable` so it sees that target's focus.
 */
fun Modifier.daftFocusRing(shape: Shape = RoundedCornerShape(8.dp)): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val colors = DaftThemeTokens.colors
    val width = DaftThemeTokens.sizes.focus
    this
        .onFocusChanged { focused = it.hasFocus }
        .then(if (focused) Modifier.border(width, colors.focusRing, shape) else Modifier)
}

/**
 * Esc closes an open menu, dropdown or popover (desktop keyboards). The menu takes focus when it
 * opens, so the key reaches it even when it was opened with a mouse click.
 */
fun Modifier.dismissOnEscape(onDismiss: () -> Unit): Modifier = composed {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    this.onPreviewKeyEvent { e ->
        if (e.key == Key.Escape && e.type == KeyEventType.KeyDown) {
            onDismiss()
            true
        } else {
            false
        }
    }.focusRequester(focus).focusable()
}
