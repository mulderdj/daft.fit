package fit.daft.feature.social

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.TextButton
import fit.daft.ui.designsystem.daftFocusRing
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.sync.social.ClubTrust
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.LocalSportsChoice
import fit.daft.ui.designsystem.DaftEmptyState
import fit.daft.ui.designsystem.DaftErrorState
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch

/**
 * Stateful Social / You entry point backed by [SocialController].
 * Exposes all cross-screen and platform picker actions as pure callbacks.
 */
@Composable
fun SocialScreen(
    controller: SocialController,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onScanQrRequest: () -> Unit = {},
    extraTabs: List<YouExtraTab> = emptyList(),
    selectedExtraTab: String? = null,
    onSelectExtraTab: (String?) -> Unit = {},
    tabs: List<SocialTab> = SocialTab.entries,
    header: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()

    SocialContent(
        state = state,
        windowSizeClass = windowSizeClass,
        onIntent = { intent -> scope.launch { controller.handle(intent) } },
        onScanQrRequest = onScanQrRequest,
        extraTabs = extraTabs,
        selectedExtraTab = selectedExtraTab,
        onSelectExtraTab = onSelectExtraTab,
        tabs = tabs,
        header = header,
        modifier = modifier,
    )
}

/**
 * A tab the app shell adds to the You tab row after the social tabs (Settings), so
 * `:feature:social` never depends on the feature that draws it. [content] scrolls by itself.
 */
data class YouExtraTab(val id: String, val label: String, val content: @Composable () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocialContent(
    state: SocialUiState,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onIntent: (SocialIntent) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    extraTabs: List<YouExtraTab> = emptyList(),
    selectedExtraTab: String? = null,
    onSelectExtraTab: (String?) -> Unit = {},
    tabs: List<SocialTab> = SocialTab.entries,
    header: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val isCompact = windowSizeClass == DaftWindowSizeClass.COMPACT

    if (state.pendingDeepLink != null) {
        DeepLinkPreviewDialog(
            preview = state.pendingDeepLink,
            onCancel = { onIntent(SocialIntent.CancelPendingDeepLink) },
            onConfirm = { onIntent(SocialIntent.ConfirmPendingDeepLink) },
        )
    }

    val pad = if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4
    val extra = extraTabs.firstOrNull { it.id == selectedExtraTab }
    Column(modifier = modifier.fillMaxSize().background(colors.bg)) {
        // Header: the app shell can put its own (a You view with Back) in place of this one.
        if (header != null) {
            header()
        } else {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = pad, end = pad, top = pad),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = daftString("nav.you"),
                        style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                        color = colors.ink,
                    )
                    if (state.myNpub.isNotBlank()) {
                        Text(
                            text = "${state.myNpub.take(16)}...${state.myNpub.takeLast(6)}",
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                    }
                }
                // The one Scan QR entry for You (follows, circle invites, phone link): a labelled icon button.
                TextButton(onClick = onScanQrRequest, modifier = Modifier.heightIn(min = 48.dp).daftFocusRing()) {
                    Icon(DaftIcons.QrScan, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(daftString("kmp.you.scanQr"), color = colors.accent)
                }
            }
        }

        // Scrollable tab row with indicator: the social tabs, then the app's extra tabs (Settings).
        val selectedIndex = if (extra != null) tabs.size + extraTabs.indexOf(extra) else tabs.indexOf(state.activeTab).coerceAtLeast(0)
        if (tabs.size + extraTabs.size > 1) PrimaryScrollableTabRow(
            selectedTabIndex = selectedIndex,
            edgePadding = pad,
            containerColor = colors.bg,
            contentColor = colors.ink,
            indicator = {
                TabRowDefaults.PrimaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(selectedIndex, matchContentSize = true),
                    color = colors.accent,
                    width = Dp.Unspecified,
                )
            },
            divider = { HorizontalDivider(color = colors.line) },
        ) {
            tabs.forEach { tab ->
                val sel = extra == null && state.activeTab == tab
                Tab(
                    selected = sel,
                    onClick = {
                        onSelectExtraTab(null)
                        onIntent(SocialIntent.SelectTab(tab))
                    },
                    text = { Text(tab.text(), fontWeight = if (sel) FontWeight.Bold else null) },
                    selectedContentColor = colors.accent,
                    unselectedContentColor = colors.muted,
                )
            }
            extraTabs.forEach { t ->
                val sel = extra == t
                Tab(
                    selected = sel,
                    onClick = { onSelectExtraTab(t.id) },
                    text = { Text(t.label, fontWeight = if (sel) FontWeight.Bold else null) },
                    selectedContentColor = colors.accent,
                    unselectedContentColor = colors.muted,
                )
            }
        }

        if (extra != null) {
            Box(Modifier.weight(1f).fillMaxWidth()) { extra.content() }
            return@Column
        }

    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(pad)
            .wrapContentWidth(Alignment.Start)
            .widthIn(max = DaftThemeTokens.sizes.formMax),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        if (state.errorMessage != null) {
            DaftErrorState(
                title = daftString("kmp.social.actionFailed"),
                message = state.errorMessage,
                retryLabel = daftString("kmp.common.dismiss"),
                onRetry = { onIntent(SocialIntent.DismissStatus) },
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
                Text(state.statusMessage, style = MaterialTheme.typography.bodySmall, color = colors.ink)
                IconButton(onClick = { onIntent(SocialIntent.DismissStatus) }) {
                    Icon(DaftIcons.Close, contentDescription = daftString("kmp.common.dismiss"), tint = colors.muted, modifier = Modifier.size(16.dp))
                }
            }
        }

        when (state.activeTab) {
            SocialTab.CHALLENGES -> ChallengesTab(state)
            SocialTab.STUDIO -> StudioTab(state, onIntent)
            SocialTab.CLUBS -> ClubsTab(state, onIntent)
        }
    }
    }
}

