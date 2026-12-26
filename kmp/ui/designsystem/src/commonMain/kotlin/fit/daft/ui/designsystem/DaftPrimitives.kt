package fit.daft.ui.designsystem

import androidx.compose.ui.text.TextStyle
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.window.Dialog
import fit.daft.ui.designsystem.icons.DaftIcons

/**
 * Card: told apart from the page by its fill. A [borderColor] is for a card that needs attention
 * (a warning, an error, a choice in hand), never plain decoration.
 */
@Composable
fun DaftCard(
    modifier: Modifier = Modifier,
    accentStripeColor: Color? = null,
    backgroundColor: Color = DaftThemeTokens.colors.surface,
    borderColor: Color? = null,
    contentPadding: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(DaftThemeTokens.radii.card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(backgroundColor, shape)
            .then(if (borderColor != null) Modifier.border(DaftThemeTokens.sizes.line, borderColor, shape) else Modifier)
            .then(if (accentStripeColor != null) Modifier.drawBehind { accentMark(accentStripeColor) } else Modifier)
            .then(if (contentPadding) Modifier.padding(DaftThemeTokens.spacing.s4) else Modifier),
        content = content,
    )
}

/** The short rounded mark at a card's left edge. */
private fun DrawScope.accentMark(color: Color) {
    val inset = 14.dp.toPx()
    val width = 4.dp.toPx()
    drawRoundRect(color, Offset(6.dp.toPx(), inset), Size(width, (size.height - inset * 2).coerceAtLeast(width)), CornerRadius(width / 2))
}

/** Small label above a section or at the top of a card. */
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
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = DaftThemeTokens.colors.ink,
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
 * Metric tile: label, tabular value and unit. With an [accentColor] the whole tile takes that tone.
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
    /** The colour as it is, for the one tile that is read at a glance (the power zone). Goes before [accentColor]. */
    solidColor: Color? = null,
    /** Small text across from the label. */
    trailing: String? = null,
    /** A tap explains the label where it is a glossary term. Not for a tile that has its own tap. */
    explain: Boolean = false,
    /** The size of the small texts against the number's: in a large tile they grow less than the number does. */
    labelScale: Float = 1f,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(if (hero) DaftThemeTokens.radii.large else DaftThemeTokens.radii.medium)
    val term = if (explain) rememberTerm(label) else null
    val tone = solidColor?.let { DaftTone(it, onSolid(it)) } ?: accentColor?.let { colors.tone(it) }
    val quiet = tone?.content ?: colors.muted
    val valueStyle = if (hero) {
        DaftNumericStyles.hero(DaftThemeTokens.displayFont)
    } else {
        DaftNumericStyles.tile(DaftThemeTokens.displayFont)
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(tone?.container ?: colors.surface, shape)
            .then(if (term != null) Modifier.explains(term) else Modifier)
            .padding(horizontal = if (hero) 20.dp else 14.dp, vertical = if (hero) 14.dp else 10.dp),
        // In a tall tile the number sits at the bottom.
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        fun TextStyle.small() = if (labelScale == 1f) this else copy(fontSize = fontSize * labelScale, lineHeight = lineHeight * labelScale)
        val labelStyle = DaftNumericStyles.label(DaftThemeTokens.labelFont).small()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (term != null) {
                DaftTermLabel(label, term, labelStyle, quiet, maxLines = 1)
            } else {
                Text(text = label, style = labelStyle, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = trailing != null))
            }
            if (trailing != null) Text(trailing, style = labelStyle, color = quiet, maxLines = 1)
        }
        Row(
            modifier = if (hero) Modifier.weight(1f, fill = false) else Modifier,
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = value,
                style = valueStyle,
                color = tone?.content ?: colors.ink,
                maxLines = 1,
                // The hero number takes the room its tile has; the others only shrink when they don't fit.
                autoSize = if (hero) {
                    TextAutoSize.StepBased(minFontSize = 32.sp, maxFontSize = 96.sp, stepSize = 2.sp)
                } else {
                    TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = valueStyle.fontSize, stepSize = 1.sp)
                },
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!unit.isNullOrBlank()) {
                Text(
                    text = unit,
                    style = if (hero) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall,
                    color = quiet,
                    modifier = Modifier.padding(bottom = if (hero) 10.dp else 5.dp),
                )
            }
        }
        if (!subtext.isNullOrBlank()) {
            Text(
                text = subtext,
                style = if (hero) labelStyle else MaterialTheme.typography.bodySmall.small(),
                color = quiet,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Power-zone badge (`Z1`..`Z7`) using the WCAG-tuned zone palette.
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
            text = label ?: "Z$clamped",
            style = DaftNumericStyles.value(DaftThemeTokens.labelFont),
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Toggle chip.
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
 * Connected buttons for 2-4 mutually exclusive options.
 *
 * Each segment is a 48dp `selectable` tab. The selected one turns fully round, filled and bold, so
 * it never relies on colour alone. With [enabled] false (e.g. a mode lock) taps are ignored and the control dims.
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
    Row(
        modifier = modifier
            .height(IntrinsicSize.Min)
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
        options.forEachIndexed { i, option ->
            val isSelected = option == selected
            val itemShape = connectedShape(isSelected, first = i == 0, last = i == options.lastIndex)
            val fill = if (isSelected) colors.accentFill.copy(alpha = if (enabled) 1f else 0.5f) else colors.surface2
            val ink = when {
                isSelected -> colors.onAccentFill
                enabled -> colors.muted
                else -> colors.muted.copy(alpha = 0.5f)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 48.dp)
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
                val label = labelOf(option)
                val labelStyle = MaterialTheme.typography.labelMedium
                Text(
                    text = label,
                    style = labelStyle,
                    fontWeight = if (isSelected) FontWeight.Bold else null,
                    color = ink,
                    // A long label ("Plus recap") wraps to a second line; a single word shrinks instead of breaking.
                    maxLines = if (' ' in label) 2 else 1,
                    softWrap = ' ' in label,
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = labelStyle.fontSize, stepSize = 0.5.sp),
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One button of a connected row: fully round when selected, else round only at the row's ends. */
@Composable
internal fun connectedShape(selected: Boolean, first: Boolean, last: Boolean): Shape {
    val inner = DaftThemeTokens.radii.small
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val start by animateDpAsState(if (selected || first) CONNECTED_ROUND else inner, spec)
    val end by animateDpAsState(if (selected || last) CONNECTED_ROUND else inner, spec)
    // The spring overshoots: a corner is never smaller than none.
    val s = start.coerceAtLeast(0.dp)
    val e = end.coerceAtLeast(0.dp)
    return RoundedCornerShape(topStart = s, bottomStart = s, topEnd = e, bottomEnd = e)
}

private val CONNECTED_ROUND = 24.dp

/** Modal dialog. */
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
    val shape = RoundedCornerShape(DaftThemeTokens.radii.large)
    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            color = colors.surface,
            shape = shape,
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
                            FilledTonalButton(
                                onClick = onDismissRequest,
                            ) {
                                Text(dismissLabel, color = colors.ink)
                            }
                        }
                        if (confirmLabel != null && onConfirm != null) {
                            Button(
                                onClick = onConfirm,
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
 * Empty state with vector icon (never emojis).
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
            FilledTonalButton(
                onClick = onAction,
            ) {
                Text(actionLabel, color = colors.ink)
            }
        }
    }
}

/**
 * Error state with danger border and optional retry button.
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
                    border = BorderStroke(1.dp, colors.danger),
                ) {
                    Text(retryLabel, color = colors.danger)
                }
            }
        }
    }
}
