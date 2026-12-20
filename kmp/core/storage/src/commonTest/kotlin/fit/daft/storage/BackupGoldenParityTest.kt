package fit.daft.storage

import fit.daft.storage.backup.BackupError
import fit.daft.storage.backup.BackupFileCodec
import fit.daft.storage.backup.BackupTaggedJson
import fit.daft.storage.backup.RiderBackupData
import fit.daft.storage.backup.TaggedValue
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.PlatformSealer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class TestXorSealer : PlatformSealer {
    override val kind: String = "test-sealer"
    override suspend fun isAvailable(): Boolean = true
    override suspend fun seal(plaintext: String): String =
        plaintext.encodeToByteArray().map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            .let { Base64.Default.encode(it) }

    override suspend fun open(data: String): String =
        Base64.Default.decode(data).map { (it.toInt() xor 0x5A).toByte() }.toByteArray().decodeToString()
}

@OptIn(ExperimentalEncodingApi::class)
object BackupGoldenParitySuite {
    private val json = Json { ignoreUnknownKeys = true }

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    suspend fun decryptsAndRestoresJsGoldenBackupIntoRoom() {
        val meta = json.parseToJsonElement(loadStorageFixtureText("backup-sample.meta.json")).jsonObject
        val backupBytes = loadStorageFixtureBytes("backup-sample.daftbackup")
        val fitBytes = loadStorageFixtureBytes("fit-roundtrip.fit")

        val expectedPubkey = meta["pubkey"]!!.jsonPrimitive.content
        val expectedSecretHex = meta["secretHex"]!!.jsonPrimitive.content
        val expectedRider = meta["riderName"]!!.jsonPrimitive.content
        val passphrase = meta["passphrase"]!!.jsonPrimitive.content
        val expectedDateMs = meta["sampleDateMs"]!!.jsonPrimitive.long
        val expectedU8Hex = meta["u8SampleHex"]!!.jsonPrimitive.content
        val expectedAbHex = meta["abSampleHex"]!!.jsonPrimitive.content
        val expectedFileName = meta["fileName"]!!.jsonPrimitive.content

        // 1. Header readable without passphrase
        val hdr = BackupFileCodec.readBackupHeader(backupBytes)
        assertEquals(expectedPubkey, hdr.pubkey)
        assertEquals(expectedRider, hdr.riderName)
        assertEquals("gzip", hdr.compressed)
        assertTrue(BackupFileCodec.BACKUP_NAME.matches(expectedFileName))

        // 2. Wrong passphrase rejected cleanly
        val wrongErr = assertFailsWith<BackupError> {
            BackupFileCodec.openBackupFile(backupBytes, "totally-wrong-passphrase")
        }
        assertEquals("wrong-passphrase", wrongErr.code)

        // 3. Tampered header byte breaks AAD verification
        val tampered = backupBytes.copyOf()
        val appIdx = tampered.decodeToString(0, 120).indexOf("0.2.3-fixture")
        if (appIdx >= 0) {
            tampered[appIdx] = '9'.code.toByte()
            val dmgErr = assertFailsWith<BackupError> {
                BackupFileCodec.openBackupFile(tampered, passphrase)
            }
            assertEquals("damaged", dmgErr.code)
        }

        // 4. Open golden backup
        val opened = BackupFileCodec.openBackupFile(backupBytes, passphrase)
        assertEquals(expectedPubkey, opened.pubkey)
        assertEquals(expectedSecretHex, opened.secretKey.toHex())

        // 5. Restore into Room KMP + Vault
        val env = createTempStorageEnv("golden")
        val manager = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = manager.store("default")
            val kv = InMemoryVaultKeyValue()
            // Device-only key must survive restore untouched
            kv.setItem("daftfit:backup:ncryptsec.v1", "keep-device-setting")
            kv.setItem("auuki:riders", """[{"id":"default"}]""")

            val vault = ConnectorVault(kv, listOf(TestXorSealer()))
            val res = RiderBackupData.applyRider(
                payload = opened.payload,
                local = kv,
                store = store,
                connectorVault = vault,
                riderId = "default",
            )
            assertEquals(13, res.recordsRestored)
            assertEquals(3, res.keysRestored)
            assertEquals(listOf("intervals"), res.connectorsRestored)
            assertTrue(res.connectorsFailed.isEmpty())

            // Device-only keys untouched
            assertEquals("keep-device-setting", kv.getItem("daftfit:backup:ncryptsec.v1"))
            assertEquals("""[{"id":"default"}]""", kv.getItem("auuki:riders"))

            // Local unprefixed auuki key restored
            val auuki = kv.getItem("auuki")
            assertNotNull(auuki)
            assertTrue(auuki.contains("265"))

            // Verify all 13 stores populated
            val counts = meta["counts"]!!.jsonObject
            for (storeName in DaftStore.DEFAULT_STORES) {
                val expectedCount = counts[storeName]!!.jsonPrimitive.int
                assertEquals(expectedCount, store.read(storeName).size, "Store $storeName count")
            }

            // Verify all 4 $t tagged types in activity record
            val activity = store.get(DaftStore.STORE_ACTIVITY, "ride-1")!!
            val fileTag = BackupTaggedJson.decodeTagOrNull(activity["file"]!!.jsonObject) as TaggedValue.BlobValue
            assertEquals("application/octet-stream", fileTag.type)
            assertContentEquals(fitBytes, fileTag.bytes)
            assertContentEquals(fitBytes, store.getActivityFitBlob("ride-1"))

            val u8Tag = BackupTaggedJson.decodeTagOrNull(activity["rawBytes"]!!.jsonObject) as TaggedValue.U8
            assertEquals(expectedU8Hex, u8Tag.bytes.toHex())

            val abTag = BackupTaggedJson.decodeTagOrNull(activity["headerBuffer"]!!.jsonObject) as TaggedValue.ArrayBuf
            assertEquals(expectedAbHex, abTag.bytes.toHex())

            val dateTag = BackupTaggedJson.decodeTagOrNull(activity["createdAt"]!!.jsonObject) as TaggedValue.DateMs
            assertEquals(expectedDateMs, dateTag.ms)

            // Verify connector secret restored and sealed
            val creds = vault.openCredentials("intervals")
            assertEquals(meta["connectorApiKey"]!!.jsonPrimitive.content, creds?.get("apiKey")?.jsonPrimitive?.contentOrNull)
            val rawConn = kv.getItem("daftfit:connector:intervals.v1")!!
            assertTrue(!rawConn.contains(meta["connectorApiKey"]!!.jsonPrimitive.content))

            // 6. Re-export from Kotlin Room KMP and verify Kotlin round-trip
            val collected = RiderBackupData.collectRider(
                local = kv,
                store = store,
                connectorVault = vault,
                riderId = "default",
                riderName = expectedRider,
            )
            val reWritten = BackupFileCodec.writeBackupFile(
                secretKey = opened.secretKey,
                pubkey = opened.pubkey,
                ncryptsec = opened.ncryptsec,
                payload = collected,
                riderName = expectedRider,
                app = "kmp-test",
                nowIso = "2026-04-15T10:30:00.000Z",
                compress = true,
            )
            val reOpened = BackupFileCodec.openBackupFile(reWritten.bytes, passphrase)
            assertEquals(expectedPubkey, reOpened.pubkey)
            val reActivity = reOpened.payload["idb"]!!.jsonObject["activity"]!!.jsonArray[0].jsonObject
            val reBlob = BackupTaggedJson.decodeTagOrNull(reActivity["file"]!!.jsonObject) as TaggedValue.BlobValue
            assertContentEquals(fitBytes, reBlob.bytes)
        } finally {
            manager.closeAll()
            env.cleanup()
        }
    }
}

class BackupGoldenParityTest {
    @Test
    fun rejectsUnknownTagAndWeakPassphrase() {
        val badObj = buildJsonObject { put("\$t", "future-type") }
        val err = assertFailsWith<BackupError> {
            BackupTaggedJson.validateTree(badObj)
        }
        assertEquals("bad-value", err.code)

        val sk = ByteArray(32) { (it + 1).toByte() }
        val weak = assertFailsWith<BackupError> {
            BackupFileCodec.makeNcryptsec(sk, "short")
        }
        assertEquals("weak-passphrase", weak.code)
    }
}
