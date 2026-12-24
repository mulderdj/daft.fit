package fit.daft.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.sync.background.BgRunResult
import fit.daft.sync.background.BgSettings
import fit.daft.sync.background.NotifyKind
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.NotifySettings
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftSegmentedControl
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftTimeField
import fit.daft.ui.designsystem.i18n.daftString

/** Settings, Notifications: background work, and what the app may tell (web: `background-settings.js`, `notify-settings.js`). */
@Composable
internal fun NotificationsSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val bg = state.bgSettings
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("bg.title"))
            DaftSwitchRow(
                label = daftString("bg.switch"),
                checked = bg.on,
                onCheckedChange = { onIntent(SettingsIntent.UpdateBackgroundSettings(bg.copy(on = it))) },
                supportingText = daftString(if (state.runsWhenClosed) "bg.hint.android" else "bg.hint.open"),
            )
            if (bg.on) {
                val hours = BgSettings.EVERY_H.associateWith { daftString("bg.everyH", mapOf("h" to it)) }
                SettingRow(daftString("bg.every")) {
                    DaftSegmentedControl(
                        options = BgSettings.EVERY_H,
                        selected = bg.everyH,
                        onSelect = { onIntent(SettingsIntent.UpdateBackgroundSettings(bg.copy(everyH = it))) },
                        labelOf = hours::getValue,
                        modifier = Modifier.width(230.dp),
                    )
                }
            }
            SettingHint(lastRunText(state.lastBackgroundRun))
        }
    }
    val notify = state.notify
    val save: (NotifySettings) -> Unit = { onIntent(SettingsIntent.UpdateNotifications(it)) }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("notify.title"))
            when (state.notifyPermission) {
                NotifyPermission.DENIED -> {
                    SettingHint(daftString("notify.denied") + if (state.runsWhenClosed) " " + daftString("notify.deniedAndroid") else "", warn = true)
                    if (notify.on && state.runsWhenClosed) SecondaryAction(daftString("notify.allow")) { onIntent(SettingsIntent.AllowNotifications) }
                }
                NotifyPermission.DEFAULT -> if (notify.on) {
                    SettingHint(daftString("notify.notAsked"))
                    SecondaryAction(daftString("notify.allow")) { onIntent(SettingsIntent.AllowNotifications) }
                }
                NotifyPermission.UNSUPPORTED -> SettingHint(daftString("kmp.notify.unsupported"))
                NotifyPermission.GRANTED -> Unit
            }
            SettingHint(daftString("notify.lead"))
            DaftSwitchRow(
                label = daftString("notify.master"),
                checked = notify.on,
                onCheckedChange = { save(notify.copy(on = it)) },
                supportingText = daftString("notify.masterHint"),
            )
            if (notify.on) {
                HorizontalDivider(color = DaftThemeTokens.colors.line)
                Text(daftString("notify.kinds"), style = MaterialTheme.typography.labelLarge, color = DaftThemeTokens.colors.ink)
                NotifyKind.entries.forEach { kind ->
                    DaftSwitchRow(
                        label = daftString("notify.kind.${kind.id}"),
                        checked = notify.kinds[kind] == true,
                        onCheckedChange = { save(notify.copy(kinds = notify.kinds + (kind to it))) },
                        supportingText = daftString("notify.kind.${kind.id}.hint"),
                    )
                }
                SettingRow(daftString("notify.reminderAt")) {
                    DaftTimeField(daftString("notify.reminderAt"), notify.reminderAt, { save(notify.copy(reminderAt = it)) }, enabled = notify.kinds[NotifyKind.WORKOUT] == true)
                }
            }
        }
    }
}

/** What the last run did, in a line. */
@Composable
internal fun lastRunText(last: BgRunResult?): String {
    if (last == null || !last.ran || last.atMs <= 0) return daftString("bg.never")
    val jobs = last.jobs.associateBy { it.name }
    fun count(job: String, key: String) = jobs[job]?.detail?.get(key)?.toIntOrNull() ?: 0
    val did = buildList {
        count("sync", "rides").takeIf { it > 0 }?.let { add(daftString("bg.did.rides", mapOf("count" to it))) }
        count("plan", "linked").takeIf { it > 0 }?.let { add(daftString("bg.did.linked", mapOf("count" to it))) }
        if (jobs["challenges"]?.detail?.get("graded") == "true") {
            val medals = count("challenges", "medals")
            add(if (medals > 0) daftString("bg.did.medals", mapOf("count" to medals)) else daftString("bg.did.graded"))
        }
        if (jobs["backup"]?.detail?.get("written") == "true") add(daftString("bg.did.backup"))
    }
    val failed = last.jobs.filter { it.error != null || it.skipped == "budget" }.map { daftString("bg.job.${it.name}") }
    return daftString("bg.last", mapOf("when" to localTime(last.atMs))) + ": " + did.ifEmpty { listOf(daftString("bg.did.nothing")) }.joinToString(", ") + "." +
        if (failed.isEmpty()) "" else " " + daftString("bg.did.failed", mapOf("jobs" to failed.joinToString(", ")))
}
