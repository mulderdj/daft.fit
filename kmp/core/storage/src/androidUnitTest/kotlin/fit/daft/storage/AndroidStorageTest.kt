package fit.daft.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.backup.AndroidBackupFolder
import fit.daft.storage.vault.AndroidKeystoreSealer
import fit.daft.storage.vault.LegacyCapacitorStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidStorageTest {
    @Test
    fun decryptsAndRestoresJsGoldenBackupIntoRoom() = runTest {
        BackupGoldenParitySuite.decryptsAndRestoresJsGoldenBackupIntoRoom()
    }

    @Test
    fun perRiderIsolationAndReplicaCleanDrop() = runTest {
        StorageDatabaseSuite.perRiderIsolationAndReplicaCleanDrop()
    }

    @Test
    fun strictReadThrowsWhenClosed() = runTest {
        StorageDatabaseSuite.strictReadThrowsWhenClosed()
    }

    @Test
    fun atomicRestoreRollsBackOnMidTransactionFailure() = runTest {
        StorageDatabaseSuite.atomicRestoreRollsBackOnMidTransactionFailure()
    }

    @Test
    fun trimActivityBlobsPreservesRideSummaries() = runTest {
        StorageDatabaseSuite.trimActivityBlobsPreservesRideSummaries()
    }

    @Test
    fun trainingHistoryRepositoryAndKvAdaptersRoundTrip() = runTest {
        StorageDatabaseSuite.trainingHistoryRepositoryAndKvAdaptersRoundTrip()
    }

    @Test
    fun keystoreSealerEnvelopeFormatMatchesKeyVaultPlugin() {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256)
        val key = gen.generateKey()
        val plaintext = """{"secretKeyHex":"${"ab".repeat(32)}","pubkey":"${"cd".repeat(32)}"}"""
            .encodeToByteArray()

        val packed = AndroidKeystoreSealer.sealBytes(plaintext, key)
        // Format: iv (12) + ciphertext (== plaintext length for GCM) + tag (16)
        assertEquals(12 + plaintext.size + 16, packed.size)
        val opened = AndroidKeystoreSealer.openBytes(packed, key)
        assertTrue(plaintext.contentEquals(opened))
        assertEquals("daftfit.identity.wrap.v1", AndroidKeystoreSealer.KEY_ALIAS)
    }

    @Test
    fun legacyCapacitorStorageReadsStringsOnly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences(LegacyCapacitorStorage.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("auuki", """{"ftp":255}""")
            .putBoolean("ignoreMe", true)
            .commit()

        val all = LegacyCapacitorStorage.readAll(ctx)
        assertEquals("""{"ftp":255}""", all["auuki"])
        assertEquals("""{"ftp":255}""", LegacyCapacitorStorage.getString(ctx, "auuki"))
        assertFalse(all.containsKey("ignoreMe"))
    }

    @Test
    fun androidBackupFolderReportsNotReadyWithoutTreePermission() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val folder = AndroidBackupFolder(ctx)
        assertEquals("android", folder.kind)
        assertFalse(folder.ready())
        assertTrue(folder.list().isEmpty())
    }
}
