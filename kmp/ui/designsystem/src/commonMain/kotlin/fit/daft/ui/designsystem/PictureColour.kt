package fit.daft.ui.designsystem

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.ktx.themeColorOrNull

/** The colour a picture is best remembered by (ARGB), or null for a grey one. */
fun ImageBitmap.memorableColour(): Long? = themeColorOrNull()?.toArgb()?.toLong()?.and(0xFFFFFFFFL)
