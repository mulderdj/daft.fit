package fit.daft.feature.social

import fit.daft.ui.designsystem.i18n.daftString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Confirmation preview dialog for `daftfit://` deep links (`pair`, `circle`, `challenge`, `cp`, `club`).
 * Strictly preview-only until the user explicitly confirms; Cancel dismisses with zero side effects.
 */
@Composable
fun DeepLinkPreviewDialog(
    preview: DeepLinkPreview,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onCancel) {
        DeepLinkPreviewDialogContent(
            preview = preview,
            onCancel = onCancel,
            onConfirm = onConfirm,
        )
    }
}

@Composable
fun DeepLinkPreviewDialogContent(
    preview: DeepLinkPreview,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val isInvalid = preview is DeepLinkPreview.Invalid

    val (title, confirmLabel, rows) = when (preview) {
        is DeepLinkPreview.Pair -> Triple(
            daftString("kmp.social.pairDevice"),
            daftString("kmp.social.confirmPairing"),
            listOf(
                daftString("kmp.social.phoneId") to preview.phoneShortId,
                daftString("kmp.social.hosts") to preview.hosts.joinToString(", ").ifBlank { "--" },
                daftString("kmp.social.port") to preview.port.toString(),
                "Access" to preview.access,
                daftString("kmp.social.expiresIn") to "${preview.secondsLeft.coerceAtLeast(0L)} s",
            ),
        )
        is DeepLinkPreview.Circle -> Triple(
            daftString("kmp.social.joinCircleInvite"),
            daftString("kmp.social.joinCircle"),
            listOf(
                "Circle" to preview.invite.name,
                "Owner" to preview.invite.owner.take(16) + "...",
                daftString("kmp.social.mutualFollow") to if (preview.invite.mutual) daftString("kmp.social.yes") else daftString("kmp.social.no"),
                "Relays" to preview.invite.relays.size.toString(),
            ),
        )
        is DeepLinkPreview.ChallengePreview -> Triple(
            daftString("kmp.social.addChallenge"),
            daftString("kmp.social.addChallenge"),
            listOf(
                "Title" to preview.challenge.rules.title,
                "Sport" to preview.challenge.rules.sport,
                "Tier" to preview.challenge.rules.tier,
                "Issuer" to preview.challenge.issuer.take(16) + "...",
            ),
        )
        is DeepLinkPreview.ChallengePointerPreview -> Triple(
            daftString("kmp.social.challengeLink"),
            daftString("kmp.social.openChallenge"),
            listOf(
                "Title" to preview.pointer.title,
                "Sport" to preview.pointer.sport,
                "Issuer" to preview.pointer.issuer.take(16) + "...",
            ),
        )
        is DeepLinkPreview.Club -> Triple(
            daftString("kmp.social.addClub"),
            daftString("kmp.social.followClub"),
            listOf(
                "Club" to preview.club.card.name,
                "Issuer" to preview.club.issuer.take(16) + "...",
            ),
        )
        is DeepLinkPreview.Invalid -> Triple(
            daftString("kmp.social.invalidLink"),
            "Confirm",
            listOf(
                "Code" to preview.code,
                "Reason" to preview.message,
            ),
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.surface,
        shape = shape,
        border = BorderStroke(1.dp, if (isInvalid) colors.danger else colors.borderControl),
    ) {
        Column(
            modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
            verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Icon(
                    imageVector = if (isInvalid) DaftIcons.Close else DaftIcons.Lock,
                    contentDescription = null,
                    tint = if (isInvalid) colors.danger else colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
            }

            Text(
                text = if (isInvalid) {
                    daftString("kmp.social.thisLinkCouldNot")
                } else {
                    "Preview only. Nothing is joined, followed, or paired until you confirm."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.recessed, shape)
                    .border(1.dp, colors.line, shape)
                    .padding(DaftThemeTokens.spacing.s3),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                rows.forEach { (k, v) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = k.uppercase(),
                            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
                            color = colors.muted,
                        )
                        Text(
                            text = v,
                            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
                            color = colors.ink,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = shape,
                    border = BorderStroke(1.dp, colors.borderControl),
                ) {
                    Text(daftString("common.cancel"), color = colors.ink)
                }
                if (!isInvalid) {
                    Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                    Button(
                        onClick = onConfirm,
                        shape = shape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentFill,
                            contentColor = colors.onAccentFill,
                        ),
                    ) {
                        Text(confirmLabel)
                    }
                }
            }
        }
    }
}
