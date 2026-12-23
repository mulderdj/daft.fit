package fit.daft.ui.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Slim dropdown chip (the 22dp Penpot pill): 1dp border, 12sp label, a down arrow, and an
 * invisible 48dp touch target around it. Opens a menu of [options]; the current one carries a check.
 * Use it for ranges and for 5+ options, or wherever a header is tight.
 */
@Composable
fun <T> DaftChipSelect(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    labelOf: (T) -> String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(11.dp)
    val current = labelOf(selected)
    Box(modifier) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .daftFocusRing(shape)
                .clickable(role = Role.DropdownList) { open = true }
                .semantics {
                    this.contentDescription = contentDescription
                    stateDescription = current
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .height(22.dp)
                    .clip(shape)
                    .background(colors.surface2, shape)
                    .border(1.dp, colors.borderControl, shape)
                    .padding(start = 10.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = current,
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Normal,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(DaftIcons.KeyboardArrowDown, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.dismissOnEscape { open = false }) {
            options.forEach { option ->
                val isSelected = option == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            labelOf(option),
                            fontWeight = if (isSelected) FontWeight.Bold else null,
                        )
                    },
                    leadingIcon = {
                        if (isSelected) Icon(DaftIcons.Check, contentDescription = null, tint = colors.accent) else Spacer(Modifier.size(24.dp))
                    },
                    onClick = {
                        open = false
                        if (!isSelected) onSelect(option)
                    },
                )
            }
        }
    }
}

/** Asks before a menu action runs. */
data class DaftConfirm(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val dismissLabel: String = "Cancel",
)

/** One overflow-menu entry; [destructive] items draw in the danger colour. */
data class DaftMenuItem(
    val label: String,
    val icon: ImageVector? = null,
    val destructive: Boolean = false,
    val confirm: DaftConfirm? = null,
    val onClick: () -> Unit,
)

/**
 * Overflow menu for secondary or destructive actions. The default anchor is a 48dp "more" icon
 * button; pass [anchor] for a labelled menu button (it receives the open action).
 * A destructive item must carry a [DaftConfirm]: it runs only after the confirm dialog.
 */
@Composable
fun DaftOverflowMenu(
    items: List<DaftMenuItem>,
    modifier: Modifier = Modifier,
    contentDescription: String = "More actions",
    anchor: (@Composable (open: () -> Unit) -> Unit)? = null,
) {
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DaftMenuItem?>(null) }
    Box(modifier) {
        if (anchor != null) {
            anchor { open = true }
        } else {
            IconButton(onClick = { open = true }, modifier = Modifier.daftFocusRing(CircleShape)) {
                Icon(DaftIcons.MoreVert, contentDescription = contentDescription, tint = colors.ink)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.dismissOnEscape { open = false }) {
            items.forEach { item ->
                val tint = if (item.destructive) colors.danger else colors.ink
                DropdownMenuItem(
                    text = { Text(item.label, color = tint) },
                    leadingIcon = item.icon?.let { icon -> { Icon(icon, contentDescription = null, tint = tint) } },
                    onClick = {
                        open = false
                        if (item.confirm != null) pending = item else item.onClick()
                    },
                )
            }
        }
    }
    pending?.let { item ->
        val confirm = item.confirm!!
        DaftDialog(
            title = confirm.title,
            onDismissRequest = { pending = null },
            confirmLabel = confirm.confirmLabel,
            onConfirm = {
                pending = null
                item.onClick()
            },
            dismissLabel = confirm.dismissLabel,
            confirmDestructive = item.destructive,
        ) {
            Text(confirm.message, style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
    }
}

/**
 * Target stepper: `[-] value unit [+]`, 48dp tall. Tap the value to type one; hold a button to
 * repeat. [stepLabel] names the step for screen readers ("5 W", "0.5 %"). Each step gives a light
 * haptic tick where the platform has one.
 */
@Composable
fun DaftTargetStepper(
    value: Double,
    unit: String,
    stepLabel: String,
    onStep: (direction: Int) -> Unit,
    onSet: (Double) -> Unit,
    modifier: Modifier = Modifier,
    decimals: Int = 0,
    label: String = "Target",
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val shown = formatStepperValue(value, decimals)
    var editing by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(colors.surface2, shape)
            .border(1.dp, colors.borderControl, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RepeatStepButton(icon = DaftIcons.Remove, description = "Decrease $label by $stepLabel", onStep = { onStep(-1) })
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .widthIn(min = 72.dp)
                .clickable(role = Role.Button, onClickLabel = "Type a $label") { editing = true }
                .semantics { contentDescription = "$label $shown $unit" },
            contentAlignment = Alignment.Center,
        ) {
            if (editing) {
                StepperField(
                    initial = shown,
                    onDone = { typed ->
                        editing = false
                        typed?.let(onSet)
                    },
                )
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = shown,
                        style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont).copy(fontSize = 20.sp),
                        fontWeight = FontWeight.Bold,
                        color = colors.ink,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(unit, style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.padding(bottom = 3.dp))
                }
            }
        }
        RepeatStepButton(icon = DaftIcons.Add, description = "Increase $label by $stepLabel", onStep = { onStep(1) })
    }
}

