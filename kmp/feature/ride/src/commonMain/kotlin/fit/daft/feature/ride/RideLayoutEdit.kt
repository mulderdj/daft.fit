package fit.daft.feature.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.feature.ride.layout.RideLayoutStore
import fit.daft.feature.ride.layout.RideScreenConfig
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.tiles.GridTile
import fit.daft.ui.designsystem.tiles.TileChips
import fit.daft.ui.designsystem.tiles.TileEditButtons
import fit.daft.ui.designsystem.tiles.TileEditor
import fit.daft.ui.designsystem.tiles.TileGrid
import fit.daft.ui.designsystem.tiles.TileLimits
import fit.daft.ui.designsystem.tiles.TileOffer

/** What Edit layout does to the screens of one window size, for a ride or a run. */
class RideLayoutActions(private val store: RideLayoutStore, private val sizeClass: DaftWindowSizeClass, private val run: Boolean) {
    fun save(screens: List<RideScreenConfig>) { store.save(sizeClass, screens, run) }
    fun addScreen(): Boolean = store.addScreen(sizeClass, run = run) != null
    fun removeScreen(screenId: String) { store.removeScreen(sizeClass, screenId, run) }
    fun renameScreen(screenId: String, name: String) { store.renameScreen(sizeClass, screenId, name, run) }
    fun moveScreen(screenId: String, by: Int): Boolean = store.moveScreen(sizeClass, screenId, by, run)
    fun reset() { store.reset(sizeClass, run) }
}

internal fun rideTileEditor(sizeClass: DaftWindowSizeClass) = TileEditor(
    grid = TileGrid(RideTileCatalog.GRID_COLS),
    limits = { id -> RideTileCatalog.boundsFor(id, sizeClass).let { TileLimits(it.minW, it.maxW, it.minH, it.maxH) } },
    newTile = { id -> RideTilePlacement(id, RideTileCatalog.find(id)?.defaultSize?.wireName.orEmpty()).onGrid(sizeClass) },
)

internal fun RideTilePlacement.onGrid(sizeClass: DaftWindowSizeClass) =
    GridTile(id, RideTileCatalog.effectiveCols(this, sizeClass), RideTileCatalog.effectiveRows(this, sizeClass))

internal fun GridTile.placement() =
    RideTilePlacement(id, RideTileCatalog.find(id)?.defaultSize?.wireName.orEmpty(), w, h)

/** [screens] with the tiles of [pages]. */
internal fun withTiles(screens: List<RideScreenConfig>, pages: List<List<GridTile>>) =
    screens.mapIndexed { i, s -> pages.getOrNull(i)?.let { p -> s.copy(tiles = p.map(GridTile::placement)) } ?: s }

internal val RIDE_TILE_OFFERS = RideTileCatalog.TILES.map {
    TileOffer(it.id, "tile.cat.${it.category}", wide = it.minW > RideTileCatalog.GRID_COLS / 3, height = if (it.minH > 1) 140.dp else 82.dp, named = it.isVisual)
}

@Composable
internal fun rideTileName(id: String): String = RideTileCatalog.find(id)?.let { daftString(it.labelKey) } ?: id

/** The header while editing: Add, Undo and Done, and the names of the screens. A tap on the open one's name changes it. */
@Composable
internal fun RideEditHeader(
    editor: TileEditor,
    screens: List<RideScreenConfig>,
    index: Int,
    actions: RideLayoutActions,
    /** Everything on one line. */
    oneLine: Boolean,
    onSelectScreen: (Int) -> Unit,
) {
    var changing by remember { mutableStateOf(false) }
    val names: @Composable (Modifier) -> Unit = { m ->
        TileChips(
            options = screens.indices.toList(),
            selected = index,
            onSelect = { if (it == index) changing = true else onSelectScreen(it) },
            labelOf = { screenLabel(screens[it], it) },
            modifier = m,
            selectedIcon = DaftIcons.Edit,
        ) {
            if (screens.size < RideTileCatalog.MAX_SCREENS) IconButton(onClick = {
                editor.change { actions.addScreen() }
                onSelectScreen(screens.size)
            }) { Icon(DaftIcons.Add, daftString("ride.addScreen"), tint = DaftThemeTokens.colors.ink) }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (oneLine) names(Modifier.weight(1f))
            else Text(daftString("layout.editLayout"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = DaftThemeTokens.colors.ink, maxLines = 1)
            TileEditButtons(editor)
        }
        if (!oneLine) names(Modifier)
    }
    if (changing) ScreenDialog(editor, screens, index, actions, onSelectScreen) { changing = false }
}

/** The name and the place of a screen, and its removal. */
@Composable
private fun ScreenDialog(
    editor: TileEditor,
    screens: List<RideScreenConfig>,
    index: Int,
    actions: RideLayoutActions,
    onSelectScreen: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val screen = screens.getOrNull(index) ?: return
    val shown = screenLabel(screen, index)
    var name by remember(screen.id) { mutableStateOf(shown) }
    fun rename() {
        if (name.trim() != shown) editor.change { actions.renameScreen(screen.id, name) }
    }
    fun move(by: Int) {
        editor.change { actions.moveScreen(screen.id, by) }
        onSelectScreen(index + by)
    }
    DaftDialog(
        title = daftString("ride.screen"),
        onDismissRequest = onClose,
        confirmLabel = daftString("ride.done"),
        onConfirm = { rename(); onClose() },
        leadingAction = {
            if (screens.size > 1) TextButton(onClick = {
                onClose()
                editor.change { actions.removeScreen(screen.id) }
                if (index > 0) onSelectScreen(index - 1)
            }) { Text(daftString("ride.removeScreen"), color = colors.danger) }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(name, { name = it.take(24) }, Modifier.weight(1f), label = { Text(daftString("ride.screen")) }, singleLine = true)
            IconButton({ move(-1) }, enabled = index > 0) { Icon(DaftIcons.ChevronLeft, daftString("ride.screenLeft"), tint = if (index > 0) colors.ink else colors.muted) }
            IconButton({ move(1) }, enabled = index < screens.lastIndex) { Icon(DaftIcons.ChevronRight, daftString("ride.screenRight"), tint = if (index < screens.lastIndex) colors.ink else colors.muted) }
        }
    }
}
