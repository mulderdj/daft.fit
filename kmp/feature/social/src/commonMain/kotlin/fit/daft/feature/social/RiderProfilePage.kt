package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.sync.social.CardAudience
import fit.daft.sync.social.MemberName
import fit.daft.sync.social.PublicMedal
import fit.daft.sync.social.RiderCard
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftGroupTitle
import fit.daft.ui.designsystem.DaftPhoto
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftTone
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.tone

private const val RIDES_SHOWN = 10

/** A page over the tabs: Back, its title, and what is on it, in one scrolling column. */
@Composable
internal fun ProfileScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    Column(Modifier.fillMaxSize().background(colors.bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).verticalScroll(rememberScrollState()).daftPageInsets()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(DaftIcons.ArrowBack, contentDescription = daftString("kmp.rider.back"), tint = colors.ink) }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(
            Modifier.widthIn(max = DaftThemeTokens.sizes.formMax).padding(horizontal = DaftThemeTokens.spacing.s3).padding(bottom = DaftThemeTokens.spacing.s4),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) { content() }
    }
}

/**
 * A rider's profile. What is on it depends on what they share: public activities and medals with
 * anyone, their photo, totals and weekly hours with mutual followers, and more with their coach.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RiderProfilePage(profiles: ProfilesController, pubkey: String, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val ui = profiles.ui
    val public by ui.publicRides.collectAsState()
    val p = profiles.reading(pubkey) { person(pubkey) }
    val card = profiles.reading(pubkey) { cardOf(pubkey) }
    val medals by produceState<List<PublicMedal>?>(null, profiles, pubkey) { value = profiles.medalsOf(pubkey) }
    LaunchedEffect(profiles, pubkey) {
        ui.loadPublic()
        profiles.sync()
    }
    val rides = profiles.reading(pubkey, public) { activitiesOf(pubkey, public.orEmpty()) }
    val asCoach = card?.audience == CardAudience.COACH

    ProfileScaffold(p.name, onBack) {
        val relation = daftString(
            when {
                p.coached -> "kmp.rider.youCoach"
                p.mutual -> "kmp.rider.eachOther"
                p.followed -> "kmp.rider.youFollow"
                p.since != null -> "kmp.rider.followsYou"
                else -> "kmp.rider.noFollow"
            },
            mapOf("name" to p.name),
        )
        val updated = card?.let { daftString("kmp.rider.updated", mapOf("when" to ui.dates.dayTime(it.at * 1000))) }
        ProfileHeader(p.name, listOfNotNull(relation, daftString("kmp.rider.isCoach").takeIf { p.isCoach }, updated), coach = asCoach, photo = { CompositionLocalProvider(LocalOpenRider provides null) { MemberAvatar(ui, pubkey, p.name, null, 72.dp) } }) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p.followed) {
                    ConfirmAction(
                        daftString("follow.unfollow"), daftString("kmp.rider.unfollowTitle", mapOf("name" to p.name)),
                        daftString(if (p.isCoach) "kmp.rider.unfollowCoach" else "kmp.rider.unfollowNote", mapOf("name" to p.name)),
                    ) { ui.unfollow(pubkey) }
                } else {
                    PrimaryAction(daftString(if (p.since != null) "kmp.rider.followBack" else "follow.follow")) { ui.followMember(MemberName(pubkey, p.name)) }
                }
                InviteToCircle(ui, pubkey)
            }
        }
        if (card != null) RiderCardParts(ui, card.card)
        else if (p.mutual) Note(daftString("kmp.rider.noFigures", mapOf("name" to p.name)))
        else if (!p.followed) Note(daftString("kmp.rider.followToSee", mapOf("name" to p.name)))
        medals?.takeIf { it.isNotEmpty() }?.let { MedalsPart(it) }
        if (rides.isNotEmpty()) {
            DaftGroupTitle(daftString(if (rides.any { it is FollowingItem.Mutual }) "kmp.rider.shared" else "kmp.rider.public"))
            rides.take(RIDES_SHOWN).forEach { FollowingTile(ui, it, onOpen, showWho = false) }
        } else if (p.followed) {
            Note(daftString("kmp.rider.noRides", mapOf("name" to p.name)))
        }
        if (asCoach) Note(daftString("kmp.rider.coachNote", mapOf("name" to p.name)))
    }
}

@Composable
internal fun ProfileHeader(name: String, lines: List<String>, coach: Boolean, photo: @Composable () -> Unit, actions: (@Composable () -> Unit)? = null) {
    val colors = DaftThemeTokens.colors
    val tone = if (coach) colors.tone(colors.good) else DaftTone(colors.surface, colors.ink)
    Column(
        Modifier.fillMaxWidth().background(tone.container, RoundedCornerShape(DaftThemeTokens.radii.card)).padding(DaftThemeTokens.spacing.s4),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            photo()
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleLarge, color = tone.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = if (coach) tone.content else colors.muted) }
            }
        }
        actions?.invoke()
    }
}

/** Invites the rider to one of the user's own circles they are not in yet. */
@Composable
private fun InviteToCircle(ui: CirclesController, pubkey: String) {
    val open = ui.reading(pubkey) { active().filter { it.isOwner && pubkey !in it.memberKeys } }
    if (open.isEmpty()) return
    var picking by remember { mutableStateOf(false) }
    SecondaryAction(daftString("kmp.rider.invite")) { picking = true }
    if (picking) {
        DaftDialog(title = daftString("kmp.rider.invite"), onDismissRequest = { picking = false }, dismissLabel = daftString("common.cancel")) {
            open.forEach { c ->
                QuietAction(c.name, Modifier.fillMaxWidth()) {
                    picking = false
                    ui.invite(c.id, pubkey)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MedalsPart(medals: List<PublicMedal>) = DaftCard {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DaftSectionHeader(daftString("kmp.sees.medals"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            medals.forEach { m ->
                val title = m.challenge?.rules?.title ?: daftString("ch.unknownChallenge")
                Column(Modifier.width(88.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EmblemBadge(m.medal, m.challenge?.rules?.emblem, 52.dp)
                    Text(title, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The rider's own profile as [audience] sees it, from the figures on this device. */
@Composable
internal fun ProfilePreview(profiles: ProfilesController, audience: CardAudience, ownPhoto: ImageBitmap?, onBack: () -> Unit) {
    val ui = profiles.ui
    val parts = profiles.reading(audience) { shares() }
    val card by produceState<RiderCard?>(null, profiles, audience, parts) { value = profiles.preview(audience) }
    val medals by produceState<List<PublicMedal>?>(null, profiles) { value = profiles.medalsOf(ui.myKey()) }
    ProfileScaffold(daftString("kmp.sees.previewTitle"), onBack) {
        val line = when (audience) {
            CardAudience.PUBLIC -> daftString("kmp.sees.asFollower")
            CardAudience.MUTUAL -> daftString("kmp.sees.asMutual")
            CardAudience.COACH -> daftString("kmp.sees.asCoach")
        }
        // The photo only goes to circles and mutual followers.
        ProfileHeader(ui.myName(), listOf(line), coach = audience == CardAudience.COACH, photo = { DaftPhoto(ui.myName(), ownPhoto.takeIf { audience != CardAudience.PUBLIC }, 72.dp) })
        card?.let { RiderCardParts(ui, it) }
        medals?.takeIf { it.isNotEmpty() }?.let { MedalsPart(it) }
        Note(daftString("kmp.sees.previewNote"))
    }
}
