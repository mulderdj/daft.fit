package fit.daft.app.shared

import fit.daft.ui.designsystem.memorableColour
import fit.daft.feature.settings.BackupActions
import fit.daft.feature.settings.PickedBackup
import fit.daft.storage.backup.BackupFileCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.time.Instant

/** Settings, Account & backup on the active rider. */
internal class RiderBackupActions(
    private val container: AppContainer,
    private val rider: RiderScope,
    override val passphraseSet: Boolean,
    private val onStatus: (String) -> Unit,
) : BackupActions {
    private val services = container.services

    override suspend fun setPassphrase(passphrase: String) = container.setBackupPassphrase(passphrase)

    override suspend fun backupNow(): String? = container.backupNow()

    override suspend fun folder(): String? = services.backupFolder().let { if (it.ready()) it.label() else null }

    override suspend fun pickFolder(): String? = services.pickBackupFolder()

    override suspend fun pickFile(): PickedBackup? {
        val file = services.importBackupFile() ?: return null
        val header = BackupFileCodec.readBackupHeader(file.bytes)
        val madeAt = runCatching { Instant.parse(header.createdAt).toEpochMilliseconds() }.getOrDefault(0L)
        return PickedBackup(file.bytes, header.riderName, header.pubkey, madeAt)
    }

    override suspend fun losesData(): Boolean = container.riderHasRecords() && !rider.scheduledBackup.ready()

    /** Runs apart from the screen: the rider opens again on the restored data and takes the screen with it. */
    override suspend fun restore(file: PickedBackup, passphrase: String): String =
        container.appScope.async(Dispatchers.Default) { container.importBackup(file.bytes, passphrase).getOrThrow().also(onStatus) }.await()
}

/** The colour a picture is best remembered by, for Material You; null when it can't be read. */
internal suspend fun colourOf(picture: ByteArray): Long? = withContext(Dispatchers.Default) {
    runCatching { picture.decodeToImageBitmap().memorableColour() }.getOrNull()
}
