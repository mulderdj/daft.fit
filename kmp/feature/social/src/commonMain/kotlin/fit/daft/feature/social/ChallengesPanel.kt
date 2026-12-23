package fit.daft.feature.social

import fit.daft.ui.designsystem.DaftFold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeEmblem
import fit.daft.protocol.Challenges
import fit.daft.protocol.Invite
import fit.daft.sync.social.ChallengeProgressNow
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.ClubTrust
import fit.daft.sync.social.EarnedMedal
import fit.daft.sync.social.KeptAward
import fit.daft.sync.social.QuestProgress
import fit.daft.sync.social.WitnessCheck
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.launch

private enum class ChallengeTab(val key: String) { ACTIVE("ch.tab.active"), TROPHIES("ch.tab.trophies"), JOIN("ch.tab.join") }

/** What the panel shows instead of its lists. */
private sealed interface Making {
    data class Studio(val edit: String? = null, val from: StudioState? = null) : Making
    data object Classic : Making
}

/**
 * You > Challenges: the joined ones with their progress, the trophy case, and joining, organisers
 * and the rider's own. Ported from `views/challenges-panel.js`.
 */
@Composable
fun ChallengesPanel(controller: ChallengesController, actions: ChallengeActions = ChallengeActions()) {
    var tab by rememberSaveable { mutableStateOf(ChallengeTab.ACTIVE) }
    var making by remember { mutableStateOf<Making?>(null) }
    val invite by controller.invite.collectAsState()
    LaunchedEffect(invite) {
        if (invite.isNotEmpty()) {
            tab = ChallengeTab.JOIN
            making = null
        }
    }
    val cut by controller.cut.collectAsState()
    LaunchedEffect(cut) { controller.takeCut()?.let { making = Making.Studio(from = it) } }
    LaunchedEffect(controller) { runCatching { controller.refreshProgress() } }
    OnBack(making != null) { making = null }
    when (val m = making) {
        is Making.Studio -> return ChallengeStudio(controller, actions, m.edit, onClassic = { making = Making.Classic }, onClose = { making = null }, from = m.from)
        Making.Classic -> return ChallengeBuilder(controller, actions, onClose = { making = null })
        null -> Unit
    }
    NamedSwitch(ChallengeTab.entries, tab, { daftString(it.key) }, daftString("ch.list.title")) { tab = it }
    when (tab) {
        ChallengeTab.ACTIVE -> ActiveChallenges(controller, actions) { making = Making.Studio() }
        ChallengeTab.TROPHIES -> TrophyCase(controller)
        ChallengeTab.JOIN -> {
            JoinCard(controller, actions, invite)
            ChallengeList(controller, actions, onNew = { making = Making.Studio() }, onEdit = { making = Making.Studio(it) })
            Organisers(controller, actions)
        }
    }
}

// --- active ----------------------------------------------------------------------------------

