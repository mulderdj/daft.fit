package fit.daft.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import fit.daft.ai.coach.CoachContract
import fit.daft.protocol.crypto.Nip49
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons

@Composable
fun RecoverAccountDialog(
    onDismiss: () -> Unit,
    onConfirm: (ncryptsec: String, passphrase: String) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        RecoverAccountDialogContent(onDismiss = onDismiss, onConfirm = onConfirm)
    }
}

@Composable
fun RecoverAccountDialogContent(
    onDismiss: () -> Unit,
    onConfirm: (ncryptsec: String, passphrase: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var ncryptsec by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, colors.borderControl),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Icon(DaftIcons.Lock, contentDescription = null, tint = colors.warnFill, modifier = Modifier.size(18.dp))
                Text("Recover Account", style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            Text(
                text = "Importing a NIP-49 ncryptsec1 key replaces the active rider identity. " +
                    "Your current key will be archived safely to .replaced.<ts>.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
            OutlinedTextField(
                value = ncryptsec,
                onValueChange = { ncryptsec = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("ncryptsec1...") },
                minLines = 2,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("Passphrase") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text("Cancel", color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = { onConfirm(ncryptsec, passphrase) },
                    enabled = ncryptsec.isNotBlank() && passphrase.isNotEmpty(),
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Recover & Archive Old")
                }
            }
        }
    }
}

@Composable
fun AiGrantRevealDialog(
    oneTimeToken: String?,
    onCreate: (name: String, scopes: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        AiGrantRevealDialogContent(
            oneTimeToken = oneTimeToken,
            onCreate = onCreate,
            onDismiss = onDismiss,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiGrantRevealDialogContent(
    oneTimeToken: String?,
    onCreate: (name: String, scopes: List<String>) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var name by remember { mutableStateOf("") }
    var selectedScopes by remember { mutableStateOf(setOf("read")) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, if (oneTimeToken != null) colors.warnFill else colors.borderControl),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            if (oneTimeToken != null) {
                Text("One-Time AI Token", style = MaterialTheme.typography.titleLarge, color = colors.ink)
                Text(
                    text = "Copy this bearer token now. It is stored only as a SHA-256 hash and will never be shown again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warnFill,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.recessed, shape)
                        .border(1.dp, colors.accent, shape)
                        .padding(DaftThemeTokens.spacing.s3),
                ) {
                    Text(
                        text = oneTimeToken,
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = onDismiss,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                    ) {
                        Text("Done — Clear Token")
                    }
                }
            } else {
                Text("Create AI Access Grant", style = MaterialTheme.typography.titleLarge, color = colors.ink)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Client Name") },
                    placeholder = { Text("e.g. Local Coach MCP", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Text("SCOPES", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                val scopeLabels = CoachContract.SCOPES.associateWith { aiScopeLabel(it) }
                DaftFilterChips(
                    options = CoachContract.SCOPES,
                    isSelected = { it in selectedScopes },
                    onToggle = { scope -> selectedScopes = if (scope in selectedScopes) selectedScopes - scope else selectedScopes + scope },
                    labelOf = { scopeLabels.getValue(it) },
                    multiSelect = true,
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("Cancel", color = colors.ink)
                    }
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                    Button(
                        onClick = { onCreate(name, selectedScopes.toList()) },
                        enabled = name.isNotBlank() && selectedScopes.isNotEmpty(),
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                    ) {
                        Text("Create Grant")
                    }
                }
            }
        }
    }
}

@Composable
fun GearEditorDialog(
    editor: GearEditorState,
    onUpdate: ((GearEditorState) -> GearEditorState) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        GearEditorDialogContent(editor = editor, onUpdate = onUpdate, onSave = onSave, onDismiss = onDismiss)
    }
}

@Composable
fun GearEditorDialogContent(
    editor: GearEditorState,
    onUpdate: ((GearEditorState) -> GearEditorState) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val kindLabel = if (editor.isBike) "Bike" else "Shoes"

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, colors.borderControl),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Text(
                text = if (editor.editingId == null) "Add $kindLabel" else "Edit $kindLabel",
                style = MaterialTheme.typography.titleLarge,
                color = colors.ink,
            )
            OutlinedTextField(
                value = editor.name,
                onValueChange = { v -> onUpdate { it.copy(name = v) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Name") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            OutlinedTextField(
                value = editor.subtitle,
                onValueChange = { v -> onUpdate { it.copy(subtitle = v) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(if (editor.isBike) "Type (road, gravel, mtb, trainer)" else "Brand") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            OutlinedTextField(
                value = editor.serviceIntervalKm,
                onValueChange = { v -> onUpdate { it.copy(serviceIntervalKm = v) } },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(if (editor.isBike) "Service Interval (km)" else "Retire Distance (km)") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            DaftPillToggle(
                label = if (editor.isDefault) "Default $kindLabel" else "Set as Default",
                selected = editor.isDefault,
                onClick = { onUpdate { it.copy(isDefault = !it.isDefault) } },
                icon = DaftIcons.Check,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text("Cancel", color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = onSave,
                    enabled = editor.name.isNotBlank(),
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Save")
                }
            }
        }
    }
}

@Composable
fun ForgetPhoneConfirmDialog(
    phoneId: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onCancel) {
        ForgetPhoneConfirmDialogContent(phoneId = phoneId, onCancel = onCancel, onConfirm = onConfirm)
    }
}

@Composable
fun ForgetPhoneConfirmDialogContent(
    phoneId: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, colors.danger),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Text("Forget Paired Phone?", style = MaterialTheme.typography.titleLarge, color = colors.ink)
            Text(
                text = "Deletes the local read-only replica database (replica_$phoneId.db) and revokes pairing. " +
                    "Your own rider data and ride summaries are untouched.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text("Cancel", color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = onConfirm,
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = colors.onAccentFill),
                ) {
                    Text("Forget Phone")
                }
            }
        }
    }
}

