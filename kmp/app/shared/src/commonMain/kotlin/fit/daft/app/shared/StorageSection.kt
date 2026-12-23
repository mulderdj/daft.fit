package fit.daft.app.shared

import fit.daft.ui.designsystem.DaftDialog
import fit.daft.storage.db.DaftStore
import kotlin.math.roundToInt
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftConfirm
import fit.daft.ui.designsystem.DaftCard
import fit.daft.feature.training.feed.FeedRideItem
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.runtime.getValue
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import fit.daft.ui.designsystem.DaftChipSelect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable

/** Settings, Storage: how many rides recorded here are kept, what they take, and the rides themselves. */
@Composable
internal fun StorageSection(
    rides: List<FeedRideItem>,
    usage: DaftStore.FileUsage?,
    freeSpace: Long?,
    kept: Int,
    onKeep: (Int) -> Unit,
    onOpen: (String) -> Unit,
    onSaveFile: (FeedRideItem) -> Unit,
    onDelete: (FeedRideItem) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    var dropTo by remember { mutableStateOf<Int?>(null) }
    val all = daftString("common.all")
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(daftString("settings.activitiesKept"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
                DaftChipSelect(
                    KEPT_CHOICES, kept,
                    { n -> if (n > 0 && (usage?.recorded ?: 0) > n) dropTo = n else onKeep(n) },
                    { if (it == 0) all else "$it" }, daftString("settings.activitiesKept"),
                )
            }
            if (usage != null) {
                Hint(
                    daftString("settings.activitiesUsage", mapOf("count" to usage.recorded, "cap" to if (kept == 0) "∞" else kept, "bytes" to bytesText(usage.recordedBytes))) +
                        if (usage.downloaded > 0) daftString("settings.garminFilesUsage", mapOf("count" to usage.downloaded, "bytes" to bytesText(usage.downloadedBytes))) else "",
                )
                if (freeSpace != null && freeSpace < LOW_SPACE) {
                    Text(daftString("settings.storageLowWarn", mapOf("bytes" to bytesText(freeSpace))), style = MaterialTheme.typography.bodySmall, color = colors.warn)
                }
            }
        }
    }
    dropTo?.let { n ->
        val count = (usage?.recorded ?: 0) - n
        DaftDialog(
            title = daftString("settings.removeOlderTitle"),
            onDismissRequest = { dropTo = null },
            confirmLabel = daftString("common.remove"),
            onConfirm = { dropTo = null; onKeep(n) },
            dismissLabel = daftString("common.cancel"),
            confirmDestructive = true,
        ) {
            val noun = daftString(if (count == 1) "settings.activitySingular" else "settings.activityPlural")
            Text(daftString("settings.removeOlderMsg", mapOf("count" to count, "noun" to noun)), color = colors.ink)
            Hint(daftString("kmp.storage.summariesStay"))
        }
    }
    DaftCard {
        Text(daftString("settings.activitiesStored"), style = MaterialTheme.typography.titleSmall, color = colors.ink)
        Text(daftString("settings.activitiesStoredNote"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
        if (rides.isEmpty()) {
            Text(daftString("settings.noActivities"), style = MaterialTheme.typography.bodyMedium, color = colors.muted)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rides.forEach { item ->
                val s = item.summary
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onOpen(s.id) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                        Text(s.name ?: s.day, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(s.day, style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    }
                    DaftOverflowMenu(
                        items = listOf(
                            DaftMenuItem(daftString("kmp.storage.file"), icon = DaftIcons.Download, onClick = { onSaveFile(item) }),
                            DaftMenuItem(daftString("kmp.analysis.deleteRide"), icon = DaftIcons.Delete, destructive = true,
                                confirm = DaftConfirm(
                                    title = daftString("kmp.analysis.deleteThisRide"),
                                    message = daftString("kmp.analysis.theRideAndIts"),
                                    confirmLabel = daftString("common.delete"),
                                    dismissLabel = daftString("common.cancel"),
                                ),
                                onClick = { onDelete(item) }),
                        ),
                        contentDescription = daftString("kmp.analysis.moreRideActions"),
                    )
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)

private val KEPT_CHOICES = listOf(7, 25, 50, 100, 0)
private const val MB = 1024.0 * 1024.0
private const val LOW_SPACE = 200L * 1024 * 1024

internal fun bytesText(bytes: Long): String = when {
    bytes < MB -> "${(bytes / 1024.0).roundToInt()} kB"
    bytes < 10 * MB -> "${(bytes / MB * 10).roundToInt() / 10.0} MB"
    bytes < 1024 * MB -> "${(bytes / MB).roundToInt()} MB"
    else -> "${(bytes / MB / 1024 * 10).roundToInt() / 10.0} GB"
}
