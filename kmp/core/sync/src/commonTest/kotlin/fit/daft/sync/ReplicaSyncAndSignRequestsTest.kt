package fit.daft.sync

import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.KeyVault
import fit.daft.sync.identity.DaftIdentityManager
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ReplicaSyncAndSignRequestsTest {

    @Test
    fun identityManagerUsesWritePlaintextFirstAndArchivesOnRecover() = runTest {
        val base = InMemoryVaultKeyValue()
        val sealer = FakeTestSealer()
        var now = 1_000L
        val vault = KeyVault(
            base = base,
            isSecret = { it == DaftIdentityManager.STORAGE_KEY_IDENTITY },
            initialSealers = listOf(sealer),
            clockMs = { now },
        )
        val mgr = DaftIdentityManager(vault = vault, maxLogN = { 16 }, clockMs = { now })

        val first = mgr.ensureIdentityAsync()
        val sealedRaw = base.getItem(DaftIdentityManager.STORAGE_KEY_IDENTITY)!!
        assertTrue(sealedRaw.contains("\"sealed\""))
        assertFalse(sealedRaw.contains(first.secretKeyHex))

        val recoveredSource = Nip01.generateIdentity()
        val ncryptsec = Nip49.encryptSecretKey(recoveredSource.secretKey, "strong-passphrase", logN = 16)
        now = 2_000L
        val second = mgr.importBackup(ncryptsec, "strong-passphrase")
        assertNotEquals(first.pubkey, second.pubkey)
        assertEquals(recoveredSource.pubkey, second.pubkey)
        val archived = base.getItem("${DaftIdentityManager.STORAGE_KEY_IDENTITY}.replaced.2000")
        assertTrue(archived != null && archived.contains("\"sealed\""))
    }
}
