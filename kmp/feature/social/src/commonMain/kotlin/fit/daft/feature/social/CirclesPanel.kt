package fit.daft.feature.social

import fit.daft.ui.designsystem.DaftFold
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.protocol.CircleRules
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.grading.QrCode
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.shortKey
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftQrMatrix
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.qrModules

/**
 * You > Circles: invites, the circles with their members and what each sees, a new circle, joining
 * by link, and the rider's own ID to give to a circle's owner. Ported from `views/circles-panel.js`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CirclesPanel(controller: CirclesController) {
    val colors = DaftThemeTokens.colors
    val clipboard = LocalClipboardManager.current
    val list = controller.reading { circles.list().filter { it.status != "left" } }
    val invites = controller.reading { circles.invites() }
    var link by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(controller) { controller.refresh() }

    link?.let { url ->
        DaftDialog(title = daftString("kmp.social.circleInviteQr"), onDismissRequest = { link = null }, dismissLabel = daftString("common.close")) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
                DaftQrMatrix(remember(url) { runCatching { qrModules(QrCode.qrMatrix(url)) }.getOrNull() }, daftString("kmp.social.circleInviteQrCode"))
                Text(url, style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    if (invites.isNotEmpty()) {
        DaftCard {
            invites.forEach { inv ->
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(daftString("share.invitedTo", mapOf("name" to inv.name.ifBlank { shortKey(inv.circle) })), color = colors.ink)
                    PrimaryAction(daftString("share.join")) { controller.accept(inv) }
                    QuietAction(daftString("share.decline")) { controller.decline(inv) }
                }
            }
        }
    }

    list.forEach { c ->
        CircleCard(controller, c, onLink = {
            controller.inviteUrl(c.id)?.let {
                clipboard.setText(AnnotatedString(it))
                controller.say("share.linkCopied")
                link = it
            }
        })
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("share.newCircle"))
            var name by rememberSaveable { mutableStateOf("") }
            var mutual by rememberSaveable { mutableStateOf(true) }
            Field(name, { name = it.take(60) }, daftString("share.circleName"))
            DaftSwitchRow(daftString("share.mutual"), mutual, { mutual = it })
            PrimaryAction(daftString("share.newCircle"), enabled = name.isNotBlank()) {
                controller.create(name, mutual)
                name = ""
            }
            HorizontalDivider(color = colors.line)
            var invite by rememberSaveable { mutableStateOf("") }
            Field(invite, { invite = it }, daftString("share.joinLink"), placeholder = "daftfit://circle?…")
            SecondaryAction(daftString("share.join"), enabled = invite.isNotBlank()) { if (controller.join(invite)) invite = "" }
        }
    }

    DaftCard {
        val refreshing by controller.refreshing.collectAsState()
        QuietAction(daftString("share.check"), enabled = !refreshing) { controller.check() }
        val key = controller.reading { myKey() }
        if (key.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Note(daftString("rider.daftPubkey"))
                    Text("${key.take(16)}…${key.takeLast(8)}", style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink, maxLines = 1)
                }
                QuietAction(daftString("rider.copyFullHex")) {
                    clipboard.setText(AnnotatedString(key))
                    controller.say("rider.copiedPubkey")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CircleCard(controller: CirclesController, c: CircleRecord, onLink: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val names = controller.reading(c.id) { circles.memberNames(c.id, all = true).associate { it.pubkey to it.name } }
    val admins = controller.reading(c.id) { circles.adminsOf(c.id) }
    val me = controller.myKey()
    fun who(pk: String) = names[pk] ?: shortKey(pk)
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(c.name, style = MaterialTheme.typography.titleMedium, color = colors.ink, fontWeight = FontWeight.Bold)
            Note("${daftString("share.circleStatus.${c.status}")} · ${daftString("share.members", mapOf("n" to "${c.memberKeys.size}"))}")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.isOwner) {
                    SecondaryAction(daftString("share.copyLink"), onClick = onLink)
                } else if (c.status != "removed") {
                    ConfirmAction(daftString("share.leave"), daftString("kmp.social.leaveCircle", mapOf("name" to c.name)), daftString("kmp.social.leaveCircleNote")) { controller.leave(c.id) }
                }
            }
            if (c.isOwner) {
                c.pendingKeys.forEach { pk ->
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(daftString("share.waiting", mapOf("who" to who(pk))), color = colors.ink)
                        PrimaryAction(daftString("share.approve")) { controller.approve(c.id, pk) }
                        QuietAction(daftString("share.decline")) { controller.remove(c.id, pk) }
                    }
                }
            }
            if (c.isActive) {
                MembersFold(controller, c, admins, me, ::who)
                SeesFold(controller, c)
                DaftSwitchRow(daftString("circles.pin"), controller.reading(c.id) { isPinned(c.id) }, { controller.setPinned(c.id, it) })
                DaftSwitchRow(daftString("beacon.notifyToggle"), controller.reading(c.id) { notifiesFor(c.id) }, { controller.setNotify(c.id, it) })
                RulesFold(controller, c, admin = me in admins)
            }
        }
    }
}

/** A quiet button that asks first. */
@Composable
internal fun ConfirmAction(label: String, title: String, message: String, enabled: Boolean = true, onConfirm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    QuietAction(label, enabled = enabled, danger = true) { asking = true }
    if (asking) {
        DaftDialog(
            title = title, onDismissRequest = { asking = false }, dismissLabel = daftString("common.cancel"), confirmLabel = label, confirmDestructive = true,
            onConfirm = {
                asking = false
                onConfirm()
            },
        ) { Text(message, color = DaftThemeTokens.colors.ink) }
    }
}

