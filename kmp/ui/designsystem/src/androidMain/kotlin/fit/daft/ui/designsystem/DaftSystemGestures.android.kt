package fit.daft.ui.designsystem

import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.Modifier

actual fun Modifier.daftKeepsEdgeDrags(): Modifier = systemGestureExclusion()
