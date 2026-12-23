package fit.daft.feature.settings

import fit.daft.ui.designsystem.LocalDaftUnits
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
                Text(daftString("rider.recoverAccount"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            Text(
                text = daftString("kmp.settings.importingANip49") +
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
                label = { Text(daftString("rider.passphrase")) },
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
                    Text(daftString("common.cancel"), color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = { onConfirm(ncryptsec, passphrase) },
                    enabled = ncryptsec.isNotBlank() && passphrase.isNotEmpty(),
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text(daftString("kmp.settings.recoverArchiveOld"))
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
                Text(daftString("kmp.settings.oneTimeAiToken"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
                Text(
                    text = daftString("kmp.settings.copyThisBearerToken"),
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
                        Text(daftString("kmp.settings.doneClearToken"))
                    }
                }
            } else {
                Text(daftString("kmp.settings.createAiAccessGrant"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(daftString("kmp.settings.clientName")) },
                    placeholder = { Text("e.g. Local Coach MCP", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Text(daftString("kmp.settings.scopes"), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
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
                        Text(daftString("common.cancel"), color = colors.ink)
                    }
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                    Button(
                        onClick = { onCreate(name, selectedScopes.toList()) },
                        enabled = name.isNotBlank() && selectedScopes.isNotEmpty(),
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                    ) {
                        Text(daftString("kmp.settings.createGrant"))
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
                label = { Text(daftString("workouts.name")) },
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
                label = { Text(if (editor.isBike) daftString("kmp.settings.serviceIntervalKm", mapOf("unit" to LocalDaftUnits.current.distance)) else daftString("kmp.settings.retireDistanceKm", mapOf("unit" to LocalDaftUnits.current.distance))) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            DaftPillToggle(
                label = if (editor.isDefault) "Default $kindLabel" else daftString("kmp.settings.setAsDefault"),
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
                    Text(daftString("common.cancel"), color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = onSave,
                    enabled = editor.name.isNotBlank(),
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text(daftString("common.save"))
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
            Text(daftString("kmp.settings.forgetPairedPhone"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            Text(
                text = "Deletes the local read-only replica database (replica_$phoneId.db) and revokes pairing. " +
                    daftString("kmp.settings.yourOwnRiderData"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text(daftString("common.cancel"), color = colors.ink)
                }
                Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                Button(
                    onClick = onConfirm,
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = colors.onAccentFill),
                ) {
                    Text(daftString("yourPhone.forget"))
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
 * or logged. On export the rider can opt in to auto backups with it (the app keeps the key it locks, not the text).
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
                    text = if (export) daftString("kmp.settings.backupPassphrase") else daftString("kmp.settings.restoreBackup"),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }
            Text(
                text = if (export) {
                    daftString("kmp.settings.passphraseExportNote")
                } else {
                    daftString("kmp.settings.passphraseRestoreNote")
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
                label = { Text(daftString("rider.passphrase")) },
                isError = tooShort,
                supportingText = if (tooShort) {
                    { Text(daftString("kmp.settings.minChars", mapOf("n" to "$MIN_BACKUP_PASSPHRASE_LENGTH"))) }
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
                    label = { Text(daftString("kmp.settings.repeatPassphrase")) },
                    isError = mismatch,
                    supportingText = if (mismatch) {
                        { Text(daftString("kmp.settings.passphrasesDonTMatch")) }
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
                    Text(daftString("common.cancel"), color = colors.ink)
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
                    Text(if (export) daftString("kmp.settings.exportBackup") else daftString("kmp.settings.chooseFile"))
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
