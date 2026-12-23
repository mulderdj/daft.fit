package fit.daft.feature.settings

import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.DaftTone
import fit.daft.ui.designsystem.DaftGroupRow
import fit.daft.ui.designsystem.DaftGroupGap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftPalette
import fit.daft.ui.designsystem.DaftFold
import fit.daft.ui.designsystem.DaftQrMatrix
import fit.daft.ui.designsystem.qrModules
import fit.daft.protocol.grading.QrCode
import kotlin.math.roundToInt
import fit.daft.ui.designsystem.LocalDaftUnits
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.text.font.FontWeight
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.daftFocusRing
import androidx.compose.ui.semantics.contentDescription
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledTonalButton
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
import fit.daft.ui.designsystem.DaftCard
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
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.OnBack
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
    backupActions: BackupActions? = null,
    /** Above Account & backup: the notice that the account key is locked. */
    accountNotice: @Composable () -> Unit = {},
    onColourFromPicture: (suspend () -> Long?)? = null,
    /** The colour of the phone's wallpaper, where the phone gives one. */
    wallpaperColour: Long? = null,
    onSwitchRider: (String) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    onOpenExternalUri: (String) -> Unit = {},
    coachVoices: List<CoachVoiceOption> = emptyList(),
    onPreviewVoice: (text: String, voiceId: String, tone: Int) -> Unit = { _, _, _ -> },
    onOpenDevices: () -> Unit = {},
    sharingContent: @Composable () -> Unit = {},
    phoneContent: @Composable () -> Unit = {},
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
        backupActions = backupActions,
        accountNotice = accountNotice,
        onColourFromPicture = onColourFromPicture,
        wallpaperColour = wallpaperColour,
        onSwitchRider = onSwitchRider,
        onScanQrRequest = onScanQrRequest,
        onOpenExternalUri = onOpenExternalUri,
        coachVoices = coachVoices,
        onPreviewVoice = onPreviewVoice,
        onOpenDevices = onOpenDevices,
        sharingContent = sharingContent,
        phoneContent = phoneContent,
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
    backupActions: BackupActions? = null,
    /** Above Account & backup: the notice that the account key is locked. */
    accountNotice: @Composable () -> Unit = {},
    onColourFromPicture: (suspend () -> Long?)? = null,
    /** The colour of the phone's wallpaper, where the phone gives one. */
    wallpaperColour: Long? = null,
    onSwitchRider: (String) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    onOpenExternalUri: (String) -> Unit = {},
    coachVoices: List<CoachVoiceOption> = emptyList(),
    onPreviewVoice: (text: String, voiceId: String, tone: Int) -> Unit = { _, _, _ -> },
    onOpenDevices: () -> Unit = {},
    sharingContent: @Composable () -> Unit = {},
    phoneContent: @Composable () -> Unit = {},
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
            connectCommand = state.aiConnectCommand,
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

    val pad = if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4
    val body: @Composable () -> Unit = {
        SettingsStatusBanner(state, onIntent)
        when (state.activeSection) {
            SettingsSection.CONNECTORS -> ConnectorsAndAiSection(state, onIntent)
            SettingsSection.DEVICES -> {
                SensorsCard(onOpenDevices)
                phoneContent()
            }
            SettingsSection.RIDE -> RideAndVoiceSection(state, onIntent, coachVoices, onPreviewVoice, onOpenDevices)
            SettingsSection.NOTIFICATIONS -> NotificationsSection(state, onIntent)
            SettingsSection.SHARING -> sharingContent()
            SettingsSection.ACCOUNT -> {
                accountNotice()
                AccountAndBackupsSection(state, onIntent, backupActions)
            }
            SettingsSection.APPEARANCE -> AppearanceSection(state, onIntent, onColourFromPicture, wallpaperColour)
            SettingsSection.STORAGE -> storageContent()
            SettingsSection.ABOUT -> AboutSection(appVersion, onShowWelcome, onSetUpAgain)
        }
    }

    if (!isCompact) {
        // Desktop / tablet: section rail on the left, the chosen section in a content pane.
        Row(modifier = modifier.fillMaxSize().background(colors.bg)) {
            Column(
                modifier = Modifier.width(240.dp).fillMaxHeight().verticalScroll(rememberScrollState()).daftPageInsets().padding(pad),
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
                            onClick = { onIntent(SettingsIntent.SelectSection(section)) },
                        )
                    }
                }
            }
            VerticalDivider(color = colors.line)
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).daftPageInsets().padding(pad)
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
            modifier = modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).daftPageInsets().padding(pad),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                headerLeading?.invoke()
                Text(daftString("nav.settings"), style = MaterialTheme.typography.titleLarge, color = colors.ink)
            }
            SettingsStatusBanner(state, onIntent)
            Column(verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
                SettingsSection.entries.forEachIndexed { i, section ->
                    DaftGroupRow(daftString(section.labelKey), daftString(section.hintKey), section.icon, i, SettingsSection.entries.size, onClick = { onIntent(SettingsIntent.SelectSection(section)) })
                }
            }
        }
    } else {
        OnBack { onIntent(SettingsIntent.CloseSection) }
        Column(
            modifier = modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).daftPageInsets().padding(pad),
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
    onClick: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val tone = if (selected) colors.tone(colors.accent) else DaftTone(Color.Transparent, colors.ink)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(tone.container)
            .daftFocusRing(CircleShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(section.icon, contentDescription = null, tint = tone.content, modifier = Modifier.size(20.dp))
        Text(
            daftString(section.labelKey),
            style = MaterialTheme.typography.titleSmall,
            color = tone.content,
            fontWeight = if (selected) FontWeight.Bold else null,
        )
    }
}

