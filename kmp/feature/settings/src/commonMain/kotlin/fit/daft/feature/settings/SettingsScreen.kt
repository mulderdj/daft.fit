package fit.daft.feature.settings

import fit.daft.ui.designsystem.DaftTargetStepper
import fit.daft.domain.fuelling.Fuelling
import kotlin.math.roundToInt
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.TimeZone
import fit.daft.ui.designsystem.LocalDaftUnits
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import fit.daft.protocol.grading.QrCode
import fit.daft.ui.designsystem.qrModules
import fit.daft.ui.designsystem.DaftQrMatrix
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.text.font.FontWeight
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.daftFocusRing
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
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
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.LocalSportsChoiceChange
import fit.daft.ui.designsystem.labelKey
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
    coachVoices: List<CoachVoiceOption> = emptyList(),
    onPreviewVoice: (text: String, voiceId: String, tone: Int) -> Unit = { _, _, _ -> },
    onOpenDevices: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    storageContent: @Composable () -> Unit = {},
    appVersion: String = "",
    onShowWelcome: () -> Unit = {},
    onSetUpAgain: () -> Unit = {},
    headerLeading: (@Composable () -> Unit)? = null,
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
        coachVoices = coachVoices,
        onPreviewVoice = onPreviewVoice,
        onOpenDevices = onOpenDevices,
        onOpenPrivacy = onOpenPrivacy,
        storageContent = storageContent,
        appVersion = appVersion,
        onShowWelcome = onShowWelcome,
        onSetUpAgain = onSetUpAgain,
        headerLeading = headerLeading,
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
    coachVoices: List<CoachVoiceOption> = emptyList(),
    onPreviewVoice: (text: String, voiceId: String, tone: Int) -> Unit = { _, _, _ -> },
    onOpenDevices: () -> Unit = {},
    onOpenPrivacy: () -> Unit = {},
    storageContent: @Composable () -> Unit = {},
    appVersion: String = "",
    onShowWelcome: () -> Unit = {},
    onSetUpAgain: () -> Unit = {},
    headerLeading: (@Composable () -> Unit)? = null,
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

    val pad = if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4
    val body: @Composable () -> Unit = {
        SettingsStatusBanner(state, onIntent)
        when (state.activeSection) {
            SettingsSection.CONNECTORS -> ConnectorsAndAiSection(state, onIntent)
            SettingsSection.DEVICES -> {
                SensorsCard(onOpenDevices)
                SyncAndPhoneLinkSection(state, onIntent)
            }
            SettingsSection.RIDE -> RideAndVoiceSection(state, onIntent, coachVoices, onPreviewVoice, onOpenDevices)
            SettingsSection.NOTIFICATIONS -> NotificationsSection(state, onIntent)
            SettingsSection.SHARING -> SharingAndBackgroundSection(state, onIntent, onOpenExternalUri, onOpenPrivacy)
            SettingsSection.ACCOUNT -> AccountAndBackupsSection(state, onIntent, onPickBackupFolder, onExportBackup, onImportBackup, autoBackupPassphraseSet)
            SettingsSection.APPEARANCE -> AppearanceSection(state, onIntent)
            SettingsSection.STORAGE -> storageContent()
            SettingsSection.ABOUT -> AboutSection(appVersion, onShowWelcome, onSetUpAgain)
        }
    }

    if (!isCompact) {
        // Desktop / tablet: section rail on the left, the chosen section in a content pane.
        Row(modifier = modifier.fillMaxSize().background(colors.bg)) {
            Column(
                modifier = Modifier.width(240.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(pad),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1),
            ) {
                headerLeading?.invoke()
                Text(
                    text = daftString("nav.settings"),
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.ink,
                    modifier = Modifier.padding(bottom = DaftThemeTokens.spacing.s2),
                )
                Column(Modifier.selectableGroup()) {
                    SettingsSection.entries.forEach { section ->
                        SettingsSectionRow(
                            section = section,
                            selected = state.activeSection == section,
                            showHint = false,
                            onClick = { onIntent(SettingsIntent.SelectSection(section)) },
                        )
                    }
                }
            }
            VerticalDivider(color = colors.line)
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(pad)
                    .wrapContentWidth(Alignment.Start)
                    .widthIn(max = DaftThemeTokens.sizes.formMax),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
            ) {
                Text(daftString(state.activeSection.labelKey), style = MaterialTheme.typography.titleLarge, color = colors.ink)
                body()
            }
        }
    } else if (!state.compactSectionOpen) {
        // Phone: a list of sections; tapping one drills in.
        Column(
            modifier = modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).padding(pad),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                headerLeading?.invoke()
                Text(daftString("nav.settings"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            SettingsStatusBanner(state, onIntent)
            DaftCard {
                Column {
                    SettingsSection.entries.forEachIndexed { idx, section ->
                        SettingsSectionRow(
                            section = section,
                            selected = false,
                            showHint = true,
                            onClick = { onIntent(SettingsIntent.SelectSection(section)) },
                        )
                        if (idx < SettingsSection.entries.lastIndex) HorizontalDivider(color = colors.line)
                    }
                }
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).padding(pad),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onIntent(SettingsIntent.CloseSection) }) {
                    Icon(DaftIcons.ArrowBack, contentDescription = daftString("kmp.settings.back"), tint = colors.ink)
                }
                Text(daftString(state.activeSection.labelKey), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            body()
        }
    }
}

