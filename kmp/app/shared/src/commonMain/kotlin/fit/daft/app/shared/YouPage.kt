package fit.daft.app.shared

import fit.daft.ui.designsystem.tone
import fit.daft.ui.designsystem.DaftTone
import fit.daft.ui.designsystem.DaftGroupRow
import fit.daft.ui.designsystem.DaftGroupGap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPhoto
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** The rows of You: Totals, then the Capacitor app's six in their order. Each opens its own view with Back to You. */
enum class YouView(val titleKey: String, val target: String) {
    TOTALS("kmp.totals.title", "totals"),
    PROFILE("settings.profileThresholds", "profile"),
    EQUIPMENT("equipment.title", "equipment"),
    CHALLENGES("you.challenges", "challenges"),
    FOLLOWING("follow.title", "following"),
    CIRCLES("you.circles", "circles"),
    ATHLETES("rider.athletesOnDevice", "athletes"),
}

/**
 * You: title with the Settings gear, a card with the rider (photo, name, "This device only", ID and
 * Copy full ID, What others see), then the rows. A list on phones, a two-column grid on desktop.
 */
@Composable
internal fun YouHub(
    name: String,
    photo: ImageBitmap?,
    npub: String,
    hints: Map<YouView, String>,
    windowSizeClass: DaftWindowSizeClass,
    onOpenSettings: () -> Unit,
    onOpen: (YouView) -> Unit,
    /** What a paired computer asked and waits for; [onOpenRequests] opens them. */
    requests: Int = 0,
    onOpenRequests: () -> Unit = {},
    onOthersSee: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val clipboard = LocalClipboardManager.current
    val pad = if (windowSizeClass == DaftWindowSizeClass.COMPACT) spacing.s3 else spacing.s4
    Column(
        modifier = modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).daftPageInsets().padding(pad)
            .wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(spacing.s2),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(daftString("nav.you"), style = MaterialTheme.typography.headlineSmall, color = colors.ink, modifier = Modifier.weight(1f))
            IconButton(onClick = onOpenSettings, modifier = Modifier.daftFocusRing(RoundedCornerShape(24.dp))) {
                Icon(DaftIcons.Settings, contentDescription = daftString("nav.settings"), tint = colors.ink)
            }
        }
        // Rider card
        val tone = colors.tone(colors.accent)
        Column(
            Modifier.fillMaxWidth().background(tone.container, RoundedCornerShape(DaftThemeTokens.radii.card)).padding(spacing.s4),
            verticalArrangement = Arrangement.spacedBy(spacing.s3),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.s3), verticalAlignment = Alignment.CenterVertically) {
                DaftPhoto(name, photo, size = 64.dp, tone = DaftTone(colors.accentFill, colors.onAccentFill))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleLarge, color = tone.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(daftString("rider.thisDeviceOnly"), style = MaterialTheme.typography.bodySmall, color = tone.content)
                    if (npub.isNotBlank()) {
                        Text(
                            daftString("kmp.you.idLine", mapOf("id" to "${npub.take(12)}…${npub.takeLast(4)}")),
                            style = MaterialTheme.typography.bodySmall,
                            color = tone.content,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (npub.isNotBlank()) {
                Button(
                    onClick = { clipboard.setText(AnnotatedString(npub)) },
                    modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = tone.content, contentColor = tone.container),
                ) { Text(daftString("kmp.you.copyId")) }
                Button(
                    onClick = onOthersSee,
                    modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.surface, contentColor = colors.ink),
                ) { Text(daftString("kmp.sees.title")) }
            }
        }
        if (requests > 0) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(colors.surface).border(1.dp, colors.accent, shape)
                    .daftFocusRing(shape).clickable(onClick = onOpenRequests).padding(horizontal = spacing.s3),
                verticalAlignment = Alignment.CenterVertically,
            ) { Text(daftString("you.requests", mapOf("count" to "$requests")), color = colors.ink) }
        }
        val rows = YouView.entries
        val columns = if (windowSizeClass == DaftWindowSizeClass.EXPANDED) 2 else 1
        Row(Modifier.fillMaxWidth().padding(top = spacing.s2), horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
            // Two columns still read row by row, as before.
            repeat(columns) { column ->
                val here = rows.filterIndexed { i, _ -> i % columns == column }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(DaftGroupGap)) {
                    here.forEachIndexed { i, v -> DaftGroupRow(daftString(v.titleKey), hints[v].orEmpty(), v.icon, i, here.size, onClick = { onOpen(v) }) }
                }
            }
        }
    }
}

private val YouView.icon: ImageVector
    get() = when (this) {
        YouView.TOTALS -> DaftIcons.TrendingUp
        YouView.PROFILE -> DaftIcons.Bolt
        YouView.EQUIPMENT -> DaftIcons.DirectionsBike
        YouView.CHALLENGES -> DaftIcons.StarFill
        YouView.FOLLOWING -> DaftIcons.ThumbUp
        YouView.CIRCLES -> DaftIcons.ChatBubble
        YouView.ATHLETES -> DaftIcons.DirectionsRun
    }

/** Header of a You view: Back to You, the view's title, and an optional action on the right. */
@Composable
internal fun YouViewHeader(view: YouView, onBack: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    val colors = DaftThemeTokens.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = DaftThemeTokens.spacing.s2, vertical = DaftThemeTokens.spacing.s1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(DaftIcons.ArrowBack, contentDescription = daftString("you.back"), tint = colors.ink)
        }
        Text(
            daftString(view.titleKey),
            style = MaterialTheme.typography.titleLarge,
            color = colors.ink,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing?.invoke()
    }
}

/** The You view a notification or link target opens (`challenges` -> Challenges & Trophy Case, ...). */
internal fun youViewForTarget(open: String): YouView? = YouView.entries.firstOrNull { open == "you/${it.target}" || open == it.target && it != YouView.CIRCLES }
