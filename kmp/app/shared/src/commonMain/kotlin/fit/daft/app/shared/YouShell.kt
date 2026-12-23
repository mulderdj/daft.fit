package fit.daft.app.shared

import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import fit.daft.feature.social.ChallengeActions
import fit.daft.feature.social.ChallengesPanel
import fit.daft.feature.social.VerifySection
import fit.daft.sync.social.SignAsk
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.feature.social.reading
import fit.daft.feature.social.FollowingPanel
import fit.daft.feature.social.CirclesPanel
import fit.daft.feature.social.CirclesController
import fit.daft.feature.settings.EquipmentScreen
import fit.daft.ui.designsystem.LocalDaftUnits
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.feature.settings.SettingsYouView
import fit.daft.feature.training.feed.FeedRideItem
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.math.roundToInt

/**
 * The You page (Capacitor layout): the hub with six rows, or one row's view with a Back header.
 * Profile, Equipment and Athletes reuse the Settings views.
 */
@Composable
internal fun YouPane(
    view: YouView?,
    onView: (YouView?) -> Unit,
    rider: RiderScope,
    riderName: String,
    sizeClass: DaftWindowSizeClass,
    onOpenSettings: () -> Unit,
    onOpenRequests: () -> Unit,
    onShowShared: (String) -> Unit,
    onScanQr: () -> Unit,
    riders: RiderRegistryDoc,
    riderMessage: String?,
    riderActions: RiderActions,
    challengeActions: ChallengeActions,
) {
    val shares by rider.shareRequests.collectAsState()
    val signs by rider.signRequests.collectAsState()
    val settings by rider.settings.state.collectAsState()
    val social by rider.social.state.collectAsState()
    val back = { onView(null) }
    val units = LocalDaftUnits.current
    when (view) {
        null -> {
            val p = settings.profile
            val hints = mapOf(
                YouView.PROFILE to daftString("kmp.you.profileHint", mapOf("ftp" to p.ftp.roundToInt().toString(), "weight" to "${units.ofKg(p.weightKg).roundToInt()} ${units.weight}")),
                YouView.EQUIPMENT to daftString("you.equipmentHint"),
                YouView.CHALLENGES to daftString("you.challengesHint"),
                YouView.FOLLOWING to daftString("follow.hint"),
                YouView.CIRCLES to daftString("you.circlesHint"),
                YouView.ATHLETES to riders.riders.joinToString(" · ") { it.name },
            )
            YouHub(
                name = riderName,
                photo = rememberRiderPhoto(riders.find(rider.riderId)?.avatar),
                npub = social.myNpub,
                hints = hints,
                windowSizeClass = sizeClass,
                onOpenSettings = onOpenSettings,
                onOpen = onView,
                requests = shares.size + signs.size,
                onOpenRequests = onOpenRequests,
            )
        }
        YouView.FOLLOWING, YouView.CIRCLES -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            YouViewHeader(
                view,
                onBack = back,
                trailing = { TextButton(onClick = onScanQr) { Text(daftString("kmp.you.scanQr")) } },
            )
            Column(
                Modifier.widthIn(max = DaftThemeTokens.sizes.formMax).padding(DaftThemeTokens.spacing.s3),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
            ) {
                if (view == YouView.CIRCLES) {
                    CirclesPanel(rider.circlesUi)
                    if (rider.circlesUi.reading { active() }.isNotEmpty()) VerifySection(rider.challengesUi)
                } else {
                    FollowingPanel(rider.circlesUi, onShowShared)
                }
            }
        }
        YouView.ATHLETES -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            YouViewHeader(view, onBack = back)
            AthletesPanel(riders, riderMessage, riderActions)
        }
        YouView.PROFILE, YouView.EQUIPMENT -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            YouViewHeader(view, onBack = back)
            if (view == YouView.PROFILE) riders.find(rider.riderId)?.let { RiderCard(it, riderMessage, riderActions) }
            if (view == YouView.PROFILE) SettingsYouView(rider.settings) else EquipmentScreen(rider.gear)
        }
        YouView.CHALLENGES -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            YouViewHeader(view, onBack = back)
            Column(
                Modifier.widthIn(max = DaftThemeTokens.sizes.formMax).padding(DaftThemeTokens.spacing.s3),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
            ) {
                ChallengesPanel(rider.challengesUi, challengeActions)
            }
        }
    }
}

