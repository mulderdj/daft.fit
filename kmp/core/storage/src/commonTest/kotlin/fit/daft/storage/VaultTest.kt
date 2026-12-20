package fit.daft.storage

import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.ConnectorVaultError
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.KeyVault
import fit.daft.storage.vault.KeyVaultError
import fit.daft.storage.vault.KeyVaultOpenResult
import fit.daft.storage.vault.PlatformSealer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
private class FakeSealer(
    override val kind: String = "fake",
    private val corruptOpen: Boolean = false,
    private val failSeal: Boolean = false,
    private val keyByte: Int = 0x42,
) : PlatformSealer {
    override suspend fun isAvailable(): Boolean = true
    override suspend fun seal(plaintext: String): String {
        if (failSeal) throw IllegalStateException("seal boom")
        val bytes = plaintext.encodeToByteArray().map { (it.toInt() xor keyByte).toByte() }.toByteArray()
        return Base64.Default.encode(bytes)
    }

    override suspend fun open(data: String): String {
        if (corruptOpen) return "corrupted-output"
        val bytes = Base64.Default.decode(data).map { (it.toInt() xor keyByte).toByte() }.toByteArray()
        return bytes.decodeToString()
    }
}

class VaultTest {
    private val idKey = "daftfit:nostr:identity.v1"

    private fun record(hex: String, pubkey: String = "aa".repeat(32)): String =
        """{"secretKeyHex":"$hex","pubkey":"$pubkey","createdAt":1700000000}"""

    @Test
    fun roundTripVerifyFailureKeepsPlaintextWhenConfigured() = runTest {
        val base = InMemoryVaultKeyValue()
        val vault = KeyVault(
            base = base,
            isSecret = { it == idKey },
            initialSealers = listOf(FakeSealer(corruptOpen = true)),
            clockMs = { 1000L },
        )
        val plain = record("11".repeat(32))
        val err = assertFailsWith<KeyVaultError> {
            vault.setSecret(idKey, plain, writePlaintextFirst = true)
        }
        assertEquals("seal-failed", err.code)
        // Plaintext remained intact so key is never lost
        assertEquals(plain, base.getItem(idKey))
    }

    @Test
    fun unopenedSealedRecordIsQuarantinedAndReplacedKeyIsArchived() = runTest {
        val base = InMemoryVaultKeyValue()
        var now = 1000L
        val sealer1 = FakeSealer(kind = "k1", keyByte = 0x33)
        val vault1 = KeyVault(base, { it == idKey }, listOf(sealer1), clockMs = { now })

        val recA = record("aa".repeat(32), "01".repeat(32))
        vault1.setSecret(idKey, recA)
        assertTrue(base.getItem(idKey)!!.contains(""""v":2"""))
        assertFalse(base.getItem(idKey)!!.contains("aa".repeat(32)))

        // Replace with a DIFFERENT key while opened -> archives old sealed key to .replaced.<ts>
        now = 2000L
        val recB = record("bb".repeat(32), "02".repeat(32))
        vault1.setSecret(idKey, recB)
        assertNotNull(base.getItem("$idKey.replaced.2000"))

        // Fresh vault WITHOUT sealer k1 cannot open recB -> locked, then replacing quarantines to .unopened.<ts>
        now = 3000L
        val vault2 = KeyVault(base, { it == idKey }, listOf(FakeSealer(kind = "k2", keyByte = 0x55)), clockMs = { now })
        assertEquals(KeyVaultOpenResult.LOCKED, vault2.open(idKey))
        assertTrue(vault2.isLocked(idKey))

        val recC = record("cc".repeat(32), "03".repeat(32))
        vault2.setSecret(idKey, recC)
        val quarantined = base.getItem("$idKey.unopened.3000")
        assertNotNull(quarantined)
        assertTrue(quarantined.contains(""""kind":"k1""""))
    }

    @Test
    fun legacyPlaintextMigratesOnOpenAndSealsReplacedBackups() = runTest {
        val base = InMemoryVaultKeyValue()
        val legacy = record("dd".repeat(32))
        val legacyReplaced = record("ee".repeat(32))
        base.setItem(idKey, legacy)
        base.setItem("$idKey.replaced.500", legacyReplaced)

        val vault = KeyVault(base, { it == idKey }, listOf(FakeSealer()))
        assertEquals(KeyVaultOpenResult.SEALED, vault.open(idKey))
        assertEquals(legacy, vault.getItem(idKey))
        assertFalse(base.getItem(idKey)!!.contains("dd".repeat(32)))
        assertFalse(base.getItem("$idKey.replaced.500")!!.contains("ee".repeat(32)))
    }

    @Test
    fun directPlainWriteToSecretKeyIsForbidden() {
        val base = InMemoryVaultKeyValue()
        val vault = KeyVault(base, { it == idKey }, listOf(FakeSealer()))
        val err = assertFailsWith<KeyVaultError> {
            vault.setItem(idKey, record("ff".repeat(32)))
        }
        assertEquals("plain-write-forbidden", err.code)
    }

    @Test
    fun connectorVaultIsFailClosedAndGuardsIfKey() = runTest {
        val base = InMemoryVaultKeyValue()
        val noSealer = ConnectorVault(base, emptyList())
        val err = assertFailsWith<ConnectorVaultError> {
            noSealer.saveCredentials("intervals", buildJsonObject { put("apiKey", "secret-12345678") })
        }
        assertEquals("no-sealer", err.code)
        assertNull(base.getItem("daftfit:connector:intervals.v1"))

        val vault = ConnectorVault(base, listOf(FakeSealer()))
        vault.saveCredentials(
            "intervals",
            buildJsonObject { put("apiKey", "secret-12345678") },
            buildJsonObject { put("athleteId", "i1"); put("apiKey", "must-strip") },
        )
        val raw = base.getItem("daftfit:connector:intervals.v1")!!
        assertFalse(raw.contains("secret-12345678"))
        assertFalse(raw.contains("must-strip"))

        // ifKey prevents stale token renewal from resurrecting a wiped key
        vault.wipeCredentials("intervals")
        vault.saveCredentials(
            "intervals",
            buildJsonObject { put("apiKey", "resurrected") },
            ifKey = "secret-12345678",
        )
        assertNull(vault.openCredentials("intervals"))
        assertNull(base.getItem("daftfit:connector:intervals.v1"))

        // Plaintext secret detector rejects leaks
        assertFailsWith<ConnectorVaultError> {
            ConnectorVault.assertNoPlaintextSecrets(
                buildJsonObject { put("apiKey", "leaked-value") },
            )
        }
        assertEquals("none", noSealer.sealerKind)
        assertEquals("fake", vault.sealerKind)
    }
}
