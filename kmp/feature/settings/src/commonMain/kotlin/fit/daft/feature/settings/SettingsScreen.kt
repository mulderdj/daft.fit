package fit.daft.feature.settings

import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fit.daft.protocol.PrivacyZone
import fit.daft.sync.background.BgSettings
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftEmptyState
import fit.daft.ui.designsystem.DaftErrorState
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Stateful Settings entry point backed by [SettingsController].
 * Exposes platform/navigation pickers strictly as pure Compose callbacks.
 */
@Composable
fun SettingsScreen(
    controller: SettingsController,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onPickBackupFolder: () -> Unit = {},
    onExportBackup: (passphrase: String, useForAutoBackup: Boolean) -> Unit = { _, _ -> },
    onImportBackup: (passphrase: String) -> Unit = {},
    autoBackupPassphraseSet: Boolean = false,
    onSwitchRider: (String) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    onOpenExternalUri: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()

    SettingsContent(
        state = state,
        windowSizeClass = windowSizeClass,
        onIntent = { intent -> controller.dispatch(intent, scope) },
        onPickBackupFolder = onPickBackupFolder,
        onExportBackup = onExportBackup,
        onImportBackup = onImportBackup,
        autoBackupPassphraseSet = autoBackupPassphraseSet,
        onSwitchRider = onSwitchRider,
        onScanQrRequest = onScanQrRequest,
        onOpenExternalUri = onOpenExternalUri,
        modifier = modifier,
    )
}

@Composable
fun SettingsContent(
    state: SettingsUiState,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onIntent: (SettingsIntent) -> Unit = {},
    onPickBackupFolder: () -> Unit = {},
    onExportBackup: (passphrase: String, useForAutoBackup: Boolean) -> Unit = { _, _ -> },
    onImportBackup: (passphrase: String) -> Unit = {},
    autoBackupPassphraseSet: Boolean = false,
    onSwitchRider: (String) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    onOpenExternalUri: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val isCompact = windowSizeClass == DaftWindowSizeClass.COMPACT

    if (state.showRecoverDialog) {
        RecoverAccountDialog(
            onDismiss = { onIntent(SettingsIntent.DismissRecoverDialog) },
            onConfirm = { key, pass -> onIntent(SettingsIntent.ConfirmRecoverAccount(key, pass)) },
        )
    }
    if (state.showCreateAiGrantDialog || state.oneTimeAiToken != null) {
        AiGrantRevealDialog(
            oneTimeToken = state.oneTimeAiToken,
            onCreate = { name, scopes -> onIntent(SettingsIntent.CreateAiGrant(name, scopes)) },
            onDismiss = {
                if (state.oneTimeAiToken != null) {
                    onIntent(SettingsIntent.DismissOneTimeAiToken)
                } else {
                    onIntent(SettingsIntent.DismissCreateAiGrantDialog)
                }
            },
        )
    }
    if (state.gearEditor.isOpen) {
        GearEditorDialog(
            editor = state.gearEditor,
            onUpdate = { onIntent(SettingsIntent.UpdateGearEditor(it)) },
            onSave = { onIntent(SettingsIntent.SaveGearItem) },
            onDismiss = { onIntent(SettingsIntent.DismissGearEditor) },
        )
    }
    state.confirmForgetPhoneId?.let { phoneId ->
        ForgetPhoneConfirmDialog(
            phoneId = phoneId,
            onCancel = { onIntent(SettingsIntent.CancelForgetPhone) },
            onConfirm = { onIntent(SettingsIntent.ConfirmForgetPhone(phoneId)) },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .verticalScroll(rememberScrollState())
            .padding(if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        Text(
            text = "Settings",
            style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            color = colors.ink,
        )

        // Section tabs
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            SettingsSection.entries.forEach { section ->
                DaftPillToggle(
                    label = section.label,
                    selected = state.activeSection == section,
                    onClick = { onIntent(SettingsIntent.SelectSection(section)) },
                )
            }
        }

        if (state.errorMessage != null) {
            DaftErrorState(
                title = "Error",
                message = state.errorMessage,
                retryLabel = "Dismiss",
                onRetry = { onIntent(SettingsIntent.DismissStatus) },
            )
        } else if (state.statusMessage != null) {
            val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface2, shape)
                    .border(1.dp, colors.accent, shape)
                    .padding(horizontal = DaftThemeTokens.spacing.s3, vertical = DaftThemeTokens.spacing.s2),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(state.statusMessage, style = MaterialTheme.typography.bodySmall, color = colors.ink)
                IconButton(onClick = { onIntent(SettingsIntent.DismissStatus) }, modifier = Modifier.size(28.dp)) {
                    Icon(DaftIcons.Close, contentDescription = "Dismiss", tint = colors.muted, modifier = Modifier.size(16.dp))
                }
            }
        }

        when (state.activeSection) {
            SettingsSection.ACCOUNT -> AccountAndBackupsSection(state, onIntent, onPickBackupFolder, onExportBackup, onImportBackup, autoBackupPassphraseSet)
            SettingsSection.SYNC -> SyncAndPhoneLinkSection(state, onIntent, onScanQrRequest)
            SettingsSection.CONNECTORS -> ConnectorsAndAiSection(state, onIntent)
            SettingsSection.SHARING -> SharingAndBackgroundSection(state, onIntent, onOpenExternalUri)
            SettingsSection.PROFILE -> ProfileGearAndAppearanceSection(state, onIntent, onSwitchRider)
        }
    }
}

