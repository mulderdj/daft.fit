package fit.daft.ui.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons

/** A labelled date that opens the calendar picker. Days count from 1970-01-01; [shown] is the date in words. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DaftDateField(
    label: String,
    shown: String,
    epochDay: Long,
    onPick: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** The last day the rider can pick, or none. */
    lastEpochDay: Long? = null,
) {
    val colors = DaftThemeTokens.colors
    var open by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp), horizontalAlignment = Alignment.Start) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.muted)
        OutlinedButton(
            onClick = { open = true },
            shape = RoundedCornerShape(DaftThemeTokens.radii.medium),
            border = BorderStroke(1.dp, colors.borderControl),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$label: $shown" },
        ) {
            Icon(DaftIcons.CalendarMonth, contentDescription = null, tint = colors.muted, modifier = Modifier.size(16.dp))
            Text(" $shown", color = colors.ink, maxLines = 1)
        }
    }
    if (open) {
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = epochDay * DAY_MS,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = lastEpochDay == null || utcTimeMillis <= lastEpochDay * DAY_MS
            },
        )
        DatePickerDialog(
            onDismissRequest = { open = false },
            confirmButton = {
                TextButton(onClick = {
                    open = false
                    picker.selectedDateMillis?.let { onPick(it / DAY_MS) }
                }) { Text(daftString("kmp.common.ok")) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(daftString("common.cancel")) } },
        ) { DatePicker(state = picker) }
    }
}

private const val DAY_MS: Long = 86_400_000L
