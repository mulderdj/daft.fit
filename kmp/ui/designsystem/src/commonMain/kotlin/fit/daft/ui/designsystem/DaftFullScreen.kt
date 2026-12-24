package fit.daft.ui.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Over the whole window, behind the system bars too: [content] keeps its controls clear of them itself. */
@Composable
fun DaftFullScreen(onClose: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = fullScreenProperties()) {
        FullScreenBars(darkIcons = DaftThemeTokens.colors.bg.luminance() > 0.5f)
        content()
    }
}

internal expect fun fullScreenProperties(): DialogProperties

/** The system bars' icons on a full-screen page: a dialog has its own window, which doesn't take the app's. */
@Composable
internal expect fun FullScreenBars(darkIcons: Boolean)
