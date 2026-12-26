package fit.daft.feature.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fit.daft.sync.social.CardAudience
import fit.daft.sync.social.CardParts
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.i18n.daftString

private class PartSwitch(val key: String, val on: (CardParts) -> Boolean, val set: (CardParts, Boolean) -> CardParts)

private val TOTALS = PartSwitch("totals", { it.totals }) { p, on -> p.copy(totals = on) }
private val WEEKS = PartSwitch("weeks", { it.weeks }) { p, on -> p.copy(weeks = on) }
private val COACH_ONLY = listOf(
    PartSwitch("form", { it.form }) { p, on -> p.copy(form = on) },
    PartSwitch("plan", { it.plan }) { p, on -> p.copy(plan = on) },
    PartSwitch("power", { it.power }) { p, on -> p.copy(power = on) },
    PartSwitch("health", { it.health }) { p, on -> p.copy(health = on) },
)

/** You > What others see: which figures go to followers, mutual followers and the coach, with a preview of each. */
@Composable
fun WhatOthersSeePage(profiles: ProfilesController, ownPhoto: ImageBitmap?, onBack: () -> Unit) {
    var audience by rememberSaveable { mutableStateOf(CardAudience.MUTUAL) }
    var preview by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(profiles) { profiles.sync() }
    if (preview) {
        OnBack { preview = false }
        ProfilePreview(profiles, audience, ownPhoto) { preview = false }
        return
    }
    val shares = profiles.reading { shares() }
    val coach = shares.coach
    val coachName = coach?.let { profiles.reading(it.pubkey) { nameOf(it.pubkey) } }.orEmpty()
    ProfileScaffold(daftString("kmp.sees.title"), onBack) {
        val labels = mapOf(
            CardAudience.PUBLIC to daftString("kmp.sees.followers"),
            CardAudience.MUTUAL to daftString("follow.mutual"),
            CardAudience.COACH to daftString("kmp.sees.coach"),
        )
        DaftSegmentedControl(CardAudience.entries, audience, { audience = it }, { labels.getValue(it) }, Modifier.fillMaxWidth())
        Note(
            when {
                audience == CardAudience.PUBLIC -> daftString("kmp.sees.whoFollowers")
                audience == CardAudience.MUTUAL -> daftString("kmp.sees.whoMutual")
                coach == null -> daftString("kmp.sees.whoCoachNone")
                else -> daftString("kmp.sees.whoCoach", mapOf("name" to coachName))
            },
        )
        if (audience == CardAudience.COACH) PickCoach(profiles, coach?.pubkey)
        if (audience != CardAudience.COACH || coach != null) {
            val parts = when (audience) {
                CardAudience.PUBLIC -> shares.public
                CardAudience.MUTUAL -> shares.mutual
                CardAudience.COACH -> shares.coachParts
            }
            DaftCard {
                (listOf(TOTALS, WEEKS) + if (audience == CardAudience.COACH) COACH_ONLY else emptyList()).forEach { s ->
                    DaftSwitchRow(
                        daftString("kmp.sees.${s.key}"), s.on(parts), { profiles.setParts(audience, s.set(parts, it)) },
                        supportingText = daftString("kmp.sees.${s.key}Hint"),
                    )
                }
            }
        }
        // These have their own place to choose, so a switch here would promise too much.
        DaftCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Fixed(daftString("kmp.sees.activities"), daftString(if (audience == CardAudience.PUBLIC) "kmp.sees.activitiesPublic" else "kmp.sees.activitiesShared"))
                Fixed(daftString("kmp.sees.medals"), daftString("kmp.sees.medalsHint"))
            }
        }
        if (audience != CardAudience.COACH || coach != null) PrimaryAction(daftString("kmp.sees.preview"), Modifier.fillMaxWidth()) { preview = true }
        if (audience == CardAudience.COACH && coach != null) {
            ConfirmAction(
                daftString("kmp.sees.stop", mapOf("name" to coachName)), daftString("kmp.sees.stopTitle", mapOf("name" to coachName)), daftString("kmp.sees.offNote"),
            ) { profiles.endCoach() }
        }
        Note(daftString("kmp.sees.offNote"))
    }
}

@Composable
private fun Fixed(title: String, hint: String) = Column {
    Text(title, color = DaftThemeTokens.colors.ink)
    Note(hint)
}

@Composable
private fun PickCoach(profiles: ProfilesController, now: String?) {
    val people = profiles.reading { following().filter { it.mutual } }
    var picking by remember { mutableStateOf(false) }
    if (people.isEmpty() && now == null) return Note(daftString("kmp.sees.coachNeedsMutual"))
    if (people.none { it.pubkey != now }) return
    val label = daftString(if (now == null) "kmp.sees.pickCoach" else "kmp.sees.changeCoach")
    if (now == null) PrimaryAction(label) { picking = true } else SecondaryAction(label) { picking = true }
    if (picking) {
        DaftDialog(title = daftString("kmp.sees.pickCoach"), onDismissRequest = { picking = false }, dismissLabel = daftString("common.cancel")) {
            Note(daftString("kmp.sees.pickNote"))
            people.filter { it.pubkey != now }.forEach { p ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) {
                        picking = false
                        profiles.setCoach(p.pubkey)
                    },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CompositionLocalProvider(LocalOpenRider provides null) { MemberAvatar(profiles.ui, p.pubkey, p.name, null, 40.dp) }
                    Text(p.name, color = DaftThemeTokens.colors.ink)
                }
            }
        }
    }
}
