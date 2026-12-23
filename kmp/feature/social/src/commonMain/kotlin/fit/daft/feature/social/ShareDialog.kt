package fit.daft.feature.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.sync.social.PhotoUpload
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.launch

private const val PHOTOS_MAX = 6

/** Who sees a ride and what of it, with what each one gets in words. Ported from `views/share-dialog.js`. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShareDialog(controller: CirclesController, draft: ShareDraft, pickers: SocialPickers, onClose: () -> Unit) {
    val ui = rememberCoroutineScope()
    val to = remember(draft) { mutableStateListOf<String>().apply { addAll(draft.audiences.map { it.key }.filter { it in draft.start }) } }
    val set = remember(draft) { mutableStateMapOf<String, Boolean>() }
    val photos = remember(draft) { mutableStateListOf<PhotoUpload>() }
    var busy by remember(draft) { mutableStateOf(false) }
    val ok = if (draft.onPhone) "share.askPhone" else if (to.size > 1) "share.shareWith" else "share.shareBtn"
    DaftDialog(
        title = daftString("share.title"),
        onDismissRequest = onClose,
        dismissLabel = daftString("common.cancel"),
        confirmLabel = if (draft.noServer) null else daftString(ok, mapOf("n" to "${to.size}")),
        onConfirm = {
            if (to.isNotEmpty() && !busy) {
                busy = true
                ui.launch {
                    // In the order of the list, so the outcome reads the same.
                    controller.share(draft, draft.audiences.map { it.key }.filter { it in to }, set.toMap(), photos.toList())
                    onClose()
                }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (draft.shared.isNotEmpty()) {
                Note(daftString("share.sharedWith", mapOf("who" to draft.shared.joinToString(", ") { it.name })))
                draft.shared.forEach { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.name, Modifier.weight(1f), color = DaftThemeTokens.colors.ink)
                        QuietAction(daftString("share.takeBack")) {
                            controller.unshare(draft.rideId, s.key)
                            onClose()
                        }
                    }
                }
            }
            if (draft.noServer) {
                Text(daftString("share.noRelays"), color = DaftThemeTokens.colors.ink)
                return@Column
            }
            Part(daftString("share.who"))
            draft.audiences.forEach { a ->
                Tick(a.name, if (a.key in to) ToggleableState.On else ToggleableState.Off) { if (a.key in to) to -= a.key else to += a.key }
            }
            Part(daftString("share.thisRide"))
            var mixed = false
            val row: @Composable (String) -> Unit = { cat ->
                val on = draft.stateOf(cat, to, set)
                if (on == null) mixed = true
                val hint = if (cat == "file" && draft.relevant != null && "file" !in draft.relevant) "share.hintNoFile" else ShareSwitches.HINTS[cat]
                Tick(
                    daftString(ShareSwitches.label(cat)), if (on == null) ToggleableState.Indeterminate else ToggleableState(on),
                    hint = hint?.let { daftString(it) }, enabled = draft.enabled(cat, to, set),
                ) { set[cat] = on != true }
            }
            row("file")
            if (!draft.onPhone) {
                ShareSwitches.GROUPS.forEach { (title, cats) ->
                    val shown = cats.filter { draft.shows(it, to) }
                    if (shown.isEmpty()) return@forEach
                    Text(daftString(title), style = MaterialTheme.typography.labelMedium, color = DaftThemeTokens.colors.muted, modifier = Modifier.padding(top = 4.dp))
                    shown.forEach { row(it) }
                }
            }
            if (mixed) Note(daftString("share.mixedNote"))
            if (!draft.onPhone) {
                Part(daftString("share.photos"))
                Note(daftString("share.photosHint"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickedPhotos(photos)
                    AddPhotos(daftString("cpost.addPhotos"), PHOTOS_MAX - photos.size, pickers) { photos += it }
                }
            }
            Shares(draft, to, set)
            Note(daftString(if (draft.onPhone) "share.viaPhone" else "share.copiesNote"))
        }
    }
}

/** What each one chosen gets, in words. */
@Composable
private fun Shares(draft: ShareDraft, to: List<String>, set: Map<String, Boolean>) {
    if (to.isEmpty()) return Note(daftString("share.chooseWho"))
    draft.audiences.filter { it.key in to }.forEach { a ->
        val r = draft.preview(a.key, set) ?: return@forEach
        val parts = draft.partsOf(r, draft.switchesFor(a.key, set)["file"] == true)
        val file = parts.file?.let { f ->
            val with = f.map { daftString(it) }.joinToString(", ")
            if (with.isEmpty()) daftString("share.partFile") else daftString("share.partFileWith", mapOf("what" to with))
        }
        val what = (parts.summary.map { daftString(it) } + listOfNotNull(file)).joinToString(", ")
        Text("${a.name}: ${daftString("share.shares", mapOf("what" to what))}", style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.ink)
    }
}

@Composable
private fun Part(title: String) {
    Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = DaftThemeTokens.colors.ink)
}

@Composable
private fun Tick(label: String, state: ToggleableState, hint: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).triStateToggleable(state, enabled = enabled, role = Role.Checkbox, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TriStateCheckbox(state, onClick = null, enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = colors.accentFill, checkmarkColor = colors.onAccentFill, uncheckedColor = colors.borderControl))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = if (enabled) colors.ink else colors.muted)
            if (hint != null) Note(hint)
        }
    }
}
