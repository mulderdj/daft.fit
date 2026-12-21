package fit.daft.feature.social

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
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.sync.social.ClubTrust
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftEmptyState
import fit.daft.ui.designsystem.DaftErrorState
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPillToggle
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.maps.RouteMap
import fit.daft.ui.maps.RouteMapStyle
import kotlinx.coroutines.launch

/**
 * Stateful Social / You entry point backed by [SocialController].
 * Exposes all cross-screen and platform picker actions as pure callbacks.
 */
@Composable
fun SocialScreen(
    controller: SocialController,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onOpenRide: (String) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    onOpenExternalUri: (String) -> Unit = {},
    preferNativeMap: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val scope = rememberCoroutineScope()

    SocialContent(
        state = state,
        windowSizeClass = windowSizeClass,
        onIntent = { intent -> scope.launch { controller.handle(intent) } },
        onOpenRide = onOpenRide,
        onScanQrRequest = onScanQrRequest,
        onOpenExternalUri = onOpenExternalUri,
        preferNativeMap = preferNativeMap,
        modifier = modifier,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SocialContent(
    state: SocialUiState,
    windowSizeClass: DaftWindowSizeClass = DaftWindowSizeClass.EXPANDED,
    onIntent: (SocialIntent) -> Unit = {},
    onOpenRide: (String) -> Unit = {},
    onScanQrRequest: () -> Unit = {},
    onOpenExternalUri: (String) -> Unit = {},
    preferNativeMap: Boolean = true,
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

    if (state.activeInviteUrl != null) {
        DaftDialog(
            title = "Circle Invite QR",
            onDismissRequest = { onIntent(SocialIntent.CloseInvite) },
            dismissLabel = "Close",
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
            ) {
                SocialQrMatrixView(content = state.activeInviteUrl, size = 200.dp)
                Text(
                    text = state.activeInviteUrl,
                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                    color = colors.muted,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bg)
            .verticalScroll(rememberScrollState())
            .padding(if (isCompact) DaftThemeTokens.spacing.s3 else DaftThemeTokens.spacing.s4),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Social",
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
            DaftPillToggle(
                label = "Scan QR",
                selected = false,
                onClick = onScanQrRequest,
                icon = DaftIcons.Sensors,
            )
        }

        // Tab strip
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            SocialTab.entries.forEach { tab ->
                DaftPillToggle(
                    label = tab.label,
                    selected = state.activeTab == tab,
                    onClick = { onIntent(SocialIntent.SelectTab(tab)) },
                )
            }
        }

        if (state.errorMessage != null) {
            DaftErrorState(
                title = "Action Failed",
                message = state.errorMessage,
                retryLabel = "Dismiss",
                onRetry = { onIntent(SocialIntent.DismissStatus) },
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
                IconButton(onClick = { onIntent(SocialIntent.DismissStatus) }, modifier = Modifier.size(28.dp)) {
                    Icon(DaftIcons.Close, contentDescription = "Dismiss", tint = colors.muted, modifier = Modifier.size(16.dp))
                }
            }
        }

        when (state.activeTab) {
            SocialTab.CIRCLES -> CirclesTab(state, onIntent, onOpenRide)
            SocialTab.FOLLOWING -> FollowingTab(state, onIntent, onScanQrRequest)
            SocialTab.CHALLENGES -> ChallengesTab(state)
            SocialTab.STUDIO -> StudioTab(state, onIntent)
            SocialTab.CLUBS -> ClubsTab(state, onIntent)
            SocialTab.LIVE -> LiveNowTab(state, preferNativeMap, onOpenExternalUri)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CirclesTab(
    state: SocialUiState,
    onIntent: (SocialIntent) -> Unit,
    onOpenRide: (String) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var newCircleName by remember { mutableStateOf("") }
    var commentDraft by remember { mutableStateOf("") }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Encrypted Circles")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = newCircleName,
                    onValueChange = { newCircleName = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("New circle name", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Button(
                    onClick = {
                        if (newCircleName.isNotBlank()) {
                            onIntent(SocialIntent.CreateCircle(newCircleName))
                            newCircleName = ""
                        }
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Icon(DaftIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Create")
                }
            }

            if (state.circles.isEmpty()) {
                DaftEmptyState(
                    title = "No circles yet",
                    message = "Create an encrypted training circle to share redacted rides with mutual follows.",
                    icon = DaftIcons.Lock,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.circles.forEach { circle ->
                        DaftPillToggle(
                            label = "${circle.name} (${circle.members.size})",
                            selected = state.selectedCircleId == circle.id,
                            onClick = { onIntent(SocialIntent.SelectCircle(circle.id)) },
                            icon = DaftIcons.Lock,
                        )
                    }
                }
                state.selectedCircleId?.let { activeId ->
                    Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                        OutlinedButton(
                            onClick = { onIntent(SocialIntent.OpenInvite(activeId)) },
                            shape = shape,
                            border = BorderStroke(1.dp, colors.borderControl),
                        ) {
                            Icon(DaftIcons.Share, contentDescription = null, tint = colors.ink, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Show Invite QR", color = colors.ink)
                        }
                    }
                }
            }
        }
    }

    // Privacy preview for outbound share composer
    val preview = state.sharePreview
    if (preview != null) {
        DaftCard(borderColor = colors.accent) {
            Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                DaftSectionHeader("Outbound Privacy Preview (redactForShare)")
                Text(
                    text = "Audience: ${preview.redacted.audience.uppercase()}  |  " +
                        "GPS: ${if (preview.gpsStripped) "STRIPPED" else if (preview.redacted.hasRoute) "TRIMMED" else "OFF"}  |  " +
                        "Privacy zones: ${preview.zonesApplied}",
                    style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                    color = colors.accent,
                )
                Text(
                    text = "${preview.redacted.summary.name.ifBlank { preview.rideId }}  (${preview.redacted.summary.sport})",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.ink,
                )
                if (preview.note.isNotBlank()) {
                    Text(preview.note, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { onIntent(SocialIntent.CancelCircleShare) },
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("Cancel", color = colors.ink)
                    }
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                    Button(
                        onClick = { onIntent(SocialIntent.ConfirmPublishCircleShare) },
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                    ) {
                        Text("Publish Redacted")
                    }
                }
            }
        }
    }

    // Circle posts & comments
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Circle Feed")
            if (state.circlePosts.isEmpty()) {
                DaftEmptyState(
                    title = "No posts yet",
                    message = "Outbound posts always pass through redactForShare before encrypting.",
                    icon = DaftIcons.ChatBubble,
                )
            } else {
                state.circlePosts.forEachIndexed { idx, post ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenRide(post.postId) }
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(post.title, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            Text(
                                text = "${post.durationSec / 60} min",
                                style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                        if (post.note.isNotBlank()) {
                            Text(post.note, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                        }
                        Text(
                            text = if (post.hasRoute) "Route attached (trimmed)" else "GPS hidden",
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                        post.comments.forEach { c ->
                            Text(
                                text = "${c.authorLabel}: ${c.text}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.ink,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = commentDraft,
                                onValueChange = { commentDraft = it },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                placeholder = { Text("Add comment", color = colors.muted) },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = colors.ink,
                                    unfocusedTextColor = colors.ink,
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.borderControl,
                                ),
                            )
                            OutlinedButton(
                                onClick = {
                                    if (commentDraft.isNotBlank()) {
                                        onIntent(SocialIntent.PostCircleComment(post.circleId, post.postId, post.authorPubkey, commentDraft))
                                        commentDraft = ""
                                    }
                                },
                                shape = shape,
                                border = BorderStroke(1.dp, colors.borderControl),
                            ) {
                                Text("Reply", color = colors.ink)
                            }
                        }
                    }
                    if (idx < state.circlePosts.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

@Composable
private fun FollowingTab(
    state: SocialUiState,
    onIntent: (SocialIntent) -> Unit,
    onScanQrRequest: () -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    var pubkeyInput by remember { mutableStateOf("") }
    var labelInput by remember { mutableStateOf("") }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(
                title = "Following (kind 30000)",
                trailing = {
                    DaftPillToggle("Scan", false, onScanQrRequest, icon = DaftIcons.Sensors)
                },
            )
            OutlinedTextField(
                value = pubkeyInput,
                onValueChange = { pubkeyInput = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("npub1... or 64-char hex pubkey", color = colors.muted) },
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
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Label (optional)", color = colors.muted) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.borderControl,
                    ),
                )
                Button(
                    onClick = {
                        if (pubkeyInput.isNotBlank()) {
                            onIntent(SocialIntent.FollowPeer(pubkeyInput, labelInput))
                            pubkeyInput = ""
                            labelInput = ""
                        }
                    },
                    shape = shape,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
                ) {
                    Text("Follow")
                }
            }

            if (state.follows.isEmpty()) {
                DaftEmptyState(
                    title = "Not following anyone",
                    message = "Add peers by npub or hex key to discover their NIP-65 relays.",
                    icon = DaftIcons.List,
                )
            } else {
                state.follows.forEachIndexed { idx, f ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(f.label.ifBlank { f.npub.take(16) }, style = MaterialTheme.typography.titleSmall, color = colors.ink)
                            Text(
                                text = "${f.npub.take(20)}...  |  NIP-65 relays: ${f.relayCount}",
                                style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                                color = colors.muted,
                            )
                        }
                        IconButton(onClick = { onIntent(SocialIntent.UnfollowPeer(f.pubkey)) }) {
                            Icon(DaftIcons.Delete, contentDescription = "Unfollow", tint = colors.muted, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (idx < state.follows.lastIndex) HorizontalDivider(color = colors.line)
                }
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
            DaftSectionHeader("Challenges & Standings")
            if (state.challenges.isEmpty()) {
                DaftEmptyState(
                    title = "No active challenges",
                    message = "Open a daftfit://challenge link or build one in Challenge Studio.",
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

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Challenge Studio Builder")
            OutlinedTextField(
                value = d.title,
                onValueChange = { v -> onIntent(SocialIntent.UpdateStudioDraft { it.copy(title = v) }) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Challenge Title") },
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
                    label = { Text("Target") },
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
                    label = { Text("Duration (s)") },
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
                label = { Text("Note") },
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
                    Text("Validate Bundle")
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
            DaftSectionHeader("Clubs")
            OutlinedTextField(
                value = clubPk,
                onValueChange = { clubPk = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Club npub or hex pubkey", color = colors.muted) },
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
                    placeholder = { Text("Club name", color = colors.muted) },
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
                    Text("Add")
                }
            }
            if (state.clubs.isEmpty()) {
                DaftEmptyState(
                    title = "No clubs followed",
                    message = "Add clubs to mark their challenges as CURATED.",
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
                            Icon(DaftIcons.Delete, contentDescription = "Remove club", tint = colors.muted, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (idx < state.clubs.lastIndex) HorizontalDivider(color = colors.line)
                }
            }
        }
    }
}

@Composable
private fun LiveNowTab(
    state: SocialUiState,
    preferNativeMap: Boolean,
    onOpenExternalUri: (String) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val isDark = colors.bg.red < 0.5f

    DaftCard(borderColor = colors.borderControl) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Icon(DaftIcons.MyLocation, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                Text(
                    text = "Your live beacon defaults OFF every ride and stops automatically when the ride ends.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.ink,
                )
            }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader("Live Now (${state.liveRiders.size})")
            if (state.liveRiders.isEmpty()) {
                DaftEmptyState(
                    title = "No live beacons active",
                    message = "Circle members who explicitly enable their live beacon appear here.",
                    icon = DaftIcons.LocationOn,
                )
            } else {
                val active = state.liveRiders.firstOrNull { it.beaconId == state.selectedLiveBeaconId }
                    ?: state.liveRiders.first()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(active.label, style = MaterialTheme.typography.titleMedium, color = colors.ink)
                    Text(
                        text = listOfNotNull(
                            active.power?.let { "$it W" },
                            active.hr?.let { "$it bpm" },
                        ).joinToString("  |  "),
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                        color = colors.accent,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .background(colors.recessed, shape),
                ) {
                    RouteMap(
                        points = active.points,
                        style = if (isDark) RouteMapStyle.DARK else RouteMapStyle.LIGHT,
                        strokeColor = colors.accent,
                        liveBeaconPosition = active.points.lastOrNull(),
                        preferNativeMap = preferNativeMap,
                    )
                }
                if (active.pubkey.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onOpenExternalUri("nostr:${active.pubkey}") },
                        shape = shape,
                        border = BorderStroke(1.dp, colors.borderControl),
                    ) {
                        Text("Open Profile", color = colors.ink)
                    }
                }
            }
        }
    }
}