@Composable
private fun AccountAndBackupsSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onPickBackupFolder: () -> Unit,
    onExportBackup: (passphrase: String, useForAutoBackup: Boolean) -> Unit,
    onImportBackup: (passphrase: String) -> Unit,
    autoBackupPassphraseSet: Boolean,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var exportPassphrase by remember { mutableStateOf("") }

    // Quarantine warning banner if any .unopened.<ts> vault records exist
    if (state.quarantinedKeys.isNotEmpty()) {
        DaftCard(borderColor = colors.warnFill) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                DaftSectionHeader("Vault Quarantine Warning")
                Text(
                    text = "${state.quarantinedKeys.size} unopenable sealed key record(s) quarantined (.unopened.*). Nothing was deleted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warnFill,
                )
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            DaftSectionHeader(daftString("settings.accountBackup"))
            Text(
                text = "Vault: ${state.vaultStatus.name}  |  Archived keys (.replaced): ${state.replacedArchiveCount}",
                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                color = colors.muted,
            )
            if (state.npub.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SettingsQrMatrixView(content = state.npub, size = 128.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("PUBLIC KEY (NPUB)", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                        Text(
                            text = state.npub,
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.line)
            Text("EXPORT ENCRYPTED KEY (NIP-49)", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = exportPassphrase,
                    onValueChange = { exportPassphrase = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text("Passphrase", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Button(
                    onClick = {
                        onIntent(SettingsIntent.ExportNcryptsec(exportPassphrase))
                        exportPassphrase = ""
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Export")
                }
            }

            if (state.exportedNcryptsec != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.recessed, shape)
                        .border(1.dp, colors.accent, shape)
                        .padding(DaftThemeTokens.spacing.s3),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = state.exportedNcryptsec,
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                    OutlinedButton(
                        onClick = { onIntent(SettingsIntent.DismissExportedKey) },
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("Clear From Screen", color = colors.ink)
                    }
                }
            }

            OutlinedButton(
                onClick = { onIntent(SettingsIntent.OpenRecoverDialog) },
                shape = shape,
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Icon(DaftIcons.LockOpen, contentDescription = null, tint = colors.ink, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Recover Account", color = colors.ink)
            }
        }
    }

    var passphraseMode by remember { mutableStateOf<BackupPassphraseMode?>(null) }
    passphraseMode?.let { mode ->
        BackupPassphraseDialog(
            mode = mode,
            onDismiss = { passphraseMode = null },
            onConfirm = { passphrase, useForAutoBackup ->
                passphraseMode = null
                when (mode) {
                    BackupPassphraseMode.EXPORT -> onExportBackup(passphrase, useForAutoBackup)
                    BackupPassphraseMode.IMPORT -> onImportBackup(passphrase)
                }
            },
        )
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Encrypted .daftbackup")
            Text(
                text = "Folder: ${state.backup.folderLabel ?: "Not selected"}  |  " +
                    "Schedule: ${if (state.backup.enabled) "Every ${state.backup.intervalHours}h" else "Manual"}",
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.muted,
            )
            if (state.backup.enabled) {
                Text(
                    text = if (autoBackupPassphraseSet) {
                        "Auto backup is using the passphrase you entered this session. It is forgotten when the app closes."
                    } else {
                        "Auto backup is paused: it needs a passphrase, which DAFT.fit never saves. " +
                            "Export a backup with \"Use for auto backup\" on to resume it until the app closes."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (autoBackupPassphraseSet) colors.muted else colors.warnFill,
                )
            }
            // Auto backup is an on/off setting: a switch row, not a pill whose label flips.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = state.backup.enabled,
                        role = Role.Switch,
                        onValueChange = { on -> onIntent(SettingsIntent.UpdateBackupSchedule(on, state.backup.intervalHours)) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Auto backup", style = MaterialTheme.typography.bodyMedium, color = colors.ink, modifier = Modifier.weight(1f))
                Switch(checked = state.backup.enabled, onCheckedChange = null)
            }
            // The three actions wrap onto a second line on a narrow phone instead of squeezing.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Button(
                    onClick = { passphraseMode = BackupPassphraseMode.EXPORT },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Export Backup", maxLines = 1)
                }
                OutlinedButton(onClick = onPickBackupFolder, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                    Text("Pick Folder", color = colors.ink, maxLines = 1)
                }
                OutlinedButton(onClick = { passphraseMode = BackupPassphraseMode.IMPORT }, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                    Text("Restore", color = colors.ink, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SyncAndPhoneLinkSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onScanQrRequest: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = "PhoneLink (pairing-v2)",
                trailing = {
                    DaftPillToggle("Scan QR", false, onScanQrRequest, icon = DaftIcons.Sensors)
                },
            )
            val pairing = state.pairingInfo
            if (pairing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SettingsQrMatrixView(content = pairing.uri, size = 144.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("VERIFICATION CODE", style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                        Text(
                            text = pairing.verificationCode,
                            style = DaftNumericStyles.tile(DaftThemeTokens.displayFont),
                            color = colors.accent,
                        )
                        Text(
                            text = "${pairing.hosts.joinToString(", ")}:${pairing.port}",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                        Text(pairing.accessLocalNetworkNotice, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    }
                }
            } else {
                DaftEmptyState(
                    title = "Pairing idle",
                    message = "Start the PhoneLink host or scan a daftfit://pair QR code from your phone.",
                    icon = DaftIcons.Sensors,
                )
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Paired Devices (${state.pairedPhones.size})")
            if (state.pairedPhones.isEmpty()) {
                Text("No paired phones or computers.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            } else {
                state.pairedPhones.forEachIndexed { idx, phone ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(phone.name, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            Text(
                                text = "ID: ${phone.phoneId}  |  Scopes: ${phone.scopes.joinToString(",")}",
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                        OutlinedButton(
                            onClick = { onIntent(SettingsIntent.RequestForgetPhone(phone.phoneId)) },
                            shape = shape,
                            border = BorderStroke(1.dp, colors.danger),
                        ) {
                            Text("Forget", color = colors.danger)
                        }
                    }
                    if (idx < state.pairedPhones.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }

    // Pending Sign Requests Queue
    DaftCard(borderColor = if (state.pendingSignRequests.any { it.claimMismatch }) colors.danger else colors.line) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Pending Sign Requests (${state.pendingSignRequests.size})")
            if (state.pendingSignRequests.isEmpty()) {
                Text(
                    text = "Incoming signing requests are always re-graded locally before approval.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            } else {
                state.pendingSignRequests.forEach { item ->
                    SignRequestCard(
                        item = item,
                        onApprove = { onIntent(SettingsIntent.ApproveSignRequest(item.request.id)) },
                        onReject = { onIntent(SettingsIntent.RejectSignRequest(item.request.id)) },
                    )
                }
            }
        }
    }
}

@Composable
fun SignRequestCard(
    item: SignRequestItem,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.recessed, shape)
            .border(1.dp, if (item.claimMismatch) colors.danger else colors.line, shape)
            .padding(DaftThemeTokens.spacing.s3),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "${item.request.type.uppercase()}  |  ${item.request.coordinate ?: item.request.id}",
                style = MaterialTheme.typography.titleSmall,
                color = colors.ink,
            )
            if (item.claimMismatch) {
                Text(
                    text = "CLAIM MISMATCH",
                    style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                    color = colors.danger,
                )
            }
        }
        if (item.mismatchDetail != null) {
            Text(item.mismatchDetail, style = MaterialTheme.typography.bodySmall, color = colors.danger)
        }
        if (item.regradedProof != null) {
            Text(
                text = "Locally verified medal: ${item.regradedProof.medal ?: "pass"}",
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.goodFill,
            )
        } else if (item.regradeError != null) {
            Text("Local re-grade: ${item.regradeError}", style = MaterialTheme.typography.bodySmall, color = colors.danger)
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            OutlinedButton(onClick = onReject, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                Text("Reject", color = colors.ink)
            }
            Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
            Button(
                onClick = onApprove,
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text("Approve & Sign")
            }
        }
    }
}

@Composable
private fun ConnectorsAndAiSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var garminKey by remember { mutableStateOf("") }
    var intervalsKey by remember { mutableStateOf("") }
    var intervalsAthlete by remember(state.intervals.athleteId) { mutableStateOf(state.intervals.athleteId.ifBlank { "0" }) }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Garmin Personal API")
            Text(
                text = "Status: ${state.garmin.stateLabel}${state.garmin.lastError?.let { " ($it)" }.orEmpty()}",
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = if (state.garmin.connected) colors.goodFill else colors.muted,
            )
            OutlinedTextField(
                value = garminKey,
                onValueChange = { garminKey = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                placeholder = { Text("Sealed API Key (never stored in KV)", color = colors.muted) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Button(
                    onClick = {
                        onIntent(SettingsIntent.SaveGarminCredentials(garminKey))
                        garminKey = ""
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Save Sealed")
                }
                OutlinedButton(onClick = { onIntent(SettingsIntent.SyncGarminNow) }, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                    Text("Sync Now", color = colors.ink)
                }
                if (state.garmin.connected) {
                    OutlinedButton(onClick = { onIntent(SettingsIntent.ClearGarminCredentials) }, shape = shape, border = BorderStroke(1.dp, colors.danger)) {
                        Text("Clear", color = colors.danger)
                    }
                }
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("intervals.icu")
            Text(
                text = "Status: ${state.intervals.stateLabel}${state.intervals.lastError?.let { " ($it)" }.orEmpty()}",
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = if (state.intervals.connected) colors.goodFill else colors.muted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                OutlinedTextField(
                    value = intervalsKey,
                    onValueChange = { intervalsKey = it },
                    modifier = Modifier.weight(2f),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text("API Key (sealed)", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                OutlinedTextField(
                    value = intervalsAthlete,
                    onValueChange = { intervalsAthlete = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("Athlete ID") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
            }
            DaftPillToggle(
                label = if (state.intervals.twoWayPlanSync) "Two-Way Plan Sync ON" else "Two-Way Plan Sync OFF",
                selected = state.intervals.twoWayPlanSync,
                onClick = { onIntent(SettingsIntent.ToggleIntervalsTwoWayPlanSync(!state.intervals.twoWayPlanSync)) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                Button(
                    onClick = {
                        onIntent(SettingsIntent.SaveIntervalsCredentials(intervalsKey, intervalsAthlete))
                        intervalsKey = ""
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Save Sealed")
                }
                OutlinedButton(onClick = { onIntent(SettingsIntent.SyncIntervalsNow) }, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                    Text("Sync Now", color = colors.ink)
                }
                if (state.intervals.connected) {
                    OutlinedButton(onClick = { onIntent(SettingsIntent.ClearIntervalsCredentials) }, shape = shape, border = BorderStroke(1.dp, colors.danger)) {
                        Text("Clear", color = colors.danger)
                    }
                }
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = "Local AI Access (MCP Socket)",
                trailing = {
                    if (state.aiAccessAvailable) {
                        DaftPillToggle("New Grant", false, { onIntent(SettingsIntent.OpenCreateAiGrantDialog) }, icon = DaftIcons.Add)
                    }
                },
            )
            if (!state.aiAccessAvailable) {
                Text(
                    text = "Local Unix-socket AI access is available on Desktop only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            } else if (state.aiGrants.isEmpty()) {
                Text("No active AI grants.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            } else {
                state.aiGrants.forEachIndexed { idx, grant ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(grant.name, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            Text(
                                text = "${grant.prefix}...  |  Scopes: ${grant.scopes.joinToString(", ")}",
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                        OutlinedButton(
                            onClick = { onIntent(SettingsIntent.RevokeAiGrant(grant.id)) },
                            shape = shape,
                            border = BorderStroke(1.dp, colors.danger),
                        ) {
                            Text("Revoke", color = colors.danger)
                        }
                    }
                    if (idx < state.aiGrants.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharingAndBackgroundSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onOpenExternalUri: (String) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var relayInput by remember { mutableStateOf("") }
    var blossomInput by remember { mutableStateOf("") }
    var zoneLat by remember { mutableStateOf("") }
    var zoneLon by remember { mutableStateOf("") }
    var zoneRadius by remember { mutableStateOf("500") }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Relays (NIP-65) & Blossom")
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = relayInput,
                    onValueChange = { relayInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("wss://relay.example", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Button(
                    onClick = {
                        if (relayInput.isNotBlank()) {
                            onIntent(SettingsIntent.AddRelay(relayInput))
                            relayInput = ""
                        }
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Add")
                }
            }
            state.relays.forEach { url ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = url,
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                        modifier = Modifier.clickable { onOpenExternalUri(url) },
                    )
                    IconButton(onClick = { onIntent(SettingsIntent.RemoveRelay(url)) }) {
                        Icon(DaftIcons.Delete, contentDescription = "Remove", tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            HorizontalDivider(color = colors.line)
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = blossomInput,
                    onValueChange = { blossomInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("https://blossom.example", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Button(
                    onClick = {
                        if (blossomInput.isNotBlank()) {
                            onIntent(SettingsIntent.AddBlossomServer(blossomInput))
                            blossomInput = ""
                        }
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Add")
                }
            }
            state.blossomServers.forEach { url ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(url, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
                    IconButton(onClick = { onIntent(SettingsIntent.RemoveBlossomServer(url)) }) {
                        Icon(DaftIcons.Delete, contentDescription = "Remove", tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DaftPillToggle("Only My Hosts", state.onlyMyHosts, { onIntent(SettingsIntent.SetOnlyMyHosts(!state.onlyMyHosts)) })
                DaftPillToggle("Peer Relays", state.peerRelaysEnabled, { onIntent(SettingsIntent.SetPeerRelaysEnabled(!state.peerRelaysEnabled)) })
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("GPS Privacy Zones (${state.shareSettings.zones.size})")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = zoneLat, onValueChange = { zoneLat = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Lat") })
                OutlinedTextField(value = zoneLon, onValueChange = { zoneLon = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Lon") })
                OutlinedTextField(value = zoneRadius, onValueChange = { zoneRadius = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Radius m") })
            }
            Button(
                onClick = {
                    val lat = zoneLat.toDoubleOrNull()
                    val lon = zoneLon.toDoubleOrNull()
                    val rad = zoneRadius.toDoubleOrNull() ?: 500.0
                    if (lat != null && lon != null) {
                        onIntent(SettingsIntent.AddPrivacyZone(PrivacyZone(lat, lon, rad.coerceIn(100.0, 5000.0))))
                        zoneLat = ""
                        zoneLon = ""
                    }
                },
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text("Add Zone")
            }
            state.shareSettings.zones.forEachIndexed { idx, z ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${z.lat}, ${z.lon} (${z.radiusM.toInt()} m)",
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                    IconButton(onClick = { onIntent(SettingsIntent.RemovePrivacyZone(idx)) }) {
                        Icon(DaftIcons.Delete, contentDescription = "Remove zone", tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Notifications & Background Sync")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DaftPillToggle(
                    label = if (state.bgSettings.on) "Background Sync ON" else "Background Sync OFF",
                    selected = state.bgSettings.on,
                    onClick = { onIntent(SettingsIntent.UpdateBackgroundSettings(state.bgSettings.copy(on = !state.bgSettings.on))) },
                )
                DaftPillToggle(
                    label = if (state.notificationsEnabled) "Notifications ON" else "Notifications OFF",
                    selected = state.notificationsEnabled,
                    onClick = { onIntent(SettingsIntent.SetNotificationsEnabled(!state.notificationsEnabled)) },
                )
            }
            DaftSegmentedControl(
                options = BgSettings.EVERY_H,
                selected = state.bgSettings.everyH,
                onSelect = { h -> onIntent(SettingsIntent.UpdateBackgroundSettings(state.bgSettings.copy(everyH = h))) },
                labelOf = { "${it}h" },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileGearAndAppearanceSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onSwitchRider: (String) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var ftpText by remember(state.profile.ftp) { mutableStateOf(state.profile.ftp.toInt().toString()) }
    var wprimeText by remember(state.profile.wprime) { mutableStateOf(state.profile.wprime.toInt().toString()) }
    var weightText by remember(state.profile.weightKg) { mutableStateOf(state.profile.weightKg.toString()) }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Rider Profile & Multi-Rider")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.profile.availableRiders.forEach { rid ->
                    DaftPillToggle(
                        label = if (rid == "default") "default (store.db)" else rid,
                        selected = state.profile.riderId == rid,
                        onClick = { onSwitchRider(rid) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = ftpText, onValueChange = { ftpText = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("FTP (W)") })
                OutlinedTextField(value = wprimeText, onValueChange = { wprimeText = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("W' (J)") })
                OutlinedTextField(value = weightText, onValueChange = { weightText = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Weight (kg)") })
            }
            Button(
                onClick = {
                    onIntent(
                        SettingsIntent.SaveProfile(
                            state.profile.copy(
                                ftp = ftpText.toDoubleOrNull() ?: state.profile.ftp,
                                wprime = wprimeText.toDoubleOrNull() ?: state.profile.wprime,
                                weightKg = weightText.toDoubleOrNull() ?: state.profile.weightKg,
                            ),
                        ),
                    )
                },
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text("Save Thresholds")
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = "Bikes & Shoes",
                trailing = {
                    DaftPillToggle("Add Bike", false, { onIntent(SettingsIntent.OpenGearEditor(isBike = true)) }, icon = DaftIcons.Add)
                    DaftPillToggle("Add Shoe", false, { onIntent(SettingsIntent.OpenGearEditor(isBike = false)) }, icon = DaftIcons.Add)
                },
            )
            state.bikes.forEach { bike ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).clickable { onIntent(SettingsIntent.OpenGearEditor(true, bike.id)) }) {
                        Text(
                            text = bike.name + if (bike.isDefault) " (Default)" else "",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.ink,
                        )
                        Text(
                            text = "${bike.type}  |  Service: ${bike.serviceKm?.toInt() ?: "--"} km",
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                    IconButton(onClick = { onIntent(SettingsIntent.DeleteBike(bike.id)) }) {
                        Icon(DaftIcons.Delete, contentDescription = "Delete bike", tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (state.bikes.isNotEmpty() && state.shoes.isNotEmpty()) HorizontalDivider(color = colors.line)
            state.shoes.forEach { shoe ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).clickable { onIntent(SettingsIntent.OpenGearEditor(false, shoe.id)) }) {
                        Text(
                            text = shoe.name + if (shoe.isDefault) " (Default)" else "",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.ink,
                        )
                        Text(
                            text = "${shoe.brand ?: "Running"}  |  Retire: ${(shoe.retireMeters / 1000.0).toInt()} km",
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                    IconButton(onClick = { onIntent(SettingsIntent.DeleteShoe(shoe.id)) }) {
                        Icon(DaftIcons.Delete, contentDescription = "Delete shoe", tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.language") + " & " + daftString("settings.theme"))
            DaftSegmentedControl(
                options = DaftLocale.entries,
                selected = state.locale,
                onSelect = { onIntent(SettingsIntent.SelectLocale(it)) },
                labelOf = { it.label },
                modifier = Modifier.fillMaxWidth(),
            )
            DaftSegmentedControl(
                options = DaftThemeMode.entries,
                selected = state.themeMode,
                onSelect = { onIntent(SettingsIntent.SelectThemeMode(it)) },
                labelOf = { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } },
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsController.SEED_COLOR_PRESETS.forEach { (label, argb) ->
                    val isSelected = state.seedColorArgb == argb
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DaftThemeTokens.radii.pill))
                            .border(if (isSelected) 2.dp else 1.dp, if (isSelected) colors.accent else colors.borderControl, RoundedCornerShape(DaftThemeTokens.radii.pill))
                            .clickable { onIntent(SettingsIntent.SelectSeedColor(argb)) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(modifier = Modifier.size(14.dp).clip(CircleShape).background(Color(argb)))
                        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.ink)
                    }
                }
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Ride Behaviour")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DaftPillToggle(
                    label = if (state.rideBehaviour.powerMatchEnabled) "Power Match ON" else "Power Match OFF",
                    selected = state.rideBehaviour.powerMatchEnabled,
                    onClick = { onIntent(SettingsIntent.UpdateRideBehaviour(state.rideBehaviour.copy(powerMatchEnabled = !state.rideBehaviour.powerMatchEnabled))) },
                )
                DaftPillToggle(
                    label = "Units: ${state.rideBehaviour.units}",
                    selected = true,
                    onClick = {
                        val nextUnits = if (state.rideBehaviour.units == "metric") "imperial" else "metric"
                        onIntent(SettingsIntent.UpdateRideBehaviour(state.rideBehaviour.copy(units = nextUnits)))
                    },
                )
            }
            Text(
                text = "Voice Coach Tone: ${state.rideBehaviour.voiceCoachTone}/5  |  Chattiness: ${state.rideBehaviour.voiceCoachChattiness}/3  |  Auto-pause: ${state.rideBehaviour.autoPauseMode}",
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.muted,
            )
        }
    }
}