@Composable
private fun ActiveChallenges(controller: ChallengesController, actions: ChallengeActions, onStudio: () -> Unit) {
    val joined = controller.reading { challenges.joinedChallenges().map { it.challenge } }
    val earned = controller.reading { challenges.earned().associateBy { it.completion.coordinate } }
    val quests = controller.reading { challenges.questStages().associateBy { it.quest.coordinate } }
    val progress by controller.progress.collectAsState()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DaftSectionHeader(daftString("ch.active.title"))
            Note(daftString(if (joined.isEmpty()) "ch.active.none" else "ch.active.note"))
            SecondaryAction(daftString("ch.studio.open"), onClick = onStudio)
        }
    }
    joined.forEach { c -> ActiveCard(controller, actions, c, progress[c.coordinate], earned[c.coordinate], quests[c.coordinate]) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveCard(controller: ChallengesController, actions: ChallengeActions, c: Challenge, now: ChallengeProgressNow?, earned: EarnedMedal?, quest: QuestProgress?) {
    val texts = challengeTexts()
    val medal = earned?.completion?.medal ?: now?.medal
    val block = c.spec?.block
    val next = now?.next
    DaftCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ChallengeHead(medal ?: c.rules.tier, c, texts.goals(c)) {
                if (next != null && c.spec != null && block !is BlockSpec.Quest) {
                    val target = daftString("ch.active.target", mapOf("medal" to texts.tier(next.medal), "target" to texts.value(c.spec!!, next.target)))
                    val value = now.value
                    val so = when {
                        block is BlockSpec.Totals -> texts.value(c.spec!!, value ?: 0.0)
                        value != null -> daftString("ch.active.best", mapOf("value" to texts.value(c.spec!!, value)))
                        else -> null
                    }
                    Note(listOfNotNull(so, target).joinToString(" · "))
                }
                if (earned != null) {
                    val published = earned.completion.publishedEventId != null
                    Tag(
                        if (published) "${texts.tier(earned.completion.medal)} · ${daftString("ch.done.published")}"
                        else daftString("ch.done.earnedLocal", mapOf("medal" to texts.tier(earned.completion.medal))),
                    )
                    if (earned.earlierRules) Tag(daftString("ch.earlierRules"))
                }
            }
            if (next != null && block is BlockSpec.Totals) ProgressLine(ChallengeTexts.share(now.value, next.target))
            quest?.let { Stages(it, texts) }
            var details by rememberSaveable(c.coordinate) { mutableStateOf(false) }
            var qr by rememberSaveable(c.coordinate) { mutableStateOf(false) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (earned != null && earned.completion.publishedEventId == null) {
                    SecondaryAction(daftString("ch.done.publishAward")) { controller.publishAward(c.coordinate) }
                }
                QuietAction(daftString(if (details) "ch.det.hide" else "ch.det.show")) { details = !details }
                QuietAction(daftString("ch.qr.show")) { qr = !qr }
                QuietAction(daftString("ch.active.leave")) { controller.leave(c.coordinate) }
            }
            if (details) MoreOf(controller, actions, c)
            if (qr) InviteQr(remember(c.event.id) { Challenges.inviteLink(c.event) }, c.rules.title, controller.ui, actions)
        }
    }
}

/** A challenge's patch, name and goals. */
@Composable
private fun ChallengeHead(tier: String?, c: Challenge, line: String, more: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EmblemBadge(tier, c.rules.emblem, 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(c.rules.title, style = MaterialTheme.typography.titleMedium, color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.SemiBold)
            Note(line)
            more()
        }
    }
}

@Composable
private fun MoreOf(controller: ChallengesController, actions: ChallengeActions, c: Challenge) {
    ChallengeDetails(controller, c, controller.reading(c.issuer) { memberName(c.issuer) }, actions.preferNativeMap)
    ChallengeEffortsList(controller, c.coordinate, actions.openRide)
}

@Composable
internal fun ProgressLine(share: Float) {
    val colors = DaftThemeTokens.colors
    Box(
        Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(colors.line)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(share, 0f..1f) },
    ) { Box(Modifier.fillMaxWidth(share).fillMaxHeight().background(colors.accent, CircleShape)) }
}

@Composable
private fun Stages(q: QuestProgress, texts: ChallengeTexts) {
    val colors = DaftThemeTokens.colors
    val next = q.next.map { it.coordinate }
    q.parts.forEachIndexed { i, x ->
        val open = x.coordinate in next
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "${i + 1}. ${x.challenge?.rules?.title ?: daftString("ch.unknownChallenge")}", Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, color = if (x.medal != null || open) colors.ink else colors.muted,
                fontWeight = if (open) FontWeight.SemiBold else null,
            )
            Text(
                if (x.medal != null) texts.tier(x.medal) else daftString(if (open) "ch.stage.next" else "ch.stage.locked"),
                style = MaterialTheme.typography.bodySmall, color = if (x.medal != null) colors.good else if (open) colors.accent else colors.muted,
            )
        }
    }
}