/** What the backup passphrase prompt is for. */
enum class BackupPassphraseMode { EXPORT, IMPORT }

/** Minimum length for a new backup passphrase (export only; a restore takes whatever was used). */
const val MIN_BACKUP_PASSPHRASE_LENGTH: Int = Nip49.MIN_BACKUP_PASSWORD_LENGTH

/**
 * Asks for the .daftbackup passphrase right before a manual export or restore. The text lives only
 * in this dialog's state and is handed straight to the callback: it is never written to kv storage
 * or logged. On export the rider can opt in to keep it in memory for auto backups until the app closes.
 */
@Composable
fun BackupPassphraseDialog(
    mode: BackupPassphraseMode,
    onDismiss: () -> Unit,
    onConfirm: (passphrase: String, useForAutoBackup: Boolean) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        BackupPassphraseDialogContent(mode = mode, onDismiss = onDismiss, onConfirm = onConfirm)
    }
}

@Composable
fun BackupPassphraseDialogContent(
    mode: BackupPassphraseMode,
    onDismiss: () -> Unit,
    onConfirm: (passphrase: String, useForAutoBackup: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var useForAutoBackup by remember { mutableStateOf(false) }
    val export = mode == BackupPassphraseMode.EXPORT
    val tooShort = export && passphrase.isNotEmpty() && passphrase.length < MIN_BACKUP_PASSPHRASE_LENGTH
    val mismatch = export && confirm.isNotEmpty() && confirm != passphrase
    val canConfirm = if (export) {
        passphrase.length >= MIN_BACKUP_PASSPHRASE_LENGTH && confirm == passphrase
    } else {
        passphrase.isNotEmpty()
    }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.ink,
        unfocusedTextColor = colors.ink,
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.borderControl,
    )
    val clearAndDismiss = {
        passphrase = ""
        confirm = ""
        onDismiss()
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, colors.borderControl),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Icon(DaftIcons.Lock, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Text(
                    text = if (export) "Backup Passphrase" else "Restore Backup",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
            Text(
                text = if (export) {
                    "This passphrase locks the backup file. You need it to restore, and DAFT.fit never saves it."
                } else {
                    "Enter the passphrase used when this backup was made. You pick the file next."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("Passphrase") },
                isError = tooShort,
                supportingText = if (tooShort) {
                    { Text("At least $MIN_BACKUP_PASSPHRASE_LENGTH characters") }
                } else {
                    null
                },
                colors = fieldColors,
            )
            if (export) {
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Repeat passphrase") },
                    isError = mismatch,
                    supportingText = if (mismatch) {
                        { Text("Passphrases don't match") }
                    } else {
                        null
                    },
                    colors = fieldColors,
                )
                DaftSwitchRow(
                    label = daftString("kmp.settings.useForAutoBackup"),
                    checked = useForAutoBackup,
                    onCheckedChange = { useForAutoBackup = it },
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = clearAndDismiss,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text("Cancel", color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = {
                        val chosen = passphrase
                        passphrase = ""
                        confirm = ""
                        onConfirm(chosen, export && useForAutoBackup)
                    },
                    enabled = canConfirm,
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text(if (export) "Export Backup" else "Choose File")
                }
            }
        }
    }
}

/** Short chip label for an AI grant scope (`read`, `health`, `plan`, `notes`); unknown scopes show as-is. */
@Composable
private fun aiScopeLabel(scope: String): String = when (scope) {
    "read", "health", "plan", "notes" -> daftString("kmp.ai.scope.$scope")
    else -> scope
}