private val SettingsSection.icon: ImageVector
    get() = when (this) {
        SettingsSection.CONNECTORS -> DaftIcons.Share
        SettingsSection.DEVICES -> DaftIcons.Bluetooth
        SettingsSection.RIDE -> DaftIcons.DirectionsBike
        SettingsSection.NOTIFICATIONS -> DaftIcons.ChatBubble
        SettingsSection.SHARING -> DaftIcons.Lock
        SettingsSection.ACCOUNT -> DaftIcons.Save
        SettingsSection.APPEARANCE -> DaftIcons.Edit
        SettingsSection.STORAGE -> DaftIcons.Memory
        SettingsSection.ABOUT -> DaftIcons.Description
    }

@Composable
private fun AccountAndBackupsSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    backupActions: BackupActions?,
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
                    text = daftString("kmp.settings.quarantined", mapOf("n" to state.quarantinedKeys.size)),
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
                style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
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
                        Text(daftString("kmp.settings.publicKeyNpub"), style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted)
                        Text(
                            text = state.npub,
                            style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                            color = colors.ink,
                        )
                    }
                }
            }

            HorizontalDivider(color = colors.line)
            Text(daftString("kmp.settings.exportEncryptedKeyNip"), style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted)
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
                        style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                        color = colors.ink,
                    )
                    FilledTonalButton(
                        onClick = { onIntent(SettingsIntent.DismissExportedKey) },
                    ) {
                        Text(daftString("kmp.settings.clearFromScreen"), color = colors.ink)
                    }
                }
            }

            FilledTonalButton(
                onClick = { onIntent(SettingsIntent.OpenRecoverDialog) },
            ) {
                Icon(DaftIcons.LockOpen, contentDescription = null, tint = colors.ink, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(daftString("rider.recoverAccount"), color = colors.ink)
            }
        }
    }

    if (backupActions != null) {
        BackupPanel(state.backup, backupActions, onEvery = { onIntent(SettingsIntent.SetBackupEvery(it)) })
    }
}

