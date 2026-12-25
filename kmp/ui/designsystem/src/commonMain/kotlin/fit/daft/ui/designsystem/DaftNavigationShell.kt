package fit.daft.ui.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Keeps a page clear of the status bar and the gesture area. On a scrolling page it goes after the
 * scroll modifier, so that the content passes behind the bars. Insets the shell already used are left out.
 */
@Composable
fun Modifier.daftPageInsets(): Modifier = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))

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
    /** The filled icon of the page that is open. */
    val selectedIcon: ImageVector = icon,
)

/**
 * Adaptive navigation shell:
 * - `COMPACT` (`< 600 dp`, phone portrait): full-width bottom bar.
 * - `MEDIUM` (`600..839 dp`, phone landscape / handlebar / tablet): narrow rail, labels under the icons.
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
    /** A phone page with a bar of its own in the place of the tab bar (Edit layout). */
    hideBottomBar: Boolean = false,
    /** Between the page and the bottom edge or bar. */
    belowContent: @Composable () -> Unit = {},
    content: @Composable (DaftWindowSizeClass) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    BoxWithConstraints(modifier = modifier.fillMaxSize().background(colors.bg)) {
        val sizeClass = forcedSizeClass ?: DaftWindowSizeClass.fromWidth(maxWidth)
        // Beside the rail; the rail itself fills the start edge.
        val sides = WindowInsetsSides.End + WindowInsetsSides.Bottom.let { if (hideNavigation) it + WindowInsetsSides.Start else it }
        when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    // The bar (or its page, in full screen) deals with the bottom inset.
                    val noBar = hideNavigation || hideBottomBar
                    val below = if (noBar) Modifier else Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    Box(modifier = Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).then(below)) {
                        content(sizeClass)
                    }
                    belowContent()
                    if (!noBar) CompactBottomBar(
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
                    Column(modifier = Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(sides))) {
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
                    Column(modifier = Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(sides))) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) { content(sizeClass) }
                        belowContent()
                    }
                }
            }
        }
    }
}

/** Full-width bar: a pill in the accent tone sits behind the active icon, and the fill runs on behind the gesture area. */
@Composable
private fun CompactBottomBar(
    destinations: List<DaftNavDestination>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(DaftThemeTokens.colors.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .height(68.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        destinations.forEach { dest -> StackedItem(dest, dest.id == selectedId, onSelect, Modifier.weight(1f).fillMaxHeight()) }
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
    val item: @Composable (DaftNavDestination) -> Unit = { dest ->
        if (expanded) RailItem(dest, dest.id == selectedId, onSelect)
        else StackedItem(dest, dest.id == selectedId, onSelect, Modifier.fillMaxWidth().height(56.dp))
    }
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(DaftThemeTokens.colors.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .width(if (expanded) 208.dp else 80.dp)
            .padding(vertical = 12.dp, horizontal = if (expanded) 12.dp else 0.dp)
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (headerContent != null) {
            Box(modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                headerContent()
            }
        }
        destinations.forEach { item(it) }
        if (pinnedBottom.isNotEmpty()) {
            Spacer(Modifier.weight(1f))
            pinnedBottom.forEach { item(it) }
        }
    }
}

/** Icon in its pill, label under it: the bottom bar and the narrow rail. */
@Composable
private fun StackedItem(dest: DaftNavDestination, selected: Boolean, onSelect: (String) -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .daftFocusRing(RoundedCornerShape(DaftThemeTokens.radii.card))
            .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(dest.id) }),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(width = 64.dp, height = 32.dp), contentAlignment = Alignment.Center) {
            // The pill opens from the middle.
            val shown by animateFloatAsState(if (selected) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec())
            if (shown > 0f) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(shown.coerceAtMost(1f)).background(scheme.primaryContainer, CircleShape))
            }
            Icon(
                imageVector = if (selected) dest.selectedIcon else dest.icon,
                contentDescription = dest.label,
                tint = if (selected) scheme.onPrimaryContainer else colors.muted,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = dest.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else null,
            color = if (selected) colors.ink else colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RailItem(dest: DaftNavDestination, selected: Boolean, onSelect: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .daftFocusRing(CircleShape)
            .clip(CircleShape)
            .background(if (selected) scheme.primaryContainer else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(dest.id) })
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (selected) dest.selectedIcon else dest.icon,
            contentDescription = dest.label,
            tint = if (selected) scheme.onPrimaryContainer else colors.muted,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = dest.label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) scheme.onPrimaryContainer else colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