// --- join, the list, organisers ----------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JoinCard(controller: ChallengesController, actions: ChallengeActions, link: String) {
    var typed by remember(link) { mutableStateOf(link) }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DaftSectionHeader(daftString("ch.join.title"))
            Note(daftString("ch.join.note"))
            Field(typed, { typed = it }, daftString("ch.join.placeholder"), placeholder = "daftfit://challenge?…")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryAction(daftString("ch.join.open"), enabled = typed.isNotBlank()) { controller.openLink(typed) }
                actions.scan?.let { SecondaryAction(daftString("ch.join.scan"), onClick = it) }
            }
            controller.reading(link) { inviteOf(link) }?.let { InvitePreview(controller, it, link) }
        }
    }
}

/** What an invite holds, with the button that joins it. */
@Composable
private fun InvitePreview(controller: ChallengesController, invite: Invite, link: String) {
    val texts = challengeTexts()
    HorizontalDivider(color = DaftThemeTokens.colors.line)
    val title: String
    val lines: List<String>
    var tier = "gold"
    var emblem: ChallengeEmblem? = null
    var button = "ch.join.addChallenge"
    when (invite) {
        is Invite.ClubInvite -> {
            val club = invite.club
            val known = controller.reading(club.issuer) { challenges.definitions().filter { it.issuer == club.issuer }.map { it.rules.title } }
            title = club.card.name
            tier = "silver"
            emblem = club.card.emblem
            lines = listOf(daftString("ch.join.club")) + known.ifEmpty { listOf(daftString("ch.join.challengesLater")) }
            button = if (controller.reading(club.issuer) { clubs.isClub(club.issuer) }) "ch.join.joined" else "ch.join.joinClub"
        }
        is Invite.ChallengeInvite -> {
            val c = invite.challenge
            title = c.rules.title
            tier = c.rules.tier
            emblem = c.rules.emblem
            lines = listOf(
                "${texts.tier(c.rules.tier)} · ${texts.goals(c)}",
                daftString(if (controller.reading(c.issuer) { clubs.isClub(c.issuer) }) "ch.join.fromYourClub" else "ch.join.notFromClub"),
            )
        }
        is Invite.PointerInvite -> {
            title = invite.pointer.title
            lines = listOf(daftString("ch.sport.${invite.pointer.sport}"), daftString("ch.join.pointerNote"))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EmblemBadge(tier, emblem, 56.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.SemiBold)
            lines.forEach { Note(it) }
        }
    }
    PrimaryAction(daftString(button)) { controller.acceptInvite(link) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChallengeList(controller: ChallengesController, actions: ChallengeActions, onNew: () -> Unit, onEdit: (String) -> Unit) {
    val list = controller.reading { challenges.definitions() }
    val texts = challengeTexts()
    val me = controller.myKey()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("ch.list.title"))
            if (list.isEmpty()) Note(daftString("ch.list.none"))
            list.forEach { c ->
                val joined = controller.reading(c.coordinate) { challenges.isJoined(c.coordinate) }
                val club = controller.reading(c.issuer) { if (clubs.isClub(c.issuer)) clubs.nameOf(c.issuer) else null }
                var details by rememberSaveable(c.coordinate) { mutableStateOf(false) }
                var qr by rememberSaveable(c.coordinate) { mutableStateOf(false) }
                ChallengeHead(c.rules.tier, c, "${texts.tier(c.rules.tier)} · ${texts.goals(c)}") {
                    Note(
                        when {
                            c.issuer == me -> daftString("ch.list.yours")
                            club != null -> daftString("ch.list.club", mapOf("name" to club))
                            else -> daftString("ch.list.other")
                        },
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!joined) SecondaryAction(daftString("ch.active.join")) { controller.join(c.coordinate) }
                    QuietAction(daftString(if (details) "ch.det.hide" else "ch.det.show")) { details = !details }
                    QuietAction(daftString("ch.qr.show")) { qr = !qr }
                    if (c.issuer == me && c.spec != null) QuietAction(daftString("ch.edit.open")) { onEdit(c.coordinate) }
                    if (c.issuer == me) {
                        ConfirmAction(daftString("ch.withdraw"), daftString("ch.withdraw"), daftString("ch.withdrawAsk")) { controller.withdraw(c.coordinate) }
                    } else if (!joined) {
                        QuietAction(daftString("ch.forget")) { controller.forget(c.coordinate) }
                    }
                }
                if (details) MoreOf(controller, actions, c)
                if (qr) InviteQr(remember(c.event.id) { Challenges.inviteLink(c.event) }, c.rules.title, controller.ui, actions)
                HorizontalDivider(color = DaftThemeTokens.colors.line)
            }
            SecondaryAction(daftString("ch.build.new"), onClick = onNew)
        }
    }
}