@Composable
private fun ChallengesTab(state: SocialUiState) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.social.challengesStandings"))
            if (state.challenges.isEmpty()) {
                DaftEmptyState(
                    title = daftString("kmp.social.noActiveChallenges"),
                    message = daftString("kmp.social.openADaftfitChallenge"),
                    icon = DaftIcons.StarFill,
                )
            } else {
                state.challenges.forEachIndexed { idx, item ->
                    val tierColor = when (item.trustTier) {
                        ClubTrust.CURATED -> colors.goodFill
                        ClubTrust.PEER_WITNESSED -> colors.accent
                        ClubTrust.PERSONAL -> colors.muted
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(item.challenge.rules.title, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            Box(
                                modifier = Modifier
                                    .background(colors.recessed, shape)
                                    .border(1.dp, tierColor, shape)
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = item.trustTier.name,
                                    style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                    color = tierColor,
                                )
                            }
                        }
                        Text(
                            text = "${item.challenge.rules.sport.uppercase()}  |  Tier: ${item.challenge.rules.tier}",
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                        if (item.lastGradeMedal != null || item.effortSummary != null) {
                            Text(
                                text = item.effortSummary ?: "Award: ${item.lastGradeMedal}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.ink,
                            )
                        }
                        if (item.witnessStatus != null) {
                            Text(
                                text = "Witness: ${item.witnessStatus}",
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.accent,
                            )
                        }
                    }
                    if (idx < state.challenges.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

@Composable
private fun StudioTab(
    state: SocialUiState,
    onIntent: (SocialIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val d = state.studioDraft
    val sport = if (LocalSportsChoice.current.cycling) "cycling" else "running"
    LaunchedEffect(sport) { if (sport != d.sport) onIntent(SocialIntent.UpdateStudioDraft { it.copy(sport = sport) }) }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.social.challengeStudioBuilder"))
            OutlinedTextField(
                value = d.title,
                onValueChange = { v -> onIntent(SocialIntent.UpdateStudioDraft { it.copy(title = v) }) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(daftString("kmp.social.challengeTitle")) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                OutlinedTextField(
                    value = d.targetValue,
                    onValueChange = { v -> onIntent(SocialIntent.UpdateStudioDraft { it.copy(targetValue = v) }) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(daftString("ride.target")) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                OutlinedTextField(
                    value = d.durationSec,
                    onValueChange = { v -> onIntent(SocialIntent.UpdateStudioDraft { it.copy(durationSec = v) }) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text(daftString("kmp.social.durationS")) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
            }
            OutlinedTextField(
                value = d.noteText,
                onValueChange = { v -> onIntent(SocialIntent.UpdateStudioDraft { it.copy(noteText = v) }) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                label = { Text(daftString("kmp.social.note")) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            if (d.bundleValidationError != null) {
                Text(d.bundleValidationError, style = MaterialTheme.typography.bodySmall, color = colors.danger)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(
                    onClick = { onIntent(SocialIntent.ValidateStudioDraft) },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Icon(DaftIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(daftString("kmp.social.validateBundle"))
                }
            }
            if (d.previewJson != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.recessed, shape)
                        .border(1.dp, colors.goodFill, shape)
                        .padding(DaftThemeTokens.spacing.s3),
                ) {
                    Text(
                        text = d.previewJson,
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.ink,
                    )
                }
            }
        }
    }
}

@Composable
private fun ClubsTab(
    state: SocialUiState,
    onIntent: (SocialIntent) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var clubPk by remember { mutableStateOf("") }
    var clubName by remember { mutableStateOf("") }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("kmp.social.clubs"))
            OutlinedTextField(
                value = clubPk,
                onValueChange = { clubPk = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(daftString("kmp.social.clubNpubOrHex"), color = colors.muted) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = colors.ink,
                    unfocusedTextColor = colors.ink,
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.borderControl,
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = clubName,
                    onValueChange = { clubName = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(daftString("kmp.social.clubName"), color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Button(
                    onClick = {
                        if (clubPk.isNotBlank()) {
                            onIntent(SocialIntent.AddClub(clubPk, clubName, curated = true))
                            clubPk = ""
                            clubName = ""
                        }
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text(daftString("bikes.add"))
                }
            }
            if (state.clubs.isEmpty()) {
                DaftEmptyState(
                    title = daftString("kmp.social.noClubsFollowed"),
                    message = daftString("kmp.social.addClubsToMark"),
                    icon = DaftIcons.Home,
                )
            } else {
                state.clubs.forEachIndexed { idx, club ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(club.name, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            Text(
                                text = "${club.pubkey.take(16)}...  |  ${if (club.curated) "CURATED" else "MEMBER"}",
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                        IconButton(onClick = { onIntent(SocialIntent.RemoveClub(club.pubkey)) }) {
                            Icon(DaftIcons.Delete, contentDescription = daftString("kmp.social.removeClub"), tint = colors.muted, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (idx < state.clubs.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

/** The tab's name in the rider's language. */
@Composable
internal fun SocialTab.text(): String = daftString(
    when (this) {
        SocialTab.CHALLENGES -> "ch.list.title"
        SocialTab.STUDIO -> "kmp.you.tab.studio"
        SocialTab.CLUBS -> "kmp.social.clubs"
    },
)
