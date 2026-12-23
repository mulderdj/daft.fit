package fit.daft.feature.ride

import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.feature.ride.layout.RideLayoutStore
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.feature.ride.layout.RideScreenConfig
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.feature.ride.layout.RideTileSize
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons

/** What Edit layout does to the screens of one window size, for a ride or a run. */
class RideLayoutActions(private val store: RideLayoutStore, private val sizeClass: DaftWindowSizeClass, private val run: Boolean) {
    fun addTile(screenId: String, tileId: String) { store.addTile(sizeClass, screenId, tileId, run) }
    fun removeTile(screenId: String, tileId: String) { store.removeTile(sizeClass, screenId, tileId, run) }
    fun moveTile(screenId: String, from: Int, to: Int) { store.moveTile(sizeClass, screenId, from, to, run) }
    fun resizeTile(screenId: String, tileId: String, size: RideTileSize) { store.resizeTile(sizeClass, screenId, tileId, size, run = run) }
    fun moveTileTo(screenId: String, tileId: String, target: String): Boolean = store.moveTileToScreen(sizeClass, screenId, tileId, target, run)
    fun addScreen(): Boolean = store.addScreen(sizeClass, run = run) != null
    fun removeScreen(screenId: String) { store.removeScreen(sizeClass, screenId, run) }
    fun renameScreen(screenId: String, name: String) { store.renameScreen(sizeClass, screenId, name, run) }
    fun moveScreen(screenId: String, by: Int): Boolean = store.moveScreen(sizeClass, screenId, by, run)
    fun reset() { store.reset(sizeClass, run) }
}

/**
 * Edit layout: the screens (add, rename, move, remove) and the tiles of the screen in view (add,
 * remove, reorder, resize, move to another screen). Every change shows on the page at once.
 */