@Composable
private fun Organisers(controller: ChallengesController, actions: ChallengeActions) {
    val list = controller.reading { clubs.list() }
    val scope = rememberCoroutineScope()
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DaftSectionHeader(daftString("ch.clubs.title"))
            list.forEach { c ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name.ifBlank { daftString("ch.clubs.unnamed") }, Modifier.weight(1f), color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.SemiBold)
                    QuietAction(daftString("ch.clubs.remove")) { controller.unfollowClub(c.pubkey) }
                }
            }
            Note(daftString(if (list.isEmpty()) "ch.clubs.none" else "ch.clubs.removeNote"))
            DaftFold(daftString("ch.clubs.runOne")) {
                var name by rememberSaveable { mutableStateOf("") }
                var card by remember { mutableStateOf<Pair<String, String>?>(null) }
                Field(name, { name = it.take(Challenges.TITLE_MAX_CHARS) }, daftString("ch.clubs.name"))
                PrimaryAction(daftString("ch.clubs.makeQr"), enabled = name.isNotBlank()) {
                    scope.launch { controller.createClub(name.trim())?.let { card = it to name.trim() } }
                }
                card?.let { (link, title) -> InviteQr(link, title, controller.ui, actions) }
            }
        }
    }
}

// --- the trophy case ---------------------------------------------------------------------------

@Composable
private fun TrophyCase(controller: ChallengesController) {
    val mine = controller.reading { challenges.awards(myKey()) }
    val local = controller.reading { challenges.earned().filter { it.completion.publishedEventId == null } }
    val picked = controller.reading { challenges.trophySelection() }
    if (mine.isEmpty() && local.isEmpty()) {
        DaftCard {
            Column {
                DaftSectionHeader(daftString("ch.trophy.title"))
                Note(daftString("ch.trophy.none"))
            }
        }
        return
    }
    for ((trust, label) in listOf(ClubTrust.CURATED to "ch.trophy.club", ClubTrust.PEER_WITNESSED to "ch.trophy.circle", ClubTrust.PERSONAL to "ch.trophy.personal")) {
        val list = mine.filter { it.trust == trust }
        val here = if (trust == ClubTrust.PERSONAL) local else emptyList()
        if (list.isEmpty() && here.isEmpty()) continue
        DaftCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DaftSectionHeader(daftString(label))
                list.forEach { AwardRow(controller, it, picked.takeIf { trust == ClubTrust.CURATED }) }
                here.forEach { LocalMedal(controller, it) }
                if (trust == ClubTrust.CURATED) {
                    Note(daftString("ch.trophy.pickNote", mapOf("n" to ChallengesManager.TROPHIES_MAX)))
                    PrimaryAction(daftString("ch.trophy.publish"), enabled = picked.isNotEmpty()) { controller.publishTrophies() }
                }
            }
        }
    }
}

@Composable
private fun MedalHead(tier: String, c: Challenge?, day: String, metric: String, tags: List<String>) {
    val texts = challengeTexts()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EmblemBadge(tier, c?.rules?.emblem, 48.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(c?.rules?.title ?: daftString("ch.unknownChallenge"), color = DaftThemeTokens.colors.ink, fontWeight = FontWeight.SemiBold)
            Note(listOf(texts.tier(tier), day, metric).filter { it.isNotBlank() }.joinToString(" · "))
            tags.forEach { Tag(it) }
        }
    }
}