@Composable
private fun ConnectorsAndAiSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    var removing by remember { mutableStateOf<AiAccessGrant?>(null) }
    removing?.let { grant ->
        DaftDialog(
            title = daftString("aiAccess.removeTitle"),
            onDismissRequest = { removing = null },
            confirmLabel = daftString("aiAccess.remove"),
            onConfirm = {
                removing = null
                onIntent(SettingsIntent.RevokeAiGrant(grant.id))
            },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) { Text(daftString("aiAccess.removeMessage", mapOf("name" to grant.name)), color = colors.ink) }
    }
    GarminCard(state.garmin, onIntent)
    IntervalsCard(state.intervals, onIntent)
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = daftString("aiAccess.title"),
                trailing = {
                    if (state.aiAccessAvailable) {
                        DaftPillToggle(daftString("aiAccess.newKey"), false, { onIntent(SettingsIntent.OpenCreateAiGrantDialog) }, icon = DaftIcons.Add)
                    }
                },
            )
            if (state.aiAccessAvailable) Text(daftString("aiAccess.note"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            if (!state.aiAccessAvailable) {
                Text(
                    text = daftString("kmp.settings.localUnixSocketAi"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.muted,
                )
            } else if (state.aiGrants.isEmpty()) {
                Text(daftString("aiAccess.none"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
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
                                text = "${grant.prefix}...  |  ${grant.scopes.joinToString(", ")}",
                                style = DaftNumericStyles.label(DaftThemeTokens.labelFont),
                                color = colors.muted,
                            )
                        }
                        OutlinedButton(
                            onClick = { removing = grant },
                            border = BorderStroke(1.dp, colors.danger),
                        ) {
                            Text(daftString("aiAccess.remove"), color = colors.danger)
                        }
                    }
                    if (idx < state.aiGrants.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

/**
 * Profile & Thresholds, a rider view that sits under You in the Capacitor app. Its state lives in
 * [SettingsController], so the You page renders it from here.
 */
@Composable
fun SettingsYouView(
    controller: SettingsController,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()
    SettingsYouViewContent(state, { controller.dispatch(it, scope) }, modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsYouViewContent(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    var ftpText by remember(state.profile.ftp) { mutableStateOf(state.profile.ftp.toInt().toString()) }
    var wprimeText by remember(state.profile.wprime) { mutableStateOf(state.profile.wprime.toInt().toString()) }
    val units = LocalDaftUnits.current
    val shownWeight = ((units.ofKg(state.profile.weightKg) * 10).roundToInt() / 10.0).toString()
    var weightText by remember(shownWeight) { mutableStateOf(shownWeight) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
        SettingsStatusBanner(state, onIntent)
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
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
            ) {
                Text(daftString("rider.saveMetrics"))
            }
        }
    }
    ThresholdsCard(state.profile) { onIntent(SettingsIntent.SaveProfile(it)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSection(
    state: SettingsUiState,
    onIntent: (SettingsIntent) -> Unit,
    onColourFromPicture: (suspend () -> Long?)?,
    wallpaperColour: Long?,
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
    // The palette and the maps are Advanced in the web app too.
    DaftCard {
        DaftFold(daftString("settings.advanced"), startOpen = state.palette == DaftPalette.MATERIAL) {
            PaletteSettings(state, onIntent, onColourFromPicture, wallpaperColour)
            MapSettings(state, onIntent)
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
                style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
                color = colors.ink,
            )
            listOf("settings.aboutLead", "kmp.settings.aboutDetail", "settings.aboutLicense").forEach { SettingHint(daftString(it)) }
            DaftFold(daftString("common.privacy")) {
                listOf("device", "key", "servers", "other").forEach { SettingHint(daftString("kmp.privacy.$it")) }
            }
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
    val save: (RideBehaviourState) -> Unit = { onIntent(SettingsIntent.UpdateRideBehaviour(it)) }
    RideBehaviourCard(behaviour, save, onOpenDevices)
    VoiceCoachSettings(
        behaviour = behaviour,
        voices = coachVoices,
        onChange = save,
        onPreview = onPreviewVoice,
    )
}
