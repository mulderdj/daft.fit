package fit.daft.sync

import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.Proof
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.storage.vault.KeyVault
import fit.daft.sync.identity.DaftIdentityManager
import fit.daft.sync.phonelink.SignRequest
import fit.daft.sync.phonelink.SignRequestOutcome
import fit.daft.sync.phonelink.SignRequestProcessor
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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

    @Test
    fun signRequestProcessorRejectsTamperedClaimAndRequiresUserConfirmation() = runTest {
        val issuer = Nip01.generateIdentity()
        val rules = ChallengeRules(id = "0123456789abcdef", title = "30m", description = "Ride 30 minutes", sport = "cycling", tier = "bronze", minDurationS = 1800)
        val challenge = Challenges.parseChallenge(
            Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, 1_700_000_000L), issuer.secretKey),
        )!!

        val shortRide = GradeRideInput(
            samples = (0 until 600).map { GradeSample(t = it.toDouble(), power = 200.0) },
            startMs = 1_700_000_000_000L,
            sport = "cycling",
        )
        val fakeProof = Proof(
            v = Challenges.PROOF_VERSION,
            fitSha256Prefix = "000000000000",
            completedAt = "2026-12-20T00:00:00Z",
            durationS = 3600,
            compliancePct = null,
            cardiacDriftPct = null,
            minWbalPct = null,
        )
        var userAsked = false
        var signedCount = 0

        val rejectProc = SignRequestProcessor(
            loadLocalRide = { byteArrayOf(1, 2, 3) to shortRide },
            challengeLookup = { challenge },
            confirmWithUser = { userAsked = true; true },
            signAward = { _, _ -> signedCount++ },
        )
        val rejected = rejectProc.process(
            SignRequest(id = "req-1", type = "claim", rideId = "r-short", coordinate = challenge.coordinate, claimedProof = fakeProof),
            athlete = GradeAthlete(ftp = 250.0),
        )
        assertIs<SignRequestOutcome.Rejected>(rejected)
        assertEquals("did-not-pass", rejected.reason)
        assertFalse(userAsked)
        assertEquals(0, signedCount)

        val longRide = shortRide.copy(
            samples = (0 until 1900).map { GradeSample(t = it.toDouble(), power = 200.0) },
        )
        var declinedCount = 0
        val declineProc = SignRequestProcessor(
            loadLocalRide = { byteArrayOf(4, 5, 6) to longRide },
            challengeLookup = { challenge },
            confirmWithUser = { false },
            signAward = { _, _ -> declinedCount++ },
        )
        assertIs<SignRequestOutcome.Declined>(
            declineProc.process(
                SignRequest(id = "req-2", type = "claim", rideId = "r-long", coordinate = challenge.coordinate),
                athlete = GradeAthlete(ftp = 250.0),
            ),
        )
        assertEquals(0, declinedCount)

        var approvedCount = 0
        val approveProc = SignRequestProcessor(
            loadLocalRide = { byteArrayOf(4, 5, 6) to longRide },
            challengeLookup = { challenge },
            confirmWithUser = { true },
            signAward = { _, _ -> approvedCount++ },
        )
        val signed = approveProc.process(
            SignRequest(id = "req-3", type = "claim", rideId = "r-long", coordinate = challenge.coordinate),
            athlete = GradeAthlete(ftp = 250.0),
        )
        assertIs<SignRequestOutcome.Signed>(signed)
        assertEquals(1, approvedCount)
        assertEquals(1900, signed.proof?.durationS)
    }
}
