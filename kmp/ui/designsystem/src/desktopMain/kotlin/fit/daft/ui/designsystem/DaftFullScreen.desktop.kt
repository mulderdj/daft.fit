package fit.daft.ui.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.DialogProperties

internal actual fun fullScreenProperties(): DialogProperties = DialogProperties(usePlatformDefaultWidth = false)

@Composable
internal actual fun FullScreenBars(darkIcons: Boolean) = Unit
