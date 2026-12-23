package fit.daft.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftThemeTokens
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

@Composable
internal fun SettingHint(text: String, modifier: Modifier = Modifier, warn: Boolean = false) = Text(
    text,
    modifier,
    style = MaterialTheme.typography.bodySmall,
    color = if (warn) DaftThemeTokens.colors.danger else DaftThemeTokens.colors.muted,
)

@Composable
internal fun PrimaryAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(text, maxLines = 1) }
}

@Composable
internal fun SecondaryAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
        border = BorderStroke(1.dp, colors.borderControl),
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(text, color = if (enabled) colors.ink else colors.muted, maxLines = 1) }
}

@Composable
internal fun SettingField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    secret: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = DaftThemeTokens.colors
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        singleLine = true,
        enabled = enabled,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = colors.muted, maxLines = 1) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.ink,
            unfocusedTextColor = colors.ink,
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.borderControl,
        ),
    )
}

/** `2026-12-23 09:15` in the rider's own time. */
internal fun localTime(ms: Long): String =
    Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault()).toString().replace('T', ' ').take(16)
