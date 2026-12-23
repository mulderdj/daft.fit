package fit.daft.app.shared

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.feature.settings.SettingsYouView
import fit.daft.feature.settings.YouSettingsView
import fit.daft.feature.social.SocialIntent
import fit.daft.feature.social.SocialScreen
import fit.daft.feature.social.SocialTab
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
 * Profile, Equipment and Athletes reuse the Settings views; Challenges, Following and Circles reuse
 * the social screen limited to their own tabs.
 */
@Composable
internal fun YouPane(
    view: YouView?,
    onView: (YouView?) -> Unit,
    rider: RiderScope,
    riderName: String,
    sizeClass: DaftWindowSizeClass,
    preferNativeMap: Boolean,
    onOpenSettings: () -> Unit,
    onOpenRide: (String) -> Unit,
    onScanQr: () -> Unit,
    riders: RiderRegistryDoc,
    riderMessage: String?,
    riderActions: RiderActions,
    onOpenExternalUri: (String) -> Unit,
) {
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
            )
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
            SettingsYouView(
                controller = rider.settings,
                view = if (view == YouView.PROFILE) YouSettingsView.PROFILE else YouSettingsView.EQUIPMENT,
            )
        }
        else -> {
            val tabs = when (view) {
                YouView.CHALLENGES -> listOf(SocialTab.CHALLENGES, SocialTab.STUDIO, SocialTab.CLUBS)
                YouView.FOLLOWING -> listOf(SocialTab.FOLLOWING)
                else -> listOf(SocialTab.CIRCLES)
            }
            LaunchedEffect(view) {
                if (rider.social.state.value.activeTab !in tabs) rider.social.handle(SocialIntent.SelectTab(tabs.first()))
            }
            SocialScreen(
                controller = rider.social,
                windowSizeClass = sizeClass,
                onOpenRide = onOpenRide,
                onScanQrRequest = onScanQr,
                onOpenExternalUri = onOpenExternalUri,
                preferNativeMap = preferNativeMap,
                tabs = tabs,
                header = {
                    YouViewHeader(
                        view,
                        onBack = back,
                        trailing = if (view == YouView.CHALLENGES) null else {
                            { TextButton(onClick = onScanQr) { Text(daftString("kmp.you.scanQr")) } }
                        },
                    )
                },
            )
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

/** The Feed switch (Capacitor): My feed · Circle feed · Following. */
internal enum class FeedView(val labelKey: String) { MINE("cfeed.mine"), CIRCLES("cfeed.circles"), FOLLOWING("follow.title") }

@Composable
internal fun FeedSwitch(selected: FeedView, onSelect: (FeedView) -> Unit) {
    val labels = FeedView.entries.associateWith { daftString(it.labelKey) }
    DaftSegmentedControl(
        options = FeedView.entries,
        selected = selected,
        onSelect = onSelect,
        labelOf = { labels.getValue(it) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
internal fun FeedTitle(photoPill: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        photoPill()
        Text(daftString("nav.feed"), style = MaterialTheme.typography.titleLarge, color = DaftThemeTokens.colors.ink)
    }
}
