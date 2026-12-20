package fit.daft.ui.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Flat-shade card container: tonal surface step + hairline border, zero blur shadow.
 */
@Composable
fun DaftCard(
    modifier: Modifier = Modifier,
    accentStripeColor: Color? = null,
    backgroundColor: Color = DaftThemeTokens.colors.surface,
    borderColor: Color = DaftThemeTokens.colors.line,
    contentPadding: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(backgroundColor, shape)
            .border(DaftThemeTokens.sizes.line, borderColor, shape),
    ) {
        if (accentStripeColor != null) {
            Box(
                modifier = Modifier
                    .width(DaftThemeTokens.sizes.stripe)
                    .background(accentStripeColor)
                    .align(Alignment.CenterVertically),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .then(if (contentPadding) Modifier.padding(DaftThemeTokens.spacing.s4) else Modifier),
            content = content,
        )
    }
}

/**
 * Uppercase tracked mono micro-label header for sections and cards.
 */
@Composable
fun DaftSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = DaftThemeTokens.spacing.s1),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title.uppercase(),
            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
            color = DaftThemeTokens.colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
                content = trailing,
            )
        }
    }
}

/**
 * Flat telemetry metric tile with Barlow Condensed tabular value, unit, and optional zone stripe.
 */
@Composable
fun DaftMetricTile(
    label: String,
    value: String,
    unit: String? = null,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    subtext: String? = null,
    hero: Boolean = false,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val valueStyle = if (hero) {
        DaftNumericStyles.hero(DaftThemeTokens.displayFont)
    } else {
        DaftNumericStyles.tile(DaftThemeTokens.displayFont)
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.surface, shape)
            .border(1.dp, colors.line, shape)
            .padding(
                horizontal = DaftThemeTokens.spacing.s3,
                vertical = DaftThemeTokens.spacing.s2,
            ),
    ) {
        if (accentColor != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(accentColor),
            )
            Spacer(Modifier.height(DaftThemeTokens.spacing.s1))
        }
        Text(
            text = label.uppercase(),
            style = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont),
            color = colors.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = value,
                style = valueStyle,
                color = accentColor ?: colors.ink,
                maxLines = 1,
            )
            if (!unit.isNullOrBlank()) {
                Text(
                    text = unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.muted,
                    modifier = Modifier.padding(bottom = if (hero) 10.dp else 5.dp),
                )
            }
        }
        if (!subtext.isNullOrBlank()) {
            Text(
                text = subtext,
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Crisp 2 dp power-zone badge (`Z1`..`Z7`) using the WCAG-tuned zone palette.
 */
@Composable
fun DaftZoneBadge(
    zone: Int,
    modifier: Modifier = Modifier,
    label: String? = null,
) {
    val clamped = zone.coerceIn(1, 7)
    val zones = DaftThemeTokens.zones
    val bg = zones.fillColor(clamped)
    val fg = zones.onZone
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)
    Box(
        modifier = modifier
            .background(bg, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = (label ?: "Z$clamped").uppercase(),
            style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont),
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Crisp flat toggle chip replacing rounded pill toggles.
 */
@Composable
fun DaftPillToggle(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    accentColor: Color = DaftThemeTokens.colors.accentFill,
    onAccentColor: Color = DaftThemeTokens.colors.onAccentFill,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)
    val bg = if (selected) accentColor else colors.surface2
    val fg = if (selected) onAccentColor else colors.ink
    val border = if (selected) accentColor else colors.borderControl
    Row(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Multi-option flat segmented control.
 */
@Composable
fun <T> DaftSegmentedControl(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    labelOf: (T) -> String,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = modifier
            .clip(shape)
            .background(colors.surface2, shape)
            .border(1.dp, colors.borderControl, shape)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val itemShape = RoundedCornerShape(DaftThemeTokens.radii.small)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(itemShape)
                    .background(if (isSelected) colors.accentFill else Color.Transparent, itemShape)
                    .clickable { onSelect(option) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labelOf(option),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) colors.onAccentFill else colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Flat-shade modal dialog with hairline control border.
 */
@Composable
fun DaftDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmLabel: String? = null,
    onConfirm: (() -> Unit)? = null,
    dismissLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            color = colors.surface,
            shape = shape,
            border = BorderStroke(1.dp, colors.borderControl),
        ) {
            Column(
                modifier = Modifier.padding(DaftThemeTokens.spacing.s5),
                verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.ink,
                )
                content()
                if (confirmLabel != null || dismissLabel != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (dismissLabel != null) {
                            OutlinedButton(
                                onClick = onDismissRequest,
                                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                                border = BorderStroke(1.dp, colors.borderControl),
                            ) {
                                Text(dismissLabel, color = colors.ink)
                            }
                            Spacer(Modifier.width(DaftThemeTokens.spacing.s2))
                        }
                        if (confirmLabel != null && onConfirm != null) {
                            Button(
                                onClick = onConfirm,
                                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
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
    }
}

/**
 * Clean flat empty state with vector icon (never emojis).
 */
@Composable
fun DaftEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = DaftIcons.Description,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = DaftThemeTokens.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(DaftThemeTokens.spacing.s5),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.muted,
            modifier = Modifier.size(32.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.ink,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.muted,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(DaftThemeTokens.spacing.s1))
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                border = BorderStroke(1.dp, colors.borderControl),
            ) {
                Text(actionLabel, color = colors.ink)
            }
        }
    }
}

/**
 * Clean flat error state with danger border and optional retry button.
 */
@Composable
fun DaftErrorState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    retryLabel: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val colors = DaftThemeTokens.colors
    DaftCard(
        modifier = modifier,
        borderColor = colors.danger,
        backgroundColor = colors.surface,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
            ) {
                Icon(
                    imageVector = DaftIcons.Close,
                    contentDescription = null,
                    tint = colors.danger,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.danger,
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink,
            )
            if (retryLabel != null && onRetry != null) {
                OutlinedButton(
                    onClick = onRetry,
                    shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                    border = BorderStroke(1.dp, colors.danger),
                ) {
                    Text(retryLabel, color = colors.danger)
                }
            }
        }
    }
}
