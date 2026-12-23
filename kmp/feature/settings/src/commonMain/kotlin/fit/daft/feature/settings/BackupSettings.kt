package fit.daft.feature.settings

import androidx.compose.runtime.LaunchedEffect
import fit.daft.ui.designsystem.i18n.LocalDaftLocale
import fit.daft.ui.designsystem.i18n.DaftStrings
import kotlinx.coroutines.CancellationException
import fit.daft.storage.vault.KeyVaultError
import fit.daft.storage.backup.BackupFileCodec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import fit.daft.storage.backup.BackupError
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** A backup file the rider chose, with what its header says. */
class PickedBackup(val bytes: ByteArray, val riderName: String, val id: String, val madeAt: Long)

/** What the backup panel asks of the app around it. */
interface BackupActions {
    /** A passphrase was set, and with it backups can be written without asking. */
    val passphraseSet: Boolean

    suspend fun setPassphrase(passphrase: String)

    /** Writes a backup to the folder, or lets the rider say where when there is none; its name, or null when cancelled. */
    suspend fun backupNow(): String?

    /** The folder backups go to, or null when none was chosen. */
    suspend fun folder(): String?

    /** The new folder's name, or null when cancelled. */
    suspend fun pickFolder(): String?

    suspend fun pickFile(): PickedBackup?

    /** Whether something here would be lost that no copy can be kept of first. */
    suspend fun losesData(): Boolean

    /** Restores [file]; a line on what happened. */
    suspend fun restore(file: PickedBackup, passphrase: String): String

    companion object {
        /** The text key for a failed backup or restore, or null when only the error itself can say it. */
        fun errorKey(t: Throwable): String? = when ((t as? BackupError)?.code) {
            "wrong-passphrase" -> "backup.wrongPassphrase"
            "damaged" -> "backup.damaged"
            "not-a-backup" -> "backup.notABackup"
            "unsupported" -> "backup.unsupported"
            else -> if (t is KeyVaultError) "rider.vaultUnavailable" else null
        }
    }
}

/**
 * Settings, Account & backup: the encrypted backup file, as the web app's `backup-panel.js`. A passphrase
 * once, then Back up now, the folder and the schedule, and restoring from a file.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupPanel(backup: BackupScheduleState, actions: BackupActions, onEvery: (String) -> Unit) {
    val colors = DaftThemeTokens.colors
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<String?>(null) }
    var bad by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(actions) { folder = actions.folder() }
    val texts = BackupTexts.of()

    /** Runs [work] with "Working…" on screen; its line, or the error's, after it. */
    fun run(doing: String, work: suspend () -> String?) {
        busy = true
        bad = false
        note = doing
        scope.launch {
            try {
                note = work()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                bad = true
                note = BackupActions.errorKey(t)?.let(texts.errors::get) ?: t.message
            }
            busy = false
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("backup.title"))
            SettingHint(daftString("backup.note"))
            note?.let {
                Text(
                    it,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = if (bad) colors.danger else colors.ink,
                )
            }
            if (!actions.passphraseSet || changing) {
                PassphraseForm(
                    busy = busy,
                    onCancel = if (changing) ({ changing = false }) else null,
                    onProblem = { bad = true; note = it },
                    onSet = { pass ->
                        run(texts.working) {
                            actions.setPassphrase(pass)
                            changing = false
                            texts.passphraseSet
                        }
                    },
                )
            } else {
                SettingHint(
                    backup.lastBackupAt?.let { daftString("backup.last", mapOf("when" to localTime(it), "size" to (backup.lastSize?.let(::fileSize) ?: "?"))) }
                        ?: daftString("backup.never"),
                )
                backup.lastError?.let { SettingHint(daftString("backup.lastFailed", mapOf("error" to it)), warn = true) }
                SettingHint(folder?.let { daftString("backup.folder", mapOf("folder" to it)) } ?: daftString("backup.noFolder"))
                val every = listOf("off", "daily", "weekly").associateWith { daftString("backup.every.$it") }
                SettingRow(daftString("backup.every")) {
                    DaftChipSelect(every.keys.toList(), backup.every, onEvery, every::getValue, daftString("backup.every"))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
                    PrimaryAction(daftString("backup.now"), enabled = !busy) { run(texts.working) { actions.backupNow()?.let { texts.saved(it) } } }
                    SecondaryAction(daftString("backup.chooseFolder"), enabled = !busy) {
                        scope.launch { actions.pickFolder()?.let { folder = it; bad = false; note = texts.folderSet(it) } }
                    }
                    SecondaryAction(daftString("backup.changePassphrase"), enabled = !busy) { changing = true }
                }
            }
        }
    }

    var picked by remember { mutableStateOf<PickedBackup?>(null) }
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Boolean?>(null) } // whether data is lost without a copy
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
            DaftSectionHeader(daftString("backup.restoreTitle"))
            SecondaryAction(daftString("kmp.backup.pickFile"), enabled = !busy) {
                scope.launch {
                    pass = ""
                    try {
                        picked = actions.pickFile() ?: return@launch
                        note = null
                    } catch (t: BackupError) {
                        picked = null
                        bad = true
                        note = BackupActions.errorKey(t)?.let(texts.errors::get) ?: t.message
                    }
                }
            }
            picked?.let { file ->
                SettingHint(daftString("backup.fileOf", mapOf("name" to file.riderName.ifBlank { "?" }, "id" to "${file.id.take(8)}…", "when" to localTime(file.madeAt))))
                SettingField(daftString("rider.passphrase"), pass, { pass = it }, Modifier.fillMaxWidth(), secret = true, enabled = !busy)
                PrimaryAction(daftString("backup.restoreBtn"), enabled = !busy && pass.isNotEmpty()) { scope.launch { confirm = actions.losesData() } }
                confirm?.let { loses ->
                    DaftDialog(
                        title = daftString("backup.restoreTitle"),
                        onDismissRequest = { confirm = null },
                        confirmLabel = daftString(if (loses) "backup.restoreOverwriteBtn" else "backup.restoreBtn"),
                        onConfirm = {
                            confirm = null
                            run(texts.restoring) { actions.restore(file, pass) }
                            pass = ""
                        },
                        dismissLabel = daftString("common.cancel"),
                        confirmDestructive = true,
                    ) {
                        Text(daftString(if (loses) "backup.restoreConfirmNoBackup" else "backup.restoreConfirm", mapOf("name" to file.riderName.ifBlank { "?" })), color = colors.ink)
                    }
                }
            }
        }
    }
}