@Composable
private fun SettingsStatusBanner(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    if (state.errorMessage != null) {
        DaftErrorState(
            title = daftString("kmp.settings.error"),
            message = state.errorMessage,
            retryLabel = daftString("kmp.common.dismiss"),
            onRetry = { onIntent(SettingsIntent.DismissStatus) },
        )
    } else if (state.statusMessage != null) {
        val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface2, shape)
                .border(1.dp, colors.accent, shape)
                .padding(start = DaftThemeTokens.spacing.s3),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(state.statusMessage, style = MaterialTheme.typography.bodySmall, color = colors.ink, modifier = Modifier.weight(1f))
            IconButton(onClick = { onIntent(SettingsIntent.DismissStatus) }) {
                Icon(DaftIcons.Close, contentDescription = daftString("kmp.common.dismiss"), tint = colors.muted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** One Settings section: a rail item on desktop, a drill-in list row (with hint and chevron) on phone. */
@Composable
private fun SettingsSectionRow(
    section: SettingsSection,
    selected: Boolean,
    showHint: Boolean,
    onClick: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (showHint) 56.dp else 48.dp)
            .clip(shape)
            .background(if (selected) colors.surface2 else Color.Transparent, shape)
            .daftFocusRing(shape)
            .selectable(selected = selected, role = if (showHint) Role.Button else Role.Tab, onClick = onClick)
            .padding(horizontal = DaftThemeTokens.spacing.s2, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                daftString(section.labelKey),
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) colors.accent else colors.ink,
                fontWeight = if (selected) FontWeight.Bold else null,
            )
            if (showHint) {
                Text(daftString(section.hintKey), style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 2)
            }
        }
        if (showHint) Icon(DaftIcons.ChevronRight, contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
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
                DaftSectionHeader(daftString("kmp.settings.vaultQuarantineWarning"))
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
                text = daftString("kmp.settings.vaultLine", mapOf("status" to state.vaultStatus.name, "n" to "${state.replacedArchiveCount}")),
                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                color = colors.muted,
            )
            if (state.npub.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DaftQrMatrix(matrix = remember(state.npub) { runCatching { qrModules(QrCode.qrMatrix(state.npub)) }.getOrNull() }, contentDescription = daftString("kmp.settings.publicKeyQrCode"), size = 128.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(daftString("kmp.settings.publicKeyNpub"), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                        Text(
                            text = state.npub,
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.line)
            Text(daftString("kmp.settings.exportEncryptedKeyNip"), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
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
                    placeholder = { Text(daftString("rider.passphrase"), color = colors.muted) },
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
                    Text(daftString("kmp.settings.export"))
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
                        Text(daftString("kmp.settings.clearFromScreen"), color = colors.ink)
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
                Text(daftString("rider.recoverAccount"), color = colors.ink)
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
            DaftSectionHeader(daftString("kmp.settings.encryptedDaftbackup"))
            Text(
                text = daftString(
                    "kmp.settings.folderLine",
                    mapOf(
                        "folder" to (state.backup.folderLabel ?: daftString("kmp.settings.notSelected")),
                        "schedule" to if (state.backup.enabled) {
                            daftString("kmp.settings.everyHours", mapOf("h" to "${state.backup.intervalHours}"))
                        } else {
                            daftString("kmp.settings.manual")
                        },
                    ),
                ),
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.muted,
            )
            state.backup.lastBackupAt?.let { at ->
                val local = kotlin.time.Instant.fromEpochMilliseconds(at).toLocalDateTime(TimeZone.currentSystemDefault()).toString()
                Text(
                    text = daftString("kmp.settings.lastBackup", mapOf("when" to local.replace('T', ' ').take(16))),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            }
            if (state.backup.enabled) {
                Text(
                    text = daftString(if (autoBackupPassphraseSet) "kmp.settings.autoBackupOn" else "kmp.settings.autoBackupPaused"),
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
                Text(daftString("kmp.settings.autoBackup"), style = MaterialTheme.typography.bodyMedium, color = colors.ink, modifier = Modifier.weight(1f))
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
                    Text(daftString("kmp.settings.exportBackup"), maxLines = 1)
                }
                OutlinedButton(onClick = onPickBackupFolder, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                    Text(daftString("kmp.settings.pickFolder"), color = colors.ink, maxLines = 1)
                }
                OutlinedButton(onClick = { passphraseMode = BackupPassphraseMode.IMPORT }, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
                    Text(daftString("backup.restoreBtn"), color = colors.ink, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SyncAndPhoneLinkSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            // Scanning a phone's code uses the one Scan QR button in the You header.
            DaftSectionHeader(title = daftString("kmp.settings.phoneLink"))
            val pairing = state.pairingInfo
            if (pairing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DaftQrMatrix(matrix = remember(pairing.uri) { runCatching { qrModules(QrCode.qrMatrix(pairing.uri)) }.getOrNull() }, contentDescription = daftString("kmp.settings.pairingQrCode"), size = 144.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(daftString("kmp.settings.verificationCode"), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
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
                    title = daftString("kmp.settings.pairingIdle"),
                    message = daftString("kmp.settings.startThePhonelinkHost"),
                    icon = DaftIcons.Sensors,
                )
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.settings.pairedN", mapOf("n" to "${state.pairedPhones.size}")))
            if (state.pairedPhones.isEmpty()) {
                Text(daftString("kmp.settings.noPairedPhonesOr"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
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
                            Text(daftString("devices.forget"), color = colors.danger)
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
            DaftSectionHeader(daftString("kmp.settings.pendingSignN", mapOf("n" to "${state.pendingSignRequests.size}")))
            if (state.pendingSignRequests.isEmpty()) {
                Text(
                    text = daftString("kmp.settings.incomingSigningRequestsAre"),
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
                    text = daftString("kmp.settings.claimMismatch"),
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
                Text(daftString("kmp.settings.reject"), color = colors.ink)
            }
            Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
            Button(
                onClick = onApprove,
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text(daftString("kmp.settings.approveSign"))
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
            DaftSectionHeader(daftString("connectors.garminTitle"))
            Text(
                text = daftString("kmp.settings.status", mapOf("s" to state.garmin.stateLabel)) + state.garmin.lastError?.let { " ($it)" }.orEmpty(),
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = if (state.garmin.connected) colors.goodFill else colors.muted,
            )
            OutlinedTextField(
                value = garminKey,
                onValueChange = { garminKey = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                placeholder = { Text(daftString("kmp.settings.sealedApiKeyNever"), color = colors.muted) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            ConnectorActionRow(
                onSave = {
                    onIntent(SettingsIntent.SaveGarminCredentials(garminKey))
                    garminKey = ""
                },
                onSyncNow = {
                    // A key still in the box is sealed first, so Sync now never runs without it.
                    if (garminKey.isNotBlank()) onIntent(SettingsIntent.SaveGarminCredentials(garminKey, thenSync = true))
                    else onIntent(SettingsIntent.SyncGarminNow)
                    garminKey = ""
                },
                canSync = state.garmin.connected || garminKey.isNotBlank(),
                status = state.garmin,
                connected = state.garmin.connected,
                serviceName = "Garmin",
                onClear = { onIntent(SettingsIntent.ClearGarminCredentials) },
            )
            if (state.garmin.connected) GarminHistoryBlock(state.garmin, onIntent)
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("intervals.icu")
            Text(
                text = daftString("kmp.settings.status", mapOf("s" to state.intervals.stateLabel)) + state.intervals.lastError?.let { " ($it)" }.orEmpty(),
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
                    placeholder = { Text(daftString("kmp.settings.apiKeySealed"), color = colors.muted) },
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
                    label = { Text(daftString("connectors.athleteId")) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
            }
            DaftSwitchRow(
                label = daftString("kmp.settings.twoWayPlanSync"),
                checked = state.intervals.twoWayPlanSync,
                onCheckedChange = { onIntent(SettingsIntent.ToggleIntervalsTwoWayPlanSync(it)) },
            )
            ConnectorActionRow(
                onSave = {
                    onIntent(SettingsIntent.SaveIntervalsCredentials(intervalsKey, intervalsAthlete))
                    intervalsKey = ""
                },
                onSyncNow = {
                    if (intervalsKey.isNotBlank()) onIntent(SettingsIntent.SaveIntervalsCredentials(intervalsKey, intervalsAthlete, thenSync = true))
                    else onIntent(SettingsIntent.SyncIntervalsNow)
                    intervalsKey = ""
                },
                canSync = state.intervals.connected || intervalsKey.isNotBlank(),
                status = state.intervals,
                connected = state.intervals.connected,
                serviceName = "intervals.icu",
                onClear = { onIntent(SettingsIntent.ClearIntervalsCredentials) },
            )
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = daftString("kmp.settings.localAiAccessMcp"),
                trailing = {
                    if (state.aiAccessAvailable) {
                        DaftPillToggle(daftString("kmp.settings.newGrant"), false, { onIntent(SettingsIntent.OpenCreateAiGrantDialog) }, icon = DaftIcons.Add)
                    }
                },
            )
            if (!state.aiAccessAvailable) {
                Text(
                    text = daftString("kmp.settings.localUnixSocketAi"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            } else if (state.aiGrants.isEmpty()) {
                Text(daftString("kmp.settings.noActiveAiGrants"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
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
                            Text(daftString("computers.revoke"), color = colors.danger)
                        }
                    }
                    if (idx < state.aiGrants.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

/** Older Garmin history (Capacitor layout): how far back, Get history, and how far it got. */
@Composable
private fun GarminHistoryBlock(status: ConnectorUiStatus, onIntent: (SettingsIntent) -> Unit) {
    val colors = DaftThemeTokens.colors
    val h = status.history
    var range by remember(h.range) { mutableStateOf(h.range) }
    val ranges = listOf("3m", "6m", "1y", "2y", "all")
    val labels = ranges.associateWith { daftString("connectors.history.$it") }
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
        Text(daftString("connectors.historyHint"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2), verticalAlignment = Alignment.CenterVertically) {
            DaftChipSelect(
                options = ranges,
                selected = range,
                onSelect = { range = it },
                labelOf = { labels.getValue(it) },
                contentDescription = daftString("connectors.historyLabel"),
            )
            OutlinedButton(
                onClick = { onIntent(SettingsIntent.GetGarminHistory(range)) },
                enabled = !status.syncing,
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                border = BorderStroke(1.dp, colors.borderControl),
            ) { Text(daftString("connectors.historyGet"), color = colors.ink) }
        }
        val health = h.healthOldest
        val activities = h.activitiesOldest
        if (health != null && activities != null) {
            val line = when {
                h.from != null && h.done -> daftString("connectors.historyDone", mapOf("health" to health, "activities" to activities))
                h.from != null -> daftString("connectors.historyBusy", mapOf("health" to health, "from" to h.from))
                else -> daftString("connectors.historyNow", mapOf("health" to health, "activities" to activities))
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
    }
}

/** Connector actions: Sync now is the primary action; destructive Clear sits behind an overflow menu with confirm. */
@Composable
private fun ConnectorActionRow(
    onSave: () -> Unit,
    onSyncNow: () -> Unit,
    connected: Boolean,
    serviceName: String,
    onClear: () -> Unit,
    canSync: Boolean = connected,
    status: ConnectorUiStatus = ConnectorUiStatus(),
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Capacitor order: Save key, then Sync now.
        OutlinedButton(onClick = onSave, shape = shape, border = BorderStroke(1.dp, colors.borderControl)) {
            Text(daftString("kmp.settings.saveSealed"), color = colors.ink)
        }
        Button(
            onClick = onSyncNow,
            enabled = canSync && !status.syncing,
            shape = shape,
            colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
        ) {
            Text(daftString("rider.syncNow"))
        }
        Spacer(Modifier.weight(1f))
        if (connected) {
            DaftOverflowMenu(
                contentDescription = daftString("kmp.settings.connectorMore", mapOf("service" to serviceName)),
                items = listOf(
                    DaftMenuItem(
                        label = daftString("kmp.settings.clearSignIn"),
                        destructive = true,
                        confirm = DaftConfirm(
                            title = daftString("kmp.settings.clearSignInTitle", mapOf("service" to serviceName)),
                            message = daftString("kmp.settings.clearSignInMessage"),
                            confirmLabel = daftString("kmp.settings.clearSignIn"),
                            dismissLabel = daftString("common.cancel"),
                        ),
                        onClick = onClear,
                    ),
                ),
            )
        }
    }
    // The result shows right under the buttons, not only in the banner at the top of the section.
    val line = when {
        status.syncing -> daftString("connectors.syncing")
        status.lastError != null -> status.lastError
        else -> status.lastResult
    }
    if (line != null) {
        Text(
            line,
            style = MaterialTheme.typography.bodySmall,
            color = if (!status.syncing && status.lastError != null) colors.danger else colors.muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharingAndBackgroundSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onOpenExternalUri: (String) -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var relayInput by remember { mutableStateOf("") }
    var blossomInput by remember { mutableStateOf("") }

    // Who sees what (audience, 16 categories, trim, privacy zones) lives in the Privacy editor of the You tab.
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.sharingPrivacy"))
            Text(daftString("kmp.privacy.lead"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            Text(
                daftString("kmp.privacy.zonesCount", mapOf("n" to state.shareSettings.zones.size)),
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.muted,
            )
            Button(
                onClick = onOpenPrivacy,
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text(daftString("kmp.privacy.open"))
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.settings.relaysNip65Blossom"))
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
                    Text(daftString("bikes.add"))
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
                        Icon(DaftIcons.Delete, contentDescription = daftString("common.remove"), tint = colors.muted, modifier = Modifier.size(16.dp))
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
                    Text(daftString("bikes.add"))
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
                        Icon(DaftIcons.Delete, contentDescription = daftString("common.remove"), tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            DaftSwitchRow(
                label = daftString("kmp.settings.onlyMyHosts"),
                checked = state.onlyMyHosts,
                onCheckedChange = { onIntent(SettingsIntent.SetOnlyMyHosts(it)) },
            )
            DaftSwitchRow(
                label = daftString("kmp.settings.peerRelays"),
                checked = state.peerRelaysEnabled,
                onCheckedChange = { onIntent(SettingsIntent.SetPeerRelaysEnabled(it)) },
            )
        }
    }

}

/**
 * The rider views that sit under You in the Capacitor app (Profile & Thresholds, Equipment, Athletes on
 * this device). Their state lives in [SettingsController], so the You page renders them from here.
 */
@Composable
fun SettingsYouView(
    controller: SettingsController,
    view: YouSettingsView,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    SettingsYouViewContent(state, view, { controller.dispatch(it, scope) }, modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsYouViewContent(
    state: SettingsUiState,
    view: YouSettingsView,
    onIntent: (SettingsIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var ftpText by remember(state.profile.ftp) { mutableStateOf(state.profile.ftp.toInt().toString()) }
    var wprimeText by remember(state.profile.wprime) { mutableStateOf(state.profile.wprime.toInt().toString()) }
    val units = LocalDaftUnits.current
    val shownWeight = ((units.ofKg(state.profile.weightKg) * 10).roundToInt() / 10.0).toString()
    var weightText by remember(shownWeight) { mutableStateOf(shownWeight) }


    if (state.gearEditor.isOpen) {
        GearEditorDialog(
            editor = state.gearEditor,
            onUpdate = { onIntent(SettingsIntent.UpdateGearEditor(it)) },
            onSave = { onIntent(SettingsIntent.SaveGearItem) },
            onDismiss = { onIntent(SettingsIntent.DismissGearEditor) },
        )
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        SettingsStatusBanner(state, onIntent)
        when (view) {
            YouSettingsView.PROFILE -> {
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("rider.athleteMetrics"))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = ftpText, onValueChange = { ftpText = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text(daftString("kmp.settings.ftpW")) })
                OutlinedTextField(value = wprimeText, onValueChange = { wprimeText = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text(daftString("kmp.settings.wprimeJ")) })
                OutlinedTextField(value = weightText, onValueChange = { weightText = it }, modifier = Modifier.weight(1f), singleLine = true, label = { Text(daftString("kmp.settings.weightKg", mapOf("unit" to units.weight))) })
            }
            Button(
                onClick = {
                    onIntent(
                        SettingsIntent.SaveProfile(
                            state.profile.copy(
                                ftp = ftpText.toDoubleOrNull() ?: state.profile.ftp,
                                wprime = wprimeText.toDoubleOrNull() ?: state.profile.wprime,
                                // Untouched, the stored weight stays exactly as it is, whatever unit it is shown in.
                                weightKg = weightText.replace(',', '.').toDoubleOrNull()?.takeIf { weightText != shownWeight }?.let(units::toKg)
                                    ?: state.profile.weightKg,
                            ),
                        ),
                    )
                },
                shape = shape,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text(daftString("rider.saveMetrics"))
            }
        }
    }
    ThresholdsCard(state.profile) { onIntent(SettingsIntent.SaveProfile(it)) }
            }
            YouSettingsView.EQUIPMENT -> {
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = daftString("kmp.settings.bikesShoes"),
                trailing = {
                    val addLabel = daftString("bikes.add")
                    val addGear = daftString("kmp.settings.addGear")
                    DaftOverflowMenu(
                        items = listOf(
                            DaftMenuItem(daftString("bikes.addBike"), icon = DaftIcons.Add) { onIntent(SettingsIntent.OpenGearEditor(isBike = true)) },
                            DaftMenuItem(daftString("shoes.addShoe"), icon = DaftIcons.Add) { onIntent(SettingsIntent.OpenGearEditor(isBike = false)) },
                        ),
                        contentDescription = addGear,
                        anchor = { open ->
                            TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp).daftFocusRing().semantics { contentDescription = addGear }) {
                                Icon(DaftIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(addLabel)
                            }
                        },
                    )
                },
            )
            state.bikes.forEach { bike ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).clickable { onIntent(SettingsIntent.OpenGearEditor(true, bike.id)) }) {
                        Text(
                            text = if (bike.isDefault) daftString("kmp.settings.defaultSuffix", mapOf("name" to bike.name)) else bike.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.ink,
                        )
                        Text(
                            text = daftString("kmp.settings.bikeLine", mapOf("type" to bike.type, "distance" to (bike.serviceKm?.let { "${units.ofKm(it).roundToInt()} ${units.distance}" } ?: "--"))),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                    IconButton(onClick = { onIntent(SettingsIntent.DeleteBike(bike.id)) }) {
                        Icon(DaftIcons.Delete, contentDescription = daftString("kmp.settings.deleteBike"), tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (state.bikes.isNotEmpty() && state.shoes.isNotEmpty()) HorizontalDivider(color = colors.line)
            state.shoes.forEach { shoe ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).clickable { onIntent(SettingsIntent.OpenGearEditor(false, shoe.id)) }) {
                        Text(
                            text = if (shoe.isDefault) daftString("kmp.settings.defaultSuffix", mapOf("name" to shoe.name)) else shoe.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.ink,
                        )
                        Text(
                            text = daftString("kmp.settings.shoeLine", mapOf("brand" to (shoe.brand ?: daftString("kmp.settings.running")), "distance" to "${units.ofMeters(shoe.retireMeters).roundToInt()} ${units.distance}")),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                    IconButton(onClick = { onIntent(SettingsIntent.DeleteShoe(shoe.id)) }) {
                        Icon(DaftIcons.Delete, contentDescription = daftString("kmp.settings.deleteShoe"), tint = colors.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val behaviour = state.rideBehaviour
    val metric = daftString("kmp.units.metric")
    val imperial = daftString("kmp.units.imperial")
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.settings.languageTheme"))
            val languageLabel = daftString("settings.language")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(languageLabel, style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                DaftChipSelect(
                    options = DaftLocale.entries,
                    selected = state.locale,
                    onSelect = { onIntent(SettingsIntent.SelectLocale(it)) },
                    labelOf = { it.label },
                    contentDescription = languageLabel,
                )
            }
            val themeLabels = mapOf(
                DaftThemeMode.DARK to daftString("setup.theme.dark"),
                DaftThemeMode.LIGHT to daftString("setup.theme.light"),
                DaftThemeMode.SYSTEM to daftString("kmp.theme.system"),
                DaftThemeMode.OUTDOOR to daftString("kmp.theme.outdoor"),
            )
            DaftSegmentedControl(
                options = DaftThemeMode.entries,
                selected = state.themeMode,
                onSelect = { onIntent(SettingsIntent.SelectThemeMode(it)) },
                labelOf = { themeLabels.getValue(it) },
                modifier = Modifier.fillMaxWidth(),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsController.SEED_COLOR_PRESETS.forEach { (label, argb) ->
                    val isSelected = state.seedColorArgb == argb
                    // The pill stays slim; its 48dp touch box is real layout so rows of pills never share a hitbox.
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .daftFocusRing(RoundedCornerShape(DaftThemeTokens.radii.pill))
                            .selectable(selected = isSelected, role = Role.RadioButton) { onIntent(SettingsIntent.SelectSeedColor(argb)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(DaftThemeTokens.radii.pill))
                                .border(if (isSelected) 2.dp else 1.dp, if (isSelected) colors.accent else colors.borderControl, RoundedCornerShape(DaftThemeTokens.radii.pill))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(modifier = Modifier.size(14.dp).clip(CircleShape).background(Color(argb)), contentAlignment = Alignment.Center) {
                                if (isSelected) Icon(DaftIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                            }
                            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.ink)
                        }
                    }
                }
            }
        }
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            val sports = LocalSportsChoice.current
            val saveSports = LocalSportsChoiceChange.current
            val sportLabels = SportsChoice.entries.associateWith { daftString(it.labelKey) }
            SettingRow(daftString("settings.sports")) {
                DaftChipSelect(
                    options = SportsChoice.entries,
                    selected = sports,
                    onSelect = saveSports,
                    labelOf = { sportLabels.getValue(it) },
                    contentDescription = daftString("settings.sports"),
                )
            }
            SettingRow(daftString("settings.units")) {
                DaftSegmentedControl(
                    options = listOf("metric", "imperial"),
                    selected = if (behaviour.units == "imperial") "imperial" else "metric",
                    onSelect = { onIntent(SettingsIntent.UpdateRideBehaviour(behaviour.copy(units = it))) },
                    labelOf = { if (it == "imperial") imperial else metric },
                    modifier = Modifier.width(220.dp),
                )
            }
        }
    }
    MapSettingsCard(state, onIntent)
}

@Composable
private fun NotificationsSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("notify.title"))
            DaftSwitchRow(
                label = daftString("bg.title"),
                checked = state.bgSettings.on,
                onCheckedChange = { onIntent(SettingsIntent.UpdateBackgroundSettings(state.bgSettings.copy(on = it))) },
            )
            DaftSwitchRow(
                label = daftString("notify.title"),
                checked = state.notificationsEnabled,
                onCheckedChange = { onIntent(SettingsIntent.SetNotificationsEnabled(it)) },
            )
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

/** Devices & sync starts with the sensors: the Devices screen holds pairing, roles and Power Match. */
@Composable
private fun SensorsCard(onOpenDevices: () -> Unit) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.sensors"))
            SettingRow(daftString("kmp.settings.sensorsHint")) {
                TextButton(onClick = onOpenDevices, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(daftString("kmp.settings.openDevices"), color = colors.accent)
                }
            }
        }
    }
}

@Composable
private fun AboutSection(appVersion: String, onShowWelcome: () -> Unit, onSetUpAgain: () -> Unit) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.about"))
            Text(
                daftString("kmp.settings.version", mapOf("v" to appVersion.ifBlank { "—" })),
                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                color = colors.ink,
            )
            TextButton(onClick = onSetUpAgain, modifier = Modifier.heightIn(min = 48.dp)) { Text(daftString("setup.again")) }
            TextButton(onClick = onShowWelcome, modifier = Modifier.heightIn(min = 48.dp)) { Text(daftString("rider.showWelcome")) }
        }
    }
}

@Composable
private fun RideAndVoiceSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    coachVoices: List<CoachVoiceOption>,
    onPreviewVoice: (text: String, voiceId: String, tone: Int) -> Unit,
    onOpenDevices: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val behaviour = state.rideBehaviour
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("settings.rideBehaviour"))
            // Power Match has a single switch, in Devices; Settings only links to it.
            Column(Modifier.fillMaxWidth()) {
                SettingRow(daftString("settings.powerMatch")) {
                    TextButton(onClick = onOpenDevices, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(daftString("kmp.settings.openDevices"), color = colors.accent)
                    }
                }
                Text(daftString("kmp.settings.powerMatchInDevices"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            val save: (RideBehaviourState) -> Unit = { onIntent(SettingsIntent.UpdateRideBehaviour(it)) }
            Column(Modifier.fillMaxWidth()) {
                val partnerLabels = mapOf(
                    "best" to daftString("settings.partnerYourBest"),
                    "steady" to daftString("settings.partnerSteady"),
                    "off" to daftString("common.off"),
                )
                SettingRow(daftString("settings.virtualPartner")) {
                    DaftChipSelect(partnerLabels.keys.toList(), behaviour.partnerMode, { save(behaviour.copy(partnerMode = it)) }, partnerLabels::getValue, daftString("settings.virtualPartner"))
                }
                if (behaviour.partnerMode == "steady") {
                    val units = LocalDaftUnits.current
                    val setSpeed: (Double) -> Unit = { save(behaviour.copy(partnerSpeedKmh = units.toKm(it))) }
                    val speed = units.ofKm(behaviour.partnerSpeedKmh)
                    DaftTargetStepper(
                        value = speed,
                        unit = units.speed,
                        stepLabel = "1 ${units.speed}",
                        onStep = { setSpeed(speed + it) },
                        onSet = setSpeed,
                        modifier = Modifier.widthIn(max = 260.dp),
                        label = daftString("settings.partnerSpeedAria"),
                    )
                }
                Text(daftString("settings.virtualPartnerHint"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
            val off = daftString("common.off")
            SettingRow(daftString("settings.fuellingReminder")) {
                DaftChipSelect(Fuelling.REMINDER_INTERVALS, behaviour.fuelReminderMin, { save(behaviour.copy(fuelReminderMin = it)) }, { if (it == 0) off else "$it min" }, daftString("settings.fuellingReminder"))
            }
        }
    }
    VoiceCoachSettings(
        behaviour = behaviour,
        voices = coachVoices,
        onChange = { onIntent(SettingsIntent.UpdateRideBehaviour(it)) },
        onPreview = onPreviewVoice,
    )
}
