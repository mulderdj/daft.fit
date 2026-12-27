package fit.daft.ui.designsystem

import androidx.compose.ui.Modifier

/** A drag that starts here is the app's, also at the side of the phone where it would mean Back. */
expect fun Modifier.daftKeepsEdgeDrags(): Modifier