/** The texts the panel shows from a coroutine, in the rider's language. */
private class BackupTexts(
    val working: String,
    val restoring: String,
    val passphraseSet: String,
    val errors: Map<String, String>,
    val saved: (String) -> String,
    val folderSet: (String) -> String,
) {
    companion object {
        @Composable
        fun of(): BackupTexts {
            val locale = LocalDaftLocale.current
            fun t(key: String, params: Map<String, Any?> = emptyMap()) = DaftStrings.t(key, params, locale)
            return remember(locale) {
                BackupTexts(
                    working = t("backup.working"),
                    restoring = t("backup.restoring"),
                    passphraseSet = t("backup.passphraseSet"),
                    errors = listOf("backup.wrongPassphrase", "backup.damaged", "backup.notABackup", "backup.unsupported", "rider.vaultUnavailable").associateWith { t(it) },
                    saved = { t("backup.saved", mapOf("file" to it)) },
                    folderSet = { t("backup.folderSet", mapOf("folder" to it)) },
                )
            }
        }
    }
}

@Composable
private fun PassphraseForm(busy: Boolean, onCancel: (() -> Unit)?, onProblem: (String) -> Unit, onSet: (String) -> Unit) {
    val n = mapOf("n" to BackupFileCodec.MIN_PASSPHRASE_LENGTH)
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val tooShort = daftString("backup.tooShort", n)
    val mismatch = daftString("backup.mismatch")
    SettingField(daftString("backup.passphrase", n), pass, { pass = it }, Modifier.fillMaxWidth(), secret = true, enabled = !busy)
    SettingField(daftString("backup.confirm"), again, { again = it }, Modifier.fillMaxWidth(), secret = true, enabled = !busy)
    SettingHint(daftString("backup.passphraseHint", n))
    Row(horizontalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s2)) {
        PrimaryAction(daftString("backup.setPassphrase"), enabled = !busy && pass.isNotEmpty()) {
            when {
                pass.length < BackupFileCodec.MIN_PASSPHRASE_LENGTH -> onProblem(tooShort)
                pass != again -> onProblem(mismatch)
                else -> {
                    onSet(pass)
                    pass = ""
                    again = ""
                }
            }
        }
        onCancel?.let { SecondaryAction(daftString("common.cancel"), onClick = it) }
    }
}

/** `1.2 MB`, `340 kB`. */
internal fun fileSize(bytes: Long): String =
    if (bytes >= 1_000_000) "${(bytes / 100_000.0).roundToInt() / 10.0} MB" else "${(bytes / 1000.0).roundToInt().coerceAtLeast(1)} kB"
