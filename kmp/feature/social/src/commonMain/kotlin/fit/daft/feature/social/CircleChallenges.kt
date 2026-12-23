package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.sync.social.CircleNote
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch

/** The challenges, for the circle screens to show and join them. */
class ChallengeKit(val controller: ChallengesController, val actions: ChallengeActions)

val LocalChallenges = compositionLocalOf<ChallengeKit?> { null }

@Composable
private fun challengeOf(kit: ChallengeKit, n: CircleNote): Challenge? = remember(n.eventId, n.challenge?.id) { kit.controller.challengeOf(n) }

/** On a tile: the workout's steps or the emblem, where a ride has its route. False when the segment's map goes there. */
@Composable
internal fun ChallengeArt(n: CircleNote, modifier: Modifier) {
    val c = challengeOf(LocalChallenges.current ?: return, n) ?: return
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val steps = (c.spec?.block as? BlockSpec.Workout)?.steps
    Box(modifier.clip(shape).background(colors.surface2).border(1.dp, colors.line, shape), contentAlignment = Alignment.Center) {
        if (steps.isNullOrEmpty()) {
            EmblemBadge(c.rules.tier, c.rules.emblem, 72.dp)
        } else {
            StepsProfile(steps, daftString("ch.det.steps"), Modifier.padding(6.dp))
            EmblemBadge(c.rules.tier, c.rules.emblem, 32.dp, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
        }
    }
}

/** A challenge's name, medal, goals and who joined; on its page with everybody's name. */
@Composable
internal fun ChallengeWords(n: CircleNote, short: Boolean) {
    val kit = LocalChallenges.current ?: return
    val c = challengeOf(kit, n) ?: return
    val texts = challengeTexts()
    val colors = DaftThemeTokens.colors
    val joined = kit.controller.reading(n) { joinedTo(n) }.first
    val count = daftString(if (joined.size == 1) "ccha.oneJoined" else "ccha.nJoined", mapOf("n" to joined.size))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!short) EmblemBadge(c.rules.tier, c.rules.emblem, 56.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(c.rules.title, color = colors.ink, fontWeight = FontWeight.Bold)
            Text(
                listOf(texts.tier(c.rules.tier), texts.goals(c)).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.ink,
                maxLines = if (short) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            )
            // the page has the description with the details
            if (short) c.rules.description?.let { Note(it) }
            Note(if (short) count else "$count: ${joined.joinToString(", ")}")
        }
    }
}

/** Join, or that the rider did. */
@Composable
internal fun ChallengeJoin(n: CircleNote) {
    val kit = LocalChallenges.current ?: return
    challengeOf(kit, n) ?: return
    if (kit.controller.reading(n) { joinedTo(n) }.second) {
        val colors = DaftThemeTokens.colors
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(DaftIcons.Check, contentDescription = null, tint = colors.good)
            Text(daftString("ccha.youJoined"), color = colors.ink)
        }
    } else {
        PrimaryAction(daftString("ccha.join")) { kit.controller.joinFrom(n) }
    }
}

/** The top three, under a tile. */
@Composable
internal fun ChallengeTop(n: CircleNote) {
    val kit = LocalChallenges.current ?: return
    challengeOf(kit, n)?.let { ChallengeStandings(kit.controller, n.circle, it, top = 3) }
}

/** On the post's page: what the challenge asks, and its standings in the circle. */
@Composable
internal fun ChallengeBody(n: CircleNote) {
    val kit = LocalChallenges.current ?: return
    val c = challengeOf(kit, n) ?: return
    DaftCard(Modifier.feedWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ChallengeDetails(kit.controller, c, n.who, kit.actions.preferNativeMap, from = n)
            ChallengeStandings(kit.controller, n.circle, c)
        }
    }
}

/** Whether the rider can change this challenge itself, not only the words around it. */
@Composable
internal fun ownChallenge(n: CircleNote?): String? {
    val c = challengeOf(LocalChallenges.current ?: return null, n ?: return null) ?: return null
    return c.coordinate.takeIf { c.issuer == n.author && c.spec != null }
}

/** Posting one of the rider's challenges to a circle, or making a new one first. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChallengePostBox(kit: ChallengeKit, onStudio: () -> Unit, onClose: () -> Unit) {
    val ui = kit.controller.ui
    val scope = rememberCoroutineScope()
    val colors = DaftThemeTokens.colors
    val defs = kit.controller.reading { challenges.definitions() }
    val options = ui.reading { mayIn("challenges") }
    val feedCircle = ui.reading { feedCircle() }
    var circle by remember { mutableStateOf((options.firstOrNull { it.id == feedCircle } ?: options.firstOrNull())?.id.orEmpty()) }
    var picked by remember { mutableStateOf(defs.firstOrNull()?.coordinate) }
    val text = remember { MentionInput() }
    var sending by remember { mutableStateOf(false) }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(daftString("ccha.new"), style = MaterialTheme.typography.titleMedium, color = colors.ink, fontWeight = FontWeight.Bold)
            SecondaryAction(daftString("ccha.make"), onClick = onStudio)
            if (options.size > 1 && feedCircle == CirclesController.ALL) {
                Note(daftString("cpost.circle"))
                DaftChipSelect(options.map { it.id }, circle, { circle = it }, { id -> options.firstOrNull { it.id == id }?.name.orEmpty() }, daftString("cpost.circle"))
            } else {
                Note(daftString("cpost.inCircle", mapOf("circle" to ui.circleName(circle))))
            }
            val c = defs.firstOrNull { it.coordinate == picked }
            if (c == null) {
                Note(daftString("ccha.none"))
            } else {
                val texts = challengeTexts()
                Note(daftString("ccha.which"))
                DaftChipSelect(defs, c, { picked = it.coordinate }, { "${it.rules.title} · ${texts.tier(it.rules.tier)}" }, daftString("ccha.which"))
                MentionField(ui, text, circle, daftString("ccha.note"), minLines = 2, max = fit.daft.protocol.Circles.CIRCLE_NOTE_MAX)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c != null) {
                    PrimaryAction(daftString("ccha.send"), enabled = !sending && circle.isNotEmpty()) {
                        sending = true
                        scope.launch {
                            val sent = kit.controller.postTo(circle, c, text.value.text.trim(), text.named())
                            sending = false
                            if (sent) onClose()
                        }
                    }
                }
                QuietAction(daftString("common.cancel"), onClick = onClose)
            }
        }
    }
}