/** Settings > Storage: activities stored on this device, each with Analyse and Delete. */
@Composable
internal fun StorageSection(
    rides: List<FeedRideItem>,
    onOpen: (String) -> Unit,
    onDelete: (FeedRideItem) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    DaftCard {
        Text(daftString("settings.activitiesStored"), style = MaterialTheme.typography.titleSmall, color = colors.ink)
        Text(daftString("settings.activitiesStoredNote"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        if (rides.isEmpty()) {
            Text(daftString("settings.noActivities"), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rides.forEach { item ->
                val s = item.summary
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onOpen(s.id) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                        Text(s.name ?: s.day, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.day, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    }
                    DaftOverflowMenu(
                        items = listOf(
                            DaftMenuItem(daftString("kmp.analysis.deleteRide"), icon = DaftIcons.Delete, destructive = true,
                                confirm = DaftConfirm(
                                    title = daftString("kmp.analysis.deleteThisRide"),
                                    message = daftString("kmp.analysis.theRideAndIts"),
                                    confirmLabel = daftString("common.delete"),
                                    dismissLabel = daftString("common.cancel"),
                                ),
                                onClick = { onDelete(item) }),
                        ),
                        contentDescription = daftString("kmp.analysis.moreRideActions"),
                    )
                }
            }
        }
    }
}

/**
 * The Feed switch: My feed, the circles (named after the one chosen, with a list to choose from) and
 * Following. Only what the rider has shows; nothing at all without circles and follows.
 */
@Composable
internal fun FeedSwitch(circles: CirclesController) {
    val list = circles.reading { active() }
    val follows = circles.reading { followed().isNotEmpty() }
    if (list.isEmpty() && !follows) return
    val view = circles.reading { feedView() }
    val chosen = circles.reading { feedCircle() }
    val names = mapOf(CirclesController.ALL to daftString("cfeed.all")) + list.associate { it.id to it.name }
    val labels = mapOf(
        "mine" to daftString("cfeed.mine"),
        "circles" to (names[chosen]?.takeIf { chosen != CirclesController.ALL } ?: daftString("cfeed.circles")),
        "following" to daftString("follow.tabFollowing"),
    )
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DaftSegmentedControl(
            options = listOfNotNull("mine", "circles".takeIf { list.isNotEmpty() }, "following".takeIf { follows }),
            selected = view,
            onSelect = circles::setFeedView,
            labelOf = { labels.getValue(it) },
            modifier = Modifier.weight(1f),
        )
        if (view == "circles" && list.size > 1) {
            DaftChipSelect(
                options = names.keys.toList(),
                selected = chosen,
                onSelect = circles::setFeedCircle,
                labelOf = { names[it].orEmpty() },
                contentDescription = daftString("cfeed.choose"),
            )
        }
    }
}

/** On the phone: what a paired computer asked to share or sign, each answered once. */
@Composable
internal fun ShareRequestsCard(rider: RiderScope) {
    val waiting by rider.shareRequests.collectAsState()
    val toSign by rider.signRequests.collectAsState()
    if (waiting.isEmpty() && toSign.isEmpty()) return
    val colors = DaftThemeTokens.colors
    DaftCard(borderColor = colors.accent) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Text(daftString("requests.title"), style = MaterialTheme.typography.titleSmall, color = colors.ink)
            waiting.forEach { r ->
                val to = if (r.audience == "public") daftString("share.audience.public") else rider.circlesUi.circleName(r.circle.orEmpty()).ifBlank { r.circle.orEmpty().take(8) }
                Text(daftString("share.requestLine", mapOf("to" to to)), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { rider.answerShareRequest(r, yes = true) }) { Text(daftString("share.shareBtn")) }
                    TextButton(onClick = { rider.answerShareRequest(r, yes = false) }) { Text(daftString("share.decline")) }
                }
            }
            toSign.forEach { r ->
                Text(rider.challengesUi.reading(r.id) { lineOf(r) }, style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                (r.ask as? SignAsk.PublishStudio)?.bundle?.takeIf { it.definitions.size > 1 || it.noteText.isNotBlank() }?.let { b ->
                    // all of it signs at once: the rider can read every part first
                    var open by remember(r.id) { mutableStateOf(false) }
                    TextButton(onClick = { open = !open }) { Text(daftString("ch.details.title")) }
                    if (open) {
                        (b.definitions.map { it.title } + b.noteText).filter { it.isNotBlank() }.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.muted) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { rider.answerSignRequest(r, yes = true) }) { Text(daftString("ch.req.confirm")) }
                    TextButton(onClick = { rider.answerSignRequest(r, yes = false) }) { Text(daftString("ch.req.decline")) }
                }
            }
        }
    }
}

@Composable
internal fun FeedTitle(photoPill: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        photoPill()
        Text(daftString("nav.feed"), style = MaterialTheme.typography.titleLarge, color = DaftThemeTokens.colors.ink)
    }
}
