package fit.daft.feature.training.progress

import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.Key
import fit.daft.ui.designsystem.OnShortcut
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Edit layout: the cards as small blocks in the places and widths they have on the page. Hold one and drag
 * it, or use its arrows; its size and Remove sit on it. Nothing is kept until Done.
 */
@Composable
internal fun ProgressLayoutEditor(
    start: List<CardPlacement>,
    sizeClass: DaftWindowSizeClass,
    cols: Int,
    sports: SportsChoice,
    onDone: (List<CardPlacement>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    var draft by remember { mutableStateOf(LayoutDraft(start)) }
    var adding by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    val names = ProgressCardDef.entries.associate { it.id to daftString(it.titleKey) }
    fun offered(c: CardPlacement) = ProgressCardDef.of(c.id)?.shows(ProgressTopic.ALL, sports) == true
    val shown = draft.now.filter { !it.hidden && offered(it) }
    val screen = daftString(when (sizeClass) {
        DaftWindowSizeClass.COMPACT -> "training.classPhone"
        DaftWindowSizeClass.MEDIUM -> "tl.classLandscape"
        DaftWindowSizeClass.EXPANDED -> "training.classLarge"
    })

    OnShortcut { e ->
        when {
            !e.isCtrlPressed && !e.isMetaPressed -> false
            e.key == Key.Y || (e.key == Key.Z && e.isShiftPressed) -> { draft = draft.redo(); true }
            e.key == Key.Z -> { draft = draft.undo(); true }
            else -> false
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DaftCard(accentStripeColor = colors.accent) {
            Text(daftString("ride.editingClass", mapOf("cls" to screen)), style = MaterialTheme.typography.titleSmall, color = colors.ink)
            Text(daftString("kmp.layout.progressHint"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            FlowRow {
                Action("training.addCard") { adding = true }
                Action("training.undo", draft.canUndo) { draft = draft.undo() }
                Action("training.redo", draft.canRedo) { draft = draft.redo() }
                Action("training.reset") { resetting = true }
                Action("common.cancel", onClick = onCancel)
                Action("training.done") { onDone(draft.now) }
            }
        }
        val places = remember { mutableStateMapOf<String, Rect>() }
        var dragged by remember { mutableStateOf<String?>(null) }
        var finger by remember { mutableStateOf(Offset.Zero) }
        val ids by rememberUpdatedState(shown.map { it.id })
        val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in ProgressLayoutStore.rows(shown, sizeClass, cols)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((card, w) in row) androidx.compose.runtime.key(card.id) {
                        val name = names.getValue(card.id)
                        Column(
                            Modifier.weight(w.toFloat())
                                .onGloballyPositioned { places[card.id] = it.boundsInRoot() }
                                .background(if (dragged == card.id) colors.surface2 else colors.surface, shape)
                                .border(if (dragged == card.id) 2.dp else 1.dp, if (dragged == card.id) colors.accent else colors.borderControl, shape)
                                .pointerInput(card.id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { dragged = card.id; finger = (places[card.id]?.topLeft ?: Offset.Zero) + it },
                                        onDragEnd = { dragged = null },
                                        onDragCancel = { dragged = null },
                                    ) { change, by ->
                                        change.consume()
                                        finger += by
                                        val over = ids.firstOrNull { it != card.id && places[it]?.contains(finger) == true }
                                        if (over != null) draft = draft.move(card.id, over)
                                    }
                                }
                                .padding(start = 12.dp, top = 8.dp),
                        ) {
                            Text(name, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
                                val sizes = ProgressLayoutStore.SIZES.associateWith { daftString("layout.size.$it") }
                                DaftChipSelect(ProgressLayoutStore.SIZES, card.size, { draft = draft.size(card.id, it) }, { sizes.getValue(it) },
                                    daftString("layout.sizeOf", mapOf("name" to name, "size" to sizes.getValue(card.size))))
                                Spacer(Modifier.weight(1f))
                                IconButton({ draft = draft.step(card.id, -1) }, enabled = card.id != shown.first().id) {
                                    Icon(DaftIcons.KeyboardArrowDown, "$name: ${daftString("kmp.layout.moveUp")}", Modifier.rotate(180f), tint = colors.ink)
                                }
                                IconButton({ draft = draft.step(card.id, 1) }, enabled = card.id != shown.last().id) {
                                    Icon(DaftIcons.KeyboardArrowDown, "$name: ${daftString("kmp.layout.moveDown")}", tint = colors.ink)
                                }
                                IconButton({ draft = draft.hide(card.id) }) {
                                    Icon(DaftIcons.Close, daftString("layout.remove", mapOf("name" to name)), tint = colors.muted)
                                }
                            }
                        }
                    }
                    val left = cols - row.sumOf { it.second }
                    if (left > 0) Spacer(Modifier.weight(left.toFloat()))
                }
            }
        }
    }

    if (adding) DaftDialog(daftString("training.addCardTitle"), { adding = false }, dismissLabel = daftString("common.close")) {
        val hidden = draft.now.filter { it.hidden && offered(it) }
        if (hidden.isEmpty()) Text(daftString("tl.allShown"), color = colors.muted)
        for (c in hidden) TextButton({ draft = draft.add(c.id); adding = false }, Modifier.fillMaxWidth()) { Text(names.getValue(c.id), Modifier.fillMaxWidth()) }
    }
    if (resetting) DaftDialog(
        daftString("tl.resetTitle"), { resetting = false },
        confirmLabel = daftString("training.reset"),
        onConfirm = { draft = draft.to(ProgressLayoutStore.defaults(sizeClass)); resetting = false },
        dismissLabel = daftString("common.cancel"),
        confirmDestructive = true,
    ) { Text(daftString("tl.resetMsg", mapOf("cls" to screen)), color = colors.ink) }
}

@Composable
private fun Action(key: String, enabled: Boolean = true, onClick: () -> Unit) = TextButton(onClick, enabled = enabled) { Text(daftString(key)) }
