package fit.daft.storage

import fit.daft.storage.backup.BackupFileCodec
import fit.daft.storage.backup.DesktopBackupFolder
import fit.daft.storage.backup.RiderBackupData
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.LinuxSecretServiceSealer
import fit.daft.storage.vault.PlatformSealer
import fit.daft.storage.vault.WindowsDpapiSealer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class DesktopStorageTest {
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

    /** Closing an athlete cancels what is being read: that is no failure, and must not end the app as one. */
    @Test
    fun aCancelledReadOrWriteIsCancelledNotFailed() = runTest {
        val env = createTempStorageEnv("cancelled")
        val manager = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = manager.store("default")
            val row = Json.parseToJsonElement("""{"id":"p"}""").jsonObject
            val asks = listOf<suspend () -> Unit>({ store.getAll("plan") }, { store.get("plan", "p") }, { store.put("plan", row) }, { store.remove("plan", "p") })
            var cancelled = 0
            repeat(50) { for (ask in asks) {
                var thrown: Throwable? = null
                launch(start = CoroutineStart.UNDISPATCHED) {
                    coroutineContext.cancel()
                    try { ask() } catch (t: Throwable) { thrown = t }
                }.join()
                // A quick one can be done before it notices.
                assertTrue(thrown == null || thrown is CancellationException, "was $thrown")
                if (thrown != null) cancelled++
            } }
            assertTrue(cancelled > 0)
        } finally {
            manager.closeAll()
            env.cleanup()
        }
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
    fun backupFolderWritesAtomicallyWithPosixPermissions() = runTest {
        val dir = Files.createTempDirectory("daft-backup-folder-").toFile()
        try {
            val folder = DesktopBackupFolder(dir)
            val validName = "daft-clara-01234567-2026-04-15-103000.daftbackup"
            val payload = ByteArray(700_000) { (it % 251).toByte() } // spans 2 chunks

            assertTrue(folder.ready())
            folder.write(validName, payload)
            assertEquals(listOf(validName), folder.list())
            assertFalse(File(dir, "$validName.part").exists())

            val written = File(dir, validName)
            assertContentEquals(payload, written.readBytes())
            val perms = runCatching { Files.getPosixFilePermissions(written.toPath()) }.getOrNull()
            if (perms != null) {
                assertEquals("rw-------", PosixFilePermissions.toString(perms))
            }

            // Invalid filenames are rejected
            assertFailsWith<IllegalArgumentException> {
                folder.write("../evil.daftbackup", byteArrayOf(1, 2, 3))
            }
            assertFailsWith<IllegalArgumentException> {
                folder.remove("not-a-backup.txt")
            }

            folder.remove(validName)
            assertTrue(folder.list().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun desktopSealersDegradeCleanlyWhenHeadless() = runTest {
        // Windows DPAPI seals on Windows, and must report unavailable elsewhere
        val dpapi = WindowsDpapiSealer()
        if (System.getProperty("os.name").startsWith("Windows")) {
            assertTrue(dpapi.isAvailable())
            val sealed = dpapi.seal("clé secrète")
            assertFalse("secr" in Base64.Default.decode(sealed).decodeToString())
            assertEquals("clé secrète", dpapi.open(sealed))
        } else {
            assertFalse(dpapi.isAvailable())
        }

        // Linux Secret Service must never crash or fall back to plaintext when no bus/daemon exists
        val ss = LinuxSecretServiceSealer()
        val avail = ss.isAvailable()
        if (System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()) {
            assertFalse(avail, "Headless Linux without DBUS_SESSION_BUS_ADDRESS must report unavailable")
        }
    }

    @Test
    fun exportKotlinBackupForJsCrossCheck() = runTest {
        val outPath = System.getenv("DAFT_KOTLIN_BACKUP_OUT") ?: return@runTest
        val meta = Json.parseToJsonElement(loadStorageFixtureText("backup-sample.meta.json")).jsonObject
        val jsBytes = loadStorageFixtureBytes("backup-sample.daftbackup")
        val passphrase = meta["passphrase"]!!.jsonPrimitive.content

        val opened = BackupFileCodec.openBackupFile(jsBytes, passphrase)
        val env = createTempStorageEnv("xcheck")
        val manager = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = manager.store("default")
            val kv = InMemoryVaultKeyValue()
            val sealer = object : PlatformSealer {
                override val kind = "test-xcheck"
                override suspend fun isAvailable() = true
                override suspend fun seal(plaintext: String) = Base64.Default.encode(plaintext.encodeToByteArray())
                override suspend fun open(data: String) = Base64.Default.decode(data).decodeToString()
            }
            val vault = ConnectorVault(kv, listOf(sealer))
            RiderBackupData.applyRider(opened.payload, kv, store, vault, riderId = "default")

            val collected = RiderBackupData.collectRider(
                local = kv,
                store = store,
                connectorVault = vault,
                riderId = "default",
                riderName = opened.header.riderName,
            )
            val reWritten = BackupFileCodec.writeBackupFile(
                secretKey = opened.secretKey,
                pubkey = opened.pubkey,
                ncryptsec = opened.ncryptsec,
                payload = collected,
                riderName = opened.header.riderName,
                app = "kmp-cross-check",
                nowIso = "2026-04-15T12:00:00.000Z",
                compress = true,
            )
            File(outPath).apply {
                parentFile?.mkdirs()
                writeBytes(reWritten.bytes)
            }
        } finally {
            manager.closeAll()
            env.cleanup()
        }
    }
}