@Composable
private fun StepperField(initial: String, onDone: (Double?) -> Unit) {
    val colors = DaftThemeTokens.colors
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    fun commit() = onDone(text.replace(',', '.').toDoubleOrNull())
    BasicTextField(
        value = text,
        onValueChange = { next -> text = next.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }.take(7) },
        singleLine = true,
        textStyle = TextStyle(color = colors.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commit() }),
        modifier = Modifier
            .width(80.dp)
            .focusRequester(focus)
            .onFocusChanged { state ->
                if (focused && !state.isFocused) commit()
                focused = state.isFocused
            },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun RepeatStepButton(icon: ImageVector, description: String, onStep: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val step by rememberUpdatedState(onStep)
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics {
                role = Role.Button
                contentDescription = description
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        step()
                        // Hold to repeat: first repeat after 400ms, then every 100ms.
                        val repeat = scope.launch {
                            delay(400)
                            while (true) {
                                step()
                                delay(100)
                            }
                        }
                        tryAwaitRelease()
                        repeat.cancel()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(20.dp))
    }
}

internal fun formatStepperValue(value: Double, decimals: Int): String {
    if (decimals <= 0) return kotlin.math.round(value).toLong().toString()
    var factor = 1.0
    repeat(decimals) { factor *= 10 }
    val scaled = kotlin.math.round(value * factor).toLong()
    val sign = if (scaled < 0) "-" else ""
    val abs = kotlin.math.abs(scaled)
    val whole = abs / factor.toLong()
    val frac = (abs % factor.toLong()).toString().padStart(decimals, '0')
    return "$sign$whole.$frac"
}

/**
 * One on/off setting: label, optional supporting text and an M3 switch (check icon on the thumb).
 * The whole row is the touch target (`toggleable`, [Role.Switch]); the switch itself is decorative.
 */
@Composable
fun DaftSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    enabled: Boolean = true,
) {
    val colors = DaftThemeTokens.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (supportingText != null) 56.dp else 48.dp)
            .daftFocusRing()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) colors.ink else colors.muted,
            )
            if (supportingText != null) {
                Text(supportingText, style = MaterialTheme.typography.bodySmall, color = colors.muted)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            thumbContent = if (checked) {
                { Icon(DaftIcons.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }
            } else {
                null
            },
            colors = SwitchDefaults.colors(
                checkedTrackColor = colors.accentFill,
                checkedThumbColor = colors.onAccentFill,
                checkedIconColor = colors.accentFill,
            ),
        )
    }
}

/** A titled card of [DaftSwitchRow]s (or any rows), separated by hairlines. */
@Composable
fun DaftSwitchGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DaftCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            DaftSectionHeader(title)
            content()
        }
    }
}

