package fit.daft.ui.designsystem

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The rider's photo pill: a square with their photo, or the first letter of their name. It sits at the top
 * left of every page (in the ride header on Ride) and opens You, as in the Capacitor app. The tile
 * is 32dp inside a 48dp touch box.
 */
@Composable
fun DaftPhotoPill(
    name: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    photo: ImageBitmap? = null,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .size(48.dp)
            .daftFocusRing(shape)
            .clickable(onClick = onClick)
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        DaftPhoto(name = name, photo = photo, size = size)
    }
}

/** A square rider photo, or the first letter of their name while there is none. */
@Composable
fun DaftPhoto(name: String, photo: ImageBitmap?, size: Dp, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(colors.surface2)
            .border(1.dp, colors.line, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (photo != null) {
            Image(photo, contentDescription = null, modifier = Modifier.size(size), contentScale = ContentScale.Crop)
        } else {
            Text(
                text = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                color = colors.ink,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.5f).sp,
            )
        }
    }
}
