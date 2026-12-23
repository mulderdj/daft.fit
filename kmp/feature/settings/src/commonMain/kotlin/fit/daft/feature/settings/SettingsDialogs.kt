package fit.daft.feature.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftFilterChips
import fit.daft.ui.designsystem.i18n.daftString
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
    connectCommand: String?,
    onCreate: (name: String, scopes: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        AiGrantRevealDialogContent(
            oneTimeToken = oneTimeToken,
            onCreate = onCreate,
            onDismiss = onDismiss,
            connectCommand = connectCommand,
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
    connectCommand: String? = null,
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
                Text(daftString("aiAccess.newKey"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
                Text(
                    text = daftString("aiAccess.copyNow"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warnFill,
                )
                CopyBox(oneTimeToken)
                Text(daftString("aiAccess.useAs"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                if (connectCommand != null) {
                    Text(daftString("kmp.ai.claudeCode"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    CopyBox(connectCommand)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = onDismiss,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                    ) {
                        Text(daftString("aiAccess.done"))
                    }
                }
            } else {
                Text(daftString("aiAccess.newKey"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(daftString("aiAccess.name")) },
                    placeholder = { Text(daftString("aiAccess.namePlaceholder"), color = colors.muted) },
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
                        Text(daftString("aiAccess.create"))
                    }
                }
            }
        }
    }
}

/** A text to take along, with its Copy button. */
@Composable
private fun CopyBox(text: String) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val clipboard = LocalClipboardManager.current
    var copied by remember(text) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.recessed, shape)
            .border(1.dp, colors.accent, shape)
            .padding(DaftThemeTokens.spacing.s3),
    ) {
        Text(text = text, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
        TextButton(onClick = { clipboard.setText(AnnotatedString(text)); copied = true }, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
            Text(daftString(if (copied) "aiAccess.copied" else "aiAccess.copy"), color = colors.accent)
        }
    }
}

/** Short chip label for an AI grant scope (`read`, `health`, `plan`, `notes`); unknown scopes show as-is. */
@Composable
private fun aiScopeLabel(scope: String): String = when (scope) {
    "read", "health", "plan", "notes" -> daftString("kmp.ai.scope.$scope")
    else -> scope
}
