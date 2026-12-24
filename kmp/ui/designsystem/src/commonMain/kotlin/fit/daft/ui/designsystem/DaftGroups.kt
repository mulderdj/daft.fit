package fit.daft.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.icons.DaftIcons

/** The gap between the rows of one group. */
val DaftGroupGap: Dp = 2.dp

/** Row [index] of [count] in a group: round where the group ends, nearly square where rows meet. */
@Composable
fun daftGroupShape(index: Int, count: Int): Shape {
    val outer = DaftThemeTokens.radii.card
    val inner = 4.dp
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** A row that opens a page: icon in a circle, name, what is behind it. */
@Composable
fun DaftGroupRow(
    title: String,
    hint: String,
    icon: ImageVector,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = daftGroupShape(index, count)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clip(shape)
            .background(colors.surface)
            .daftFocusRing(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DaftIconBadge(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.ink)
            if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(DaftIcons.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
    }
}

/** An icon in a filled circle, in the accent tone unless [tone] says otherwise. */
@Composable
fun DaftIconBadge(icon: ImageVector, tone: DaftTone? = null, contentDescription: String? = null) {
    val fill = tone ?: DaftThemeTokens.colors.let { it.tone(it.accent) }
    Box(Modifier.size(40.dp).background(fill.container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = contentDescription, tint = fill.content, modifier = Modifier.size(20.dp))
    }
}

/** A day as a small calendar leaf: "Mon" over "21". [today] fills it with the accent. */
@Composable
fun DaftDateBadge(top: String, bottom: String, today: Boolean = false, tone: DaftTone? = null, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    val fill = tone ?: if (today) DaftTone(colors.accentFill, colors.onAccentFill) else DaftTone(colors.surface2, colors.ink)
    Column(
        modifier.widthIn(min = 44.dp).background(fill.container, RoundedCornerShape(12.dp)).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(top, style = MaterialTheme.typography.labelSmall, color = fill.content, maxLines = 1)
        Text(bottom, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont).copy(fontSize = DaftNumericStyles.DATE, lineHeight = DaftNumericStyles.DATE), color = fill.content, maxLines = 1)
    }
}

/** The name of a group of cards or rows on the page. */
@Composable
fun DaftGroupTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = DaftThemeTokens.colors.ink, modifier = modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp))
}