/** The members: follow them, and for the owner make them admin, take them out, or invite one by their ID. */
@Composable
private fun MembersFold(controller: CirclesController, c: CircleRecord, admins: List<String>, me: String, who: (String) -> String) {
    val colors = DaftThemeTokens.colors
    val followed = controller.reading { followed().map { it.pubkey }.toSet() }
    val others = c.memberKeys.filter { it != me }
    if (others.isEmpty() && !c.isOwner) return
    DaftFold(daftString("follow.members")) {
        others.forEach { pk ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MemberAvatar(controller, pk, who(pk), null)
                Text(who(pk), Modifier.weight(1f), color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (pk in admins) Tag(daftString("share.admin"))
                if (pk in followed) {
                    Tag(daftString("follow.following"))
                } else {
                    QuietAction(daftString("follow.follow")) { controller.followMember(fit.daft.sync.social.MemberName(pk, who(pk))) }
                }
                if (c.isOwner) {
                    DaftOverflowMenu(
                        items = listOf(
                            DaftMenuItem(daftString(if (pk in admins) "share.unAdmin" else "share.makeAdmin")) { controller.setAdmin(c.id, pk, pk !in admins) },
                            DaftMenuItem(
                                daftString("share.remove"), destructive = true,
                                confirm = DaftConfirm(
                                    title = daftString("kmp.social.removeMember", mapOf("name" to who(pk))), message = daftString("kmp.social.removeMemberNote"),
                                    confirmLabel = daftString("share.remove"), dismissLabel = daftString("common.cancel"),
                                ),
                            ) { controller.remove(c.id, pk) },
                        ),
                        contentDescription = "${daftString("cpost.options")}: ${who(pk)}",
                    )
                }
            }
        }
        if (c.isOwner) {
            var key by rememberSaveable(c.id) { mutableStateOf("") }
            Field(key, { key = it.trim() }, daftString("share.inviteKey"))
            SecondaryAction(daftString("share.invite"), enabled = ProtocolValidation.isPubkeyHex(key.lowercase())) {
                controller.invite(c.id, key)
                key = ""
            }
        }
    }
}

/** What this circle sees of the rider's own rides. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeesFold(controller: CirclesController, c: CircleRecord) {
    DaftFold(daftString("share.circleSees")) {
        val now = controller.reading(c.id) { circles.categoriesOf(c.id).toMap() }
        val own = controller.reading(c.id) { hasOwnCategories(c.id) }
        Note("${daftString(if (own) "share.circleOwn" else "share.circleDefault")} ${daftString("share.catsNote")}")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryAction(daftString("share.presetCoach")) { controller.setCategories(c.id, ShareSwitches.COACH) }
            SecondaryAction(daftString("share.presetBuddies")) { controller.setCategories(c.id, ShareSwitches.BUDDIES) }
            if (own) QuietAction(daftString("share.useDefault")) { controller.setCategories(c.id, null) }
        }
        @Composable
        fun switch(cat: String) = DaftSwitchRow(
            daftString(ShareSwitches.label(cat)), now[cat] == true, { controller.setCategories(c.id, mapOf(cat to it)) },
            supportingText = ShareSwitches.HINTS[cat]?.let { daftString(it) },
        )
        switch("file")
        ShareSwitches.GROUPS.forEach { (title, cats) ->
            DaftSectionHeader(daftString(title))
            cats.forEach { switch(it) }
        }
    }
}

/** Who may post what: the owner sets it, members read it. */
@Composable
private fun RulesFold(controller: CirclesController, c: CircleRecord, admin: Boolean) {
    val rules = controller.reading(c.id) { circles.rulesOf(c.id) }
    DaftFold(daftString("share.whoPosts")) {
        Note(daftString(if (c.isOwner) "share.rulesNote" else "share.rulesByOwner") + if (!c.isOwner && admin) " ${daftString("share.youAdmin")}" else "")
        val who = mapOf("admins" to daftString("share.whoAdmins"), "all" to daftString("share.whoAll"))
        RuleRow(daftString("share.ruleAnnounce"), who, rules.announce, c.isOwner) { v -> controller.setRules(c.id) { it.copy(announce = v) } }
        RuleRow(daftString("share.ruleRides"), who, rules.rides, c.isOwner) { v -> controller.setRules(c.id) { it.copy(rides = v) } }
        RuleRow(daftString("share.ruleChallenges"), who, rules.challenges, c.isOwner) { v -> controller.setRules(c.id) { it.copy(challenges = v) } }
        val live = mapOf("normal" to daftString("share.liveNormal"), "coach" to daftString("share.liveCoach"))
        RuleRow(daftString("share.ruleLive"), live, rules.live ?: "normal", c.isOwner) { v -> controller.setRules(c.id) { r: CircleRules -> r.copy(live = v) } }
    }
}

@Composable
private fun RuleRow(label: String, options: Map<String, String>, value: String, editable: Boolean, onSelect: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = colors.ink)
        if (editable) {
            DaftChipSelect(options.keys.toList(), value, onSelect, { options[it].orEmpty() }, contentDescription = label)
        } else {
            Text(options[value].orEmpty(), color = colors.ink, fontWeight = FontWeight.SemiBold)
        }
    }
}
