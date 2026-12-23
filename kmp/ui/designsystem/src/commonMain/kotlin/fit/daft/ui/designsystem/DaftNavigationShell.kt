package fit.daft.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Adaptive window size classes matching Material 3 breakpoints. */
enum class DaftWindowSizeClass {
    COMPACT,
    MEDIUM,
    EXPANDED;

    companion object {
        fun fromWidth(width: Dp): DaftWindowSizeClass = when {
            width < 600.dp -> COMPACT
            width < 840.dp -> MEDIUM
            else -> EXPANDED
        }
    }
}

data class DaftNavDestination(
    val id: String,
    val label: String,
    val icon: ImageVector,
)

/**
 * Adaptive navigation shell:
 * - `COMPACT` (`< 600 dp`, phone portrait): flat bottom bar.
 * - `MEDIUM` (`600..839 dp`, phone landscape / handlebar / tablet): narrow icon rail.
 * - `EXPANDED` (`>= 840 dp`, desktop): labelled side rail.
 *
 * [pinnedBottom] destinations sit at the bottom of the rail (Settings, as in the Capacitor app); they
 * are not in the phone bottom bar, where they are reached from the page itself.
 */
@Composable
fun DaftNavigationShell(
    destinations: List<DaftNavDestination>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    forcedSizeClass: DaftWindowSizeClass? = null,
    headerContent: (@Composable () -> Unit)? = null,
    pinnedBottom: List<DaftNavDestination> = emptyList(),
    /** Full screen: the page alone, without the bar or rail. */
    hideNavigation: Boolean = false,
    /** Between the page and the bottom edge or bar. */
    belowContent: @Composable () -> Unit = {},
    content: @Composable (DaftWindowSizeClass) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    BoxWithConstraints(modifier = modifier.fillMaxSize().background(colors.bg)) {
        val sizeClass = forcedSizeClass ?: DaftWindowSizeClass.fromWidth(maxWidth)
        when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        content(sizeClass)
                    }
                    belowContent()
                    if (!hideNavigation) CompactBottomBar(
                        destinations = destinations,
                        selectedId = selectedId,
                        onSelect = onSelect,
                    )
                }
            }

            DaftWindowSizeClass.MEDIUM -> {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (!hideNavigation) NavigationRail(
                        destinations = destinations,
                        selectedId = selectedId,
                        onSelect = onSelect,
                        expanded = false,
                        headerContent = headerContent,
                        pinnedBottom = pinnedBottom,
                    )
                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content(sizeClass) }
                        belowContent()
                    }
                }
            }

            DaftWindowSizeClass.EXPANDED -> {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (!hideNavigation) NavigationRail(
                        destinations = destinations,
                        selectedId = selectedId,
                        onSelect = onSelect,
                        expanded = true,
                        headerContent = headerContent,
                        pinnedBottom = pinnedBottom,
                    )
                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content(sizeClass) }
                        belowContent()
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactBottomBar(
    destinations: List<DaftNavDestination>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    Column(modifier = Modifier.fillMaxWidth().background(colors.surface)) {
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(colors.line))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEach { dest ->
                val selected = dest.id == selectedId
                val fg = if (selected) colors.accent else colors.muted
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable { onSelect(dest.id) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .width(28.dp)
                                .height(2.dp)
                                .background(colors.accent),
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Icon(
                        imageVector = dest.icon,
                        contentDescription = dest.label,
                        tint = fg,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = dest.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun NavigationRail(
    destinations: List<DaftNavDestination>,
    selectedId: String,
    onSelect: (String) -> Unit,
    expanded: Boolean,
    headerContent: (@Composable () -> Unit)?,
    pinnedBottom: List<DaftNavDestination>,
) {
    val colors = DaftThemeTokens.colors
    val railWidth = if (expanded) 208.dp else 72.dp
    Row(modifier = Modifier.fillMaxHeight().background(colors.surface)) {
        Column(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
                .padding(vertical = 12.dp, horizontal = if (expanded) 10.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (headerContent != null) {
                Box(modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                    headerContent()
                }
            }
            destinations.forEach { dest -> RailItem(dest, dest.id == selectedId, expanded, onSelect) }
            if (pinnedBottom.isNotEmpty()) {
                Spacer(Modifier.weight(1f))
                pinnedBottom.forEach { dest -> RailItem(dest, dest.id == selectedId, expanded, onSelect) }
            }
        }
        Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(colors.line))
    }
}

@Composable
private fun RailItem(dest: DaftNavDestination, selected: Boolean, expanded: Boolean, onSelect: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val bg = if (selected) colors.band else Color.Transparent
    val fg = if (selected) colors.accent else colors.muted
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .background(bg, shape)
            .then(if (selected) Modifier.border(1.dp, colors.accent.copy(alpha = 0.5f), shape) else Modifier)
            .clickable { onSelect(dest.id) }
            .padding(horizontal = if (expanded) 12.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
    ) {
        Icon(
            imageVector = dest.icon,
            contentDescription = dest.label,
            tint = fg,
            modifier = Modifier.size(22.dp),
        )
        if (expanded) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = dest.label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.ink else colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
