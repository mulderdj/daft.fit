package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.protocol.grading.QrCode
import fit.daft.sync.social.MemberName
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftGroupGap
import fit.daft.ui.designsystem.DaftGroupTitle
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftQrMatrix
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftGroupShape
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.qrModules
import fit.daft.ui.designsystem.tone

/**
 * You > Following: the rider's own link, who they follow, sharing earlier rides, and what they
 * shared with whom. Ported from `views/following-panel.js`.
 *
 * @param onShowShared opens My feed with only the rides shared with this audience
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowingPanel(controller: CirclesController, profiles: ProfilesController, onShowShared: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    val clipboard = LocalClipboardManager.current
    val busy by controller.busy.collectAsState()
    val progress by controller.progress.collectAsState()
    LaunchedEffect(controller) {
        controller.refresh()
        profiles.sync()
    }

    People(profiles)

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Note(daftString("follow.intro"))
            val link = controller.reading { myLink() }
            if (link.isNotEmpty()) {
                var showCode by remember { mutableStateOf(false) }
                Note(daftString("follow.yourLink"))
                Text(link, style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryAction(daftString("follow.copy")) {
                        clipboard.setText(AnnotatedString(link))
                        controller.say("follow.copied")
                    }
                    QuietAction(daftString("kmp.social.showCode")) { showCode = true }
                }
                if (showCode) {
                    DaftDialog(title = daftString("follow.yourLink"), onDismissRequest = { showCode = false }, dismissLabel = daftString("common.close")) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            DaftQrMatrix(remember(link) { runCatching { qrModules(QrCode.qrMatrix(link)) }.getOrNull() }, daftString("follow.yourLink"))
                        }
                    }
                }
            }
            var other by rememberSaveable { mutableStateOf("") }
            Field(other, { other = it }, daftString("follow.paste"), placeholder = "daftfit://rider?…")
            PrimaryAction(daftString("follow.follow"), enabled = other.isNotBlank()) { if (controller.follow(other)) other = "" }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("follow.earlier"))
            Note(daftString("follow.earlierHint"))
            val mutuals = controller.reading { mutualCount() } > 0
            var toMutual by remember(mutuals) { mutableStateOf(mutuals && controller.defaultAudience() != "public") }
            var days by rememberSaveable { mutableStateOf(30) }
            val audience = mapOf(true to daftString("follow.mutualAudience"), false to daftString("share.audience.public"))
            val periods = mapOf(30 to daftString("follow.days30"), 90 to daftString("follow.days90"), 0 to daftString("follow.daysAll"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                DaftChipSelect(if (mutuals) listOf(true, false) else listOf(false), toMutual, { toMutual = it }, { audience.getValue(it) }, daftString("follow.earlierWho"))
                DaftChipSelect(listOf(30, 90, 0), days, { days = it }, { periods.getValue(it) }, daftString("follow.earlierPeriod"))
            }
            SecondaryAction(daftString("follow.earlierGo"), enabled = !busy) { controller.shareEarlier(toMutual, days.takeIf { it > 0 }) }
            if (!mutuals) Note(daftString("follow.noMutualHint"))
            progress[CirclesController.EARLIER]?.let { Text(it, color = colors.ink) }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("follow.sharedTitle"))
            val shared = controller.reading { sharedAudiences() }
            if (shared.isEmpty()) Note(daftString("follow.sharedNone"))
            shared.forEach { a ->
                val n = "${a.rides.size}"
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(daftString("follow.sharedLine", mapOf("who" to a.to.name, "n" to n)), color = colors.ink)
                    QuietAction(daftString("follow.show")) { onShowShared(a.to.key) }
                    ConfirmAction(
                        daftString("follow.takeBackAll"), daftString("follow.takeBackAllTitle", mapOf("who" to a.to.name)),
                        daftString("follow.takeBackAllMsg", mapOf("n" to n, "who" to a.to.name)), enabled = !busy,
                    ) { controller.takeBackAll(a.to.key) }
                }
            }
            progress[CirclesController.SHARED]?.let { Text(it, color = colors.ink) }
        }
    }
}

/** Who the rider follows and who follows them, and the riders they coach. Each opens their profile. */
@Composable
private fun People(profiles: ProfilesController) {
    var followers by rememberSaveable { mutableStateOf(false) }
    val following = profiles.reading { following() }
    val followedBy = profiles.reading { followers() }
    val labels = mapOf(false to "${daftString("follow.title")} ${following.size}", true to "${daftString("kmp.sees.followers")} ${followedBy.size}")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DaftSegmentedControl(listOf(false, true), followers, { followers = it }, { labels.getValue(it) }, Modifier.fillMaxWidth())
        val people = if (followers) followedBy else following
        if (people.isEmpty()) Note(daftString(if (followers) "kmp.people.noFollowers" else "follow.none"))
        Column(verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
            people.forEachIndexed { i, p ->
                val hint = when {
                    followers && p.since != null -> daftString("kmp.people.since", mapOf("date" to profiles.ui.dates.date(p.since)))
                    p.mutual -> daftString("kmp.rider.eachOther")
                    else -> daftString("kmp.rider.youFollow", mapOf("name" to p.name))
                }
                PersonRow(profiles, p, hint, i, people.size) {
                    when {
                        p.isCoach -> StatusTag(daftString("kmp.sees.coach"), DaftThemeTokens.colors.let { it.tone(it.good) })
                        p.mutual -> Tag(daftString("follow.mutual"))
                        followers -> QuietAction(daftString("kmp.rider.followBack")) { profiles.ui.followMember(MemberName(p.pubkey, p.name)) }
                    }
                }
            }
        }
        val coached = profiles.reading { coached().map { person(it.pubkey) to cardOf(it.pubkey)?.card } }
        if (coached.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
                DaftGroupTitle(daftString("kmp.people.youCoach"))
                coached.forEachIndexed { i, (p, card) ->
                    val plan = card?.plan?.takeIf { it.isNotEmpty() }
                    val hint = listOfNotNull(
                        plan?.let { l -> daftString("kmp.card.planDone", mapOf("done" to "${l.count { it.status == "done" }}", "n" to "${l.size}")) },
                        card?.form?.let { "${daftString("training.form")} ${signed(it.tsb)}" },
                    ).joinToString(" · ").ifEmpty { daftString("kmp.people.noFiguresYet") }
                    PersonRow(profiles, p, hint, i, coached.size) {}
                }
            }
        }
    }
}

@Composable
private fun PersonRow(profiles: ProfilesController, p: ProfilesController.Person, hint: String, index: Int, count: Int, tag: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    val open = LocalOpenRider.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp).clip(daftGroupShape(index, count)).background(colors.surface)
            .then(if (open != null) Modifier.clickable(role = Role.Button) { open(p.pubkey) } else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MemberAvatar(profiles.ui, p.pubkey, p.name, null, 40.dp)
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.titleSmall, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        tag()
        Icon(DaftIcons.ChevronRight, contentDescription = null, tint = colors.muted)
    }
}
