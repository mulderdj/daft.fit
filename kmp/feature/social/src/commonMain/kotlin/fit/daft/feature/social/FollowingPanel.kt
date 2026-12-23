package fit.daft.feature.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.protocol.grading.QrCode
import fit.daft.sync.social.shortKey
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftQrMatrix
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.qrModules

/**
 * You > Following: the rider's own link, who they follow, sharing earlier rides, and what they
 * shared with whom. Ported from `views/following-panel.js`.
 *
 * @param onShowShared opens My feed with only the rides shared with this audience
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowingPanel(controller: CirclesController, onShowShared: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    val clipboard = LocalClipboardManager.current
    val busy by controller.busy.collectAsState()
    val progress by controller.progress.collectAsState()
    LaunchedEffect(controller) { controller.refresh() }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Note(daftString("follow.intro"))
            val link = controller.reading { myLink() }
            if (link.isNotEmpty()) {
                var showCode by remember { mutableStateOf(false) }
                Note(daftString("follow.yourLink"))
                Text(link, style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
            val list = controller.reading { followed().map { it to circles.isMutual(it.pubkey) } }
            if (list.isEmpty()) Note(daftString("follow.none"))
            list.forEach { (f, mutual) ->
                val who = f.label.ifBlank { shortKey(f.pubkey) }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MemberAvatar(controller, f.pubkey, who, null)
                    Text(who, Modifier.weight(1f), color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (mutual) Tag(daftString("follow.mutual"))
                    QuietAction(daftString("follow.unfollow")) { controller.unfollow(f.pubkey) }
                }
            }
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