/**
 * A row of filter chips. [multiSelect] chips are checkboxes ([Role.Checkbox]); otherwise they are
 * radio buttons ([Role.RadioButton]). A selected chip shows a check mark and a bold label. The row
 * scrolls sideways and fades at an edge that has more chips behind it.
 */
@Composable
fun <T> DaftFilterChips(
    options: List<T>,
    isSelected: (T) -> Boolean,
    onToggle: (T) -> Unit,
    labelOf: (T) -> String,
    modifier: Modifier = Modifier,
    multiSelect: Boolean = true,
    /** Wrap onto more lines instead of scrolling sideways (for menus and popovers). */
    wrap: Boolean = false,
) {
    val colors = DaftThemeTokens.colors
    val group = if (multiSelect) Modifier else Modifier.selectableGroup()
    if (wrap) {
        FlowRow(
            modifier = modifier.then(group),
            horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        ) {
            options.forEach { option -> DaftFilterChip(labelOf(option), isSelected(option), multiSelect) { onToggle(option) } }
        }
        return
    }
    val scroll = rememberScrollState()
    val fadeColor = colors.bg
    Row(
        modifier = modifier
            .drawWithContent {
                drawContent()
                val fade = 24.dp.toPx()
                if (scroll.value > 0) {
                    drawRect(Brush.horizontalGradient(listOf(fadeColor, Color.Transparent), startX = 0f, endX = fade), size = Size(fade, size.height))
                }
                if (scroll.value < scroll.maxValue) {
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Transparent, fadeColor), startX = size.width - fade, endX = size.width),
                        topLeft = Offset(size.width - fade, 0f),
                        size = Size(fade, size.height),
                    )
                }
            }
            .horizontalScroll(scroll)
            .then(group),
        horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option -> DaftFilterChip(labelOf(option), isSelected(option), multiSelect) { onToggle(option) } }
    }
}

@Composable
private fun DaftFilterChip(label: String, on: Boolean, multiSelect: Boolean, onToggle: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.pill)
    val selection = if (multiSelect) {
        Modifier.toggleable(value = on, role = Role.Checkbox, onValueChange = { onToggle() })
    } else {
        Modifier.selectable(selected = on, role = Role.RadioButton, onClick = onToggle)
    }
    Row(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .height(32.dp)
            .daftFocusRing(shape)
            .clip(shape)
            .background(if (on) colors.accentFill.copy(alpha = 0.18f) else colors.surface2, shape)
            .border(1.dp, if (on) colors.accent else colors.borderControl, shape)
            .then(selection)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (on) Icon(DaftIcons.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (on) FontWeight.Bold else null,
            color = colors.ink,
            maxLines = 1,
        )
    }
}

/**
 * The slim joined switch from DJ's Penpot edits (Time | Dist): 22dp high, 1px border, the active
 * side filled, 12sp text; each side keeps a 48dp touch box and the boxes never overlap.
 */
@Composable
fun <T> DaftSlimSwitch(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    labelOf: (T) -> String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier.selectableGroup().semantics { this.contentDescription = contentDescription },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, option ->
            val isSelected = option == selected
            val sideShape = when (i) {
                0 -> RoundedCornerShape(topStart = 11.dp, bottomStart = 11.dp)
                options.lastIndex -> RoundedCornerShape(topEnd = 11.dp, bottomEnd = 11.dp)
                else -> RoundedCornerShape(0.dp)
            }
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .daftFocusRing(shape)
                    .selectable(selected = isSelected, role = Role.RadioButton) { onSelect(option) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .height(22.dp)
                        .clip(sideShape)
                        .background(if (isSelected) colors.surface2 else Color.Transparent, sideShape)
                        .border(1.dp, colors.borderControl, sideShape)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        labelOf(option),
                        fontSize = 12.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isSelected) colors.ink else colors.muted,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