@Composable
internal fun LayoutEditorDialog(
    screens: List<RideScreenConfig>,
    index: Int,
    sizeClass: DaftWindowSizeClass,
    actions: RideLayoutActions,
    onSelectScreen: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val screen = screens[index]
    val names = screens.mapIndexed { i, s -> screenLabel(s, i) }
    val activeIds = screen.tiles.map { it.id }.toSet()
    var confirmRemove by remember { mutableStateOf(false) }
    val sizeName = daftString(
        when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> "training.classPhone"
            DaftWindowSizeClass.MEDIUM -> "training.classLandscape"
            DaftWindowSizeClass.EXPANDED -> "training.classLarge"
        },
    )

    DaftDialog(
        title = daftString("kmp.layout.title", mapOf("name" to names[index], "size" to sizeName)),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("ride.done"),
        onConfirm = onDismiss,
        leadingAction = {
            TextButton(onClick = actions::reset) { Text(daftString("kmp.ride.resetDefault"), color = colors.ink) }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DaftChipSelect(
                    options = screens.indices.toList(),
                    selected = index,
                    onSelect = onSelectScreen,
                    labelOf = { names[it] },
                    contentDescription = daftString("ride.screens"),
                    modifier = Modifier.weight(1f),
                )
                SmallIconButton(DaftIcons.ChevronLeft, daftString("ride.screenLeft"), index > 0) {
                    if (actions.moveScreen(screen.id, -1)) onSelectScreen(index - 1)
                }
                SmallIconButton(DaftIcons.ChevronRight, daftString("ride.screenRight"), index < screens.lastIndex) {
                    if (actions.moveScreen(screen.id, 1)) onSelectScreen(index + 1)
                }
                SmallIconButton(DaftIcons.Add, daftString("ride.addScreen"), screens.size < RideTileCatalog.MAX_SCREENS) {
                    if (actions.addScreen()) onSelectScreen(screens.size)
                }
                SmallIconButton(DaftIcons.Delete, daftString("ride.removeScreen"), screens.size > 1, tintDanger = true) { confirmRemove = true }
            }
            // Its own text while typing: the saved name is trimmed.
            var name by remember(screen.id) { mutableStateOf(names[index]) }
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it.take(24)
                    actions.renameScreen(screen.id, name)
                },
                label = { Text(daftString("ride.screen")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            DaftSectionHeader(title = daftString("kmp.layout.activeTiles", mapOf("n" to "${screen.tiles.size}")))
            if (screen.tiles.isEmpty()) {
                Text(daftString("ride.emptyEditing"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            screen.tiles.forEachIndexed { i, placement ->
                key(placement.id) {
                    EditorTileRow(
                        placement = placement,
                        canMoveUp = i > 0,
                        canMoveDown = i < screen.tiles.lastIndex,
                        onMoveUp = { actions.moveTile(screen.id, i, i - 1) },
                        onMoveDown = { actions.moveTile(screen.id, i, i + 1) },
                        onSetSize = { size -> actions.resizeTile(screen.id, placement.id, size) },
                        onRemove = { actions.removeTile(screen.id, placement.id) },
                        otherScreens = screens.mapIndexedNotNull { k, s ->
                            if (k == index || s.tiles.any { it.id == placement.id }) null else names[k] to { actions.moveTileTo(screen.id, placement.id, s.id); Unit }
                        },
                    )
                }
            }

            for (category in RideTileCatalog.CATEGORIES) {
                val available = RideTileCatalog.TILES.filter { it.category == category && it.id !in activeIds }
                if (available.isEmpty()) continue
                var open by remember(category) { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = !open },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DaftSectionHeader(title = "${daftString("ride.addTile")} · ${daftString("tile.cat.$category")}", modifier = Modifier.weight(1f))
                    Icon(if (open) DaftIcons.KeyboardArrowDown else DaftIcons.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
                }
                if (open) for (def in available) {
                    val label = daftString(def.labelKey)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { actions.addTile(screen.id, def.id) }
                            .padding(horizontal = spacing.s2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (def.labelKey == "tile.${def.id}.name") {
                                Text(daftString("tile.${def.id}.desc"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                            }
                        }
                        Icon(DaftIcons.Add, contentDescription = daftString("kmp.layout.addTile", mapOf("name" to label)), tint = colors.accent, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
    if (confirmRemove) {
        DaftDialog(
            title = daftString("ride.removeScreenTitle", mapOf("name" to names[index])),
            onDismissRequest = { confirmRemove = false },
            confirmLabel = daftString("ride.removeScreen"),
            onConfirm = {
                confirmRemove = false
                actions.removeScreen(screen.id)
                if (index > 0) onSelectScreen(index - 1)
            },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) {
            Text(daftString("ride.removeScreenMsg", mapOf("name" to names[index])), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
    }
}

@Composable
private fun EditorTileRow(
    placement: RideTilePlacement,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onSetSize: (RideTileSize) -> Unit,
    onRemove: () -> Unit,
    /** Screens without this tile, by name, and the move there. */
    otherScreens: List<Pair<String, () -> Unit>>,
) {
    val colors = DaftThemeTokens.colors
    val def = RideTileCatalog.find(placement.id)
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val sizes = def?.sizes.orEmpty()
    val current = RideTileSize.fromWire(placement.size) ?: def?.defaultSize
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface2, shape)
            .border(1.dp, colors.line, shape)
            .padding(start = DaftThemeTokens.spacing.s2, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = def?.let { daftString(it.labelKey) } ?: placement.id,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SmallIconButton(DaftIcons.SkipPrevious, daftString("kmp.layout.moveUp"), canMoveUp, onClick = onMoveUp)
            SmallIconButton(DaftIcons.ChevronRight, daftString("kmp.layout.moveDown"), canMoveDown, onClick = onMoveDown)
            if (otherScreens.isNotEmpty()) {
                DaftOverflowMenu(
                    contentDescription = daftString("layout.moveToScreen"),
                    items = otherScreens.map { (name, move) -> DaftMenuItem(label = "→ $name", onClick = move) },
                )
            }
            SmallIconButton(DaftIcons.Delete, daftString("kmp.layout.remove"), true, tintDanger = true, onClick = onRemove)
        }
        // S / M / L instead of a cycle button: every size the tile allows, one tap each.
        if (sizes.size > 1 && current != null) {
            val labels = mapOf(RideTileSize.SMALL to "S", RideTileSize.WIDE to "M", RideTileSize.LARGE to "L")
            DaftSegmentedControl(
                options = sizes,
                selected = current,
                onSelect = onSetSize,
                labelOf = { labels.getValue(it) },
                modifier = Modifier.padding(end = DaftThemeTokens.spacing.s2).width(180.dp),
            )
        }
    }
}

@Composable
private fun SmallIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    tintDanger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val tint = when {
        !enabled -> colors.muted.copy(alpha = 0.35f)
        tintDanger -> colors.danger
        else -> colors.ink
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .daftFocusRing(RoundedCornerShape(DaftThemeTokens.radii.small))
            .clip(RoundedCornerShape(DaftThemeTokens.radii.small))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
    }
}
