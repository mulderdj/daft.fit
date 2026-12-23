package fit.daft.ui.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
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
    /** A tap explains the label where it is a glossary term. Not for a tile that has its own tap. */
    explain: Boolean = false,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val term = if (explain) rememberTerm(label) else null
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
            .then(if (term != null) Modifier.explains(term) else Modifier)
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
        val labelStyle = DaftNumericStyles.microLabel(DaftThemeTokens.monoFont)
        if (term != null) {
            DaftTermLabel(label.uppercase(), term, labelStyle, colors.muted, maxLines = 1)
        } else {
            Text(text = label.uppercase(), style = labelStyle, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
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
 *
 * The visual pill stays 36dp, but its touch target is padded to 48dp. Selection is announced:
 * [Role.Tab] and [Role.RadioButton] pills are `selectable` (one of a set), every other role is
 * `toggleable` (on/off). The selected state is shown by fill and a bold label, not colour alone.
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
    role: Role = Role.Checkbox,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)
    val bg = if (selected) accentColor else colors.surface2
    val fg = if (selected) onAccentColor else colors.ink
    val border = if (selected) accentColor else colors.borderControl
    val selection = if (role == Role.Tab || role == Role.RadioButton) {
        Modifier.selectable(selected = selected, role = role, onClick = onClick)
    } else {
        Modifier.toggleable(value = selected, role = role, onValueChange = { onClick() })
    }
    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 36.dp)
            .daftFocusRing(shape)
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, border, shape)
            .then(selection)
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
            fontWeight = if (selected) FontWeight.Bold else null,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Multi-option flat segmented control for 2-4 mutually exclusive options.
 *
 * Each segment is a 44dp `selectable` tab inside a 2dp frame, so the control is a 48dp target.
 * The selected segment shows fill, a bold label and an underline bar, so it never relies on colour
 * alone. With [enabled] false (e.g. a mode lock) taps are ignored and the control dims.
 * It never swaps itself for a dropdown: callers pick [DaftChipSelect] for long option sets.
 */
@Composable
fun <T> DaftSegmentedControl(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    labelOf: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    Row(
        modifier = modifier
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(colors.surface2, shape)
            .border(1.dp, colors.borderControl, shape)
            .padding(2.dp)
            .selectableGroup()
            // Left/Right (and Up/Down) move the selection while a segment has keyboard focus.
            .onPreviewKeyEvent { e ->
                if (!enabled || e.type != KeyEventType.KeyDown || options.isEmpty()) return@onPreviewKeyEvent false
                val step = when (e.key) {
                    Key.DirectionRight, Key.DirectionDown -> 1
                    Key.DirectionLeft, Key.DirectionUp -> -1
                    else -> return@onPreviewKeyEvent false
                }
                val i = options.indexOf(selected).coerceAtLeast(0)
                val next = (i + step).coerceIn(0, options.lastIndex)
                if (next != i) onSelect(options[next])
                true
            },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            val itemShape = RoundedCornerShape(DaftThemeTokens.radii.small)
            val fill = if (isSelected) colors.accentFill.copy(alpha = if (enabled) 1f else 0.5f) else Color.Transparent
            val ink = when {
                isSelected -> colors.onAccentFill
                enabled -> colors.muted
                else -> colors.muted.copy(alpha = 0.5f)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 44.dp)
                    .daftFocusRing(itemShape)
                    .clip(itemShape)
                    .background(fill, itemShape)
                    .selectable(
                        selected = isSelected,
                        enabled = enabled,
                        role = Role.Tab,
                        onClick = { onSelect(option) },
                    )
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labelOf(option),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else null,
                    color = ink,
                    // A long label ("Plus recap") wraps to a second line rather than losing its end.
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = if (isSelected) 4.dp else 0.dp),
                )
                if (isSelected) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .width(16.dp)
                            .height(2.dp)
                            .background(ink, RoundedCornerShape(1.dp)),
                    )
                }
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
    confirmDestructive: Boolean = false,
    /** An action pinned bottom-left, apart from Cancel/Confirm (e.g. a danger "Discard" text button). */
    leadingAction: (@Composable RowScope.() -> Unit)? = null,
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
                // The body scrolls, the title and actions stay pinned (no clipping in phone landscape).
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
                    content = content,
                )
                if (confirmLabel != null || dismissLabel != null || leadingAction != null) {
                    // Labels that do not fit next to each other go to a second line instead of being squeezed.
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2, Alignment.End),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (leadingAction != null) {
                            leadingAction()
                            Spacer(Modifier.weight(1f))
                        }
                        if (dismissLabel != null) {
                            OutlinedButton(
                                onClick = onDismissRequest,
                                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                                border = BorderStroke(1.dp, colors.borderControl),
                            ) {
                                Text(dismissLabel, color = colors.ink)
                            }
                        }
                        if (confirmLabel != null && onConfirm != null) {
                            Button(
                                onClick = onConfirm,
                                shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (confirmDestructive) colors.dangerFill else colors.accentFill,
                                    contentColor = if (confirmDestructive) colors.onDanger else colors.onAccentFill,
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
