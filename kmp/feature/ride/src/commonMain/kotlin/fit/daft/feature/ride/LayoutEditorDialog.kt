package fit.daft.feature.ride

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Interactive flat-shade layout editor allowing riders to add, remove, reorder,
 * resize, and reset tiles independently for `COMPACT`, `MEDIUM`, and `EXPANDED`.
 */
@Composable
fun LayoutEditorDialog(
    screen: RideScreenConfig,
    sizeClass: DaftWindowSizeClass,
    onAddTile: (tileId: String) -> Unit,
    onRemoveTile: (tileId: String) -> Unit,
    onMoveTile: (fromIndex: Int, toIndex: Int) -> Unit,
    onCycleTileSize: (tileId: String, nextSize: RideTileSize) -> Unit,
    onResetDefault: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val activeIds = screen.tiles.map { it.id }.toSet()
    val available = RideTileCatalog.TILES.filterNot { it.id in activeIds }

    DaftDialog(
        title = daftString("kmp.layout.title", mapOf("name" to screen.name, "size" to sizeClass.name.lowercase())),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("ride.done"),
        onConfirm = onDismiss,
        dismissLabel = daftString("ride.reset"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing.s2),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DaftSectionHeader(
                    title = daftString("kmp.layout.activeTiles", mapOf("n" to "${screen.tiles.size}")),
                    modifier = Modifier.weight(1f),
                )
                DaftPillToggle(
                    label = daftString("kmp.ride.resetDefault"),
                    selected = false,
                    onClick = onResetDefault,
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(spacing.s1),
            ) {
                itemsIndexed(screen.tiles, key = { _, item -> item.id }) { index, placement ->
                    EditorTileRow(
                        placement = placement,
                        canMoveUp = index > 0,
                        canMoveDown = index < screen.tiles.lastIndex,
                        onMoveUp = { onMoveTile(index, index - 1) },
                        onMoveDown = { onMoveTile(index, index + 1) },
                        onSetSize = { size -> onCycleTileSize(placement.id, size) },
                        onRemove = { onRemoveTile(placement.id) },
                    )
                }
            }

            if (available.isNotEmpty()) {
                Spacer(Modifier.height(spacing.s1))
                DaftSectionHeader(title = daftString("kmp.ride.addTile"))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp),
                    verticalArrangement = Arrangement.spacedBy(spacing.s1),
                ) {
                    itemsIndexed(available, key = { _, item -> item.id }) { _, def ->
                        val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shape)
                                .background(colors.surface2, shape)
                                .border(1.dp, colors.line, shape)
                                .clickable { onAddTile(def.id) }
                                .padding(horizontal = spacing.s3, vertical = spacing.s2),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = def.fallbackLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = DaftIcons.Add,
                                contentDescription = daftString("kmp.layout.addTile", mapOf("name" to def.fallbackLabel)),
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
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
                text = def?.fallbackLabel ?: placement.id,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SmallIconButton(DaftIcons.SkipPrevious, daftString("kmp.layout.moveUp"), canMoveUp, onClick = onMoveUp)
            SmallIconButton(DaftIcons.ChevronRight, daftString("kmp.layout.moveDown"), canMoveDown, onClick = onMoveDown)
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
