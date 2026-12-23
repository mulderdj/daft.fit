package fit.daft.app.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftPhoto
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** The six rows of You, in the Capacitor app's order. Each opens its own view with Back to You. */
enum class YouView(val titleKey: String, val target: String) {
    PROFILE("settings.profileThresholds", "profile"),
    EQUIPMENT("equipment.title", "equipment"),
    CHALLENGES("you.challenges", "challenges"),
    FOLLOWING("follow.title", "following"),
    CIRCLES("you.circles", "circles"),
    ATHLETES("rider.athletesOnDevice", "athletes"),
}

/**
 * You: title with the Settings gear, a card with the rider (photo, name, "This device only", ID and
 * Copy full ID), then the six rows. A list on phones, a two-column grid on desktop.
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
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val spacing = DaftThemeTokens.spacing
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val clipboard = LocalClipboardManager.current
    val pad = if (windowSizeClass == DaftWindowSizeClass.COMPACT) spacing.s3 else spacing.s4
    Column(
        modifier = modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).padding(pad)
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
        Row(
            modifier = Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.line, shape).padding(spacing.s3),
            horizontalArrangement = Arrangement.spacedBy(spacing.s3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DaftPhoto(name, photo, size = 56.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(daftString("rider.thisDeviceOnly"), style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont), color = colors.muted)
                if (npub.isNotBlank()) {
                    Text(
                        daftString("kmp.you.idLine", mapOf("id" to "${npub.take(12)}…${npub.takeLast(4)}")),
                        style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                        color = colors.muted,
                        maxLines = 1,
                    )
                    TextButton(onClick = { clipboard.setText(AnnotatedString(npub)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(daftString("kmp.you.copyId"), color = colors.accent)
                    }
                }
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
        if (windowSizeClass == DaftWindowSizeClass.EXPANDED) {
            for (pair in rows.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing.s2)) {
                    for (v in pair) YouRow(v, hints[v].orEmpty(), { onOpen(v) }, Modifier.weight(1f))
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        } else {
            rows.forEach { v -> YouRow(v, hints[v].orEmpty(), { onOpen(v) }, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun YouRow(view: YouView, hint: String, onClick: () -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = modifier
            .heightIn(min = 64.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.line, shape)
            .daftFocusRing(shape)
            .clickable(onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = DaftThemeTokens.spacing.s3, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(daftString(view.titleKey), style = MaterialTheme.typography.titleMedium, color = colors.accent)
            if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 2)
        }
        Icon(DaftIcons.ChevronRight, contentDescription = null, tint = colors.muted)
    }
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