@Composable
private fun LocalMedal(controller: ChallengesController, e: EarnedMedal) {
    val texts = challengeTexts()
    val proof = remember(e.completion.proofJson) { Challenges.parseProof(e.completion.proofJson) }
    val medal = e.completion.medal
    MedalHead(
        medal, e.challenge, proof?.completedAt?.take(10).orEmpty(), texts.headline(e.challenge, proof),
        listOfNotNull(daftString("ch.done.earnedLocal", mapOf("medal" to texts.tier(medal))), if (e.earlierRules) daftString("ch.earlierRules") else null),
    )
    SecondaryAction(daftString("ch.done.publishAward")) { controller.publishAward(e.completion.coordinate) }
}

/** @param picked the awards shown on the rider's profile, when this one can be */
@Composable
private fun AwardRow(controller: ChallengesController, a: KeptAward, picked: List<String>?) {
    val texts = challengeTexts()
    val p = a.award.proof
    val witnesses = a.award.witnesses
    MedalHead(
        p.medal ?: a.challenge?.rules?.tier ?: "bronze", a.challenge, p.completedAt.take(10), texts.headline(a.challenge, p),
        listOfNotNull(
            if (a.earlierRules) daftString("ch.earlierRules") else null,
            when (a.trust) {
                ClubTrust.PEER_WITNESSED -> daftString("ch.trophy.circleVerified", mapOf("n" to witnesses.size))
                ClubTrust.PERSONAL -> daftString("ch.trophy.personalTag")
                else -> null
            },
        ),
    )
    if (picked != null) DaftSwitchRow(daftString("ch.trophy.show"), a.award.id in picked, { controller.toggleTrophy(a.award.id, it) })
    DaftFold(daftString("ch.details.title")) {
        Facts(
            proofFacts(p) + listOf(
                daftString("ch.details.club") to
                    if (a.trust == ClubTrust.CURATED) daftString("ch.details.clubYes", mapOf("name" to controller.clubs.nameOf(a.award.issuer))) else daftString("ch.details.clubNo"),
                daftString("ch.details.signed") to daftString("ch.details.signedOk"),
                daftString("ch.details.witnesses") to
                    if (witnesses.isEmpty()) daftString("ch.details.noWitnesses") else witnesses.joinToString(", ") { controller.memberName(it.pubkey) },
            ),
        )
    }
}

// --- You > Circles: verifying partners' rides ----------------------------------------------------

/** Rides circle partners claim a challenge with: checked here from their file, then marked. */
@Composable
fun VerifySection(controller: ChallengesController) {
    val list by controller.verifiable.collectAsState()
    val checking by controller.checking.collectAsState()
    val colors = DaftThemeTokens.colors
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DaftSectionHeader(daftString("ch.verify.title"))
            Note(daftString("ch.verify.note"))
            list?.let { posts ->
                if (posts.isEmpty()) Note(daftString("ch.verify.none"))
                posts.forEach { x ->
                    val claim = x.post.claim
                    Text(
                        controller.reading(claim) { claim?.let { challenges.definition(it.coordinate)?.rules?.title } } ?: daftString("ch.unknownChallenge"),
                        color = colors.ink, fontWeight = FontWeight.SemiBold,
                    )
                    Note(
                        daftString(
                            "ch.verify.by",
                            mapOf("who" to x.post.by.ifBlank { controller.memberName(x.post.author) }, "circle" to controller.ui.circleName(x.post.circle)),
                        ),
                    )
                    when {
                        x.done -> Tag(daftString("ch.verify.done"))
                        x.result == WitnessCheck.OK -> SecondaryAction(daftString("ch.verify.button")) { controller.verify(x) }
                        else -> Note(daftString("ch.verify.${x.result.wire}"))
                    }
                }
            }
            QuietAction(daftString("ch.verify.check"), enabled = !checking) { controller.checkCircles() }
        }
    }
}
