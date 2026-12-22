package fit.daft.app.shared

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftPhoto
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** What the Athletes and Profile views can do to the list of riders on this device. */
internal class RiderActions(
    val switchTo: (String) -> Unit,
    val add: (String) -> Unit,
    val rename: (id: String, name: String) -> Unit,
    val pickPhoto: (String) -> Unit,
    val removePhoto: (String) -> Unit,
    val remove: (String) -> Unit,
)

/**
 * You > Athletes on this device, as the web app's athletes-panel.js: every athlete with their photo,
 * Switch, Rename and Remove, and a form that adds one. [message] is the outcome of the last action.
 */
@Composable
internal fun AthletesPanel(doc: RiderRegistryDoc, message: String?, actions: RiderActions) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    var renaming by remember { mutableStateOf<RiderEntry?>(null) }
    var newName by remember { mutableStateOf("") }
    val add = {
        if (newName.isNotBlank()) {
            actions.add(newName)
            newName = ""
        }
    }
    renaming?.let { RenameDialog(it, onDismiss = { renaming = null }) { name -> actions.rename(it.id, name); renaming = null } }

    Column(Modifier.fillMaxWidth().padding(horizontal = spacing.s3), verticalArrangement = Arrangement.spacedBy(spacing.s3)) {
        RiderMessage(message)
        DaftCard {
            doc.riders.forEach { AthleteRow(it, isCurrent = it.id == doc.current, actions = actions, onRename = { renaming = it }) }
        }
        DaftCard {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s2)) {
                DaftSectionHeader(daftString("rider.newAthlete"))
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it.take(RiderRegistry.NAME_MAX) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(daftString("common.name")) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
                Button(
                    onClick = add,
                    enabled = newName.isNotBlank(),
                    shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) { Text(daftString("rider.addAthlete")) }
            }
        }
        Text(daftString("rider.switchReloadNote"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
    }
}

@Composable
private fun AthleteRow(rider: RiderEntry, isCurrent: Boolean, actions: RiderActions, onRename: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
    ) {
        PhotoButton(rider, size = 40) { actions.pickPhoto(rider.id) }
        Text(
            rider.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isCurrent) {
            Text(daftString("rider.active"), style = MaterialTheme.typography.labelLarge, color = colors.muted)
        } else {
            TextButton(onClick = { actions.switchTo(rider.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(daftString("rider.switch"), color = colors.accent)
            }
        }
        val items = buildList {
            add(DaftMenuItem(daftString("rider.rename"), icon = DaftIcons.Edit, onClick = onRename))
            add(DaftMenuItem(daftString("rider.changePhoto")) { actions.pickPhoto(rider.id) })
            if (rider.avatar != null) add(DaftMenuItem(daftString("rider.removePhoto")) { actions.removePhoto(rider.id) })
            // The first athlete's data is the app's own (bare keys, store.db), so it stays, as on the web.
            if (!isCurrent && rider.id != RiderScopedVaultKeyValue.DEFAULT_RIDER) {
                add(
                    DaftMenuItem(
                        daftString("common.remove"),
                        icon = DaftIcons.Delete,
                        destructive = true,
                        confirm = DaftConfirm(
                            title = daftString("kmp.athletes.removeTitle", mapOf("name" to rider.name)),
                            message = daftString("kmp.athletes.removeBody"),
                            confirmLabel = daftString("common.remove"),
                            dismissLabel = daftString("common.cancel"),
                        ),
                        onClick = { actions.remove(rider.id) },
                    ),
                )
            }
        }
        DaftOverflowMenu(items = items, contentDescription = "${daftString("rider.rename")}, ${daftString("common.remove")}: ${rider.name}")
    }
}

/** You > Profile & thresholds: the active athlete's photo and name, above their numbers. */
@Composable
internal fun RiderCard(rider: RiderEntry, message: String?, actions: RiderActions) {
    val colors = DaftThemeTokens.colors
    var renaming by remember { mutableStateOf(false) }
    if (renaming) RenameDialog(rider, onDismiss = { renaming = false }) { actions.rename(rider.id, it); renaming = false }
    RiderMessage(message)
    DaftCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            PhotoButton(rider, size = 64) { actions.pickPhoto(rider.id) }
            Column(Modifier.weight(1f)) {
                Text(rider.name, style = MaterialTheme.typography.titleLarge, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row {
                    TextButton(onClick = { renaming = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(daftString("rider.rename"), color = colors.accent) }
                    if (rider.avatar != null) {
                        TextButton(onClick = { actions.removePhoto(rider.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(daftString("rider.removePhoto"), color = colors.accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RiderMessage(message: String?) {
    if (message == null) return
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = DaftThemeTokens.colors.ink)
}

@Composable
internal fun PhotoButton(rider: RiderEntry, size: Int, onClick: () -> Unit) {
    val label = "${daftString("rider.changePhoto")} ${rider.name}"
    Box(
        Modifier.size(maxOf(size, 48).dp).daftFocusRing(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { DaftPhoto(rider.name, rememberRiderPhoto(rider.avatar), size.dp) }
}

@Composable
private fun RenameDialog(rider: RiderEntry, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember(rider.id) { mutableStateOf(rider.name) }
    DaftDialog(
        title = daftString("rider.rename"),
        onDismissRequest = onDismiss,
        confirmLabel = daftString("common.save"),
        onConfirm = { onSave(name) },
        dismissLabel = daftString("common.cancel"),
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(RiderRegistry.NAME_MAX) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(daftString("common.name")) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onSave(name) }),
        )
    }
}
