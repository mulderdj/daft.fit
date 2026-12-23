package fit.daft.feature.social

import fit.daft.sync.social.ReceivedInvite
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.ClubCardFields
import fit.daft.protocol.Proof
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.protocol.PairingLinkV2
import fit.daft.protocol.PairingV2
import fit.daft.storage.db.SyncOutboxDao
import fit.daft.storage.db.SyncOutboxEntity
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.social.ClubTrust
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.WitnessEngine
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shared test suite for `:feature:social` invoked on both Desktop JVM and Android Robolectric.
 */
object SocialControllerSuites {

    private class FakeSyncOutboxDao : SyncOutboxDao {
        private val rows = LinkedHashMap<String, SyncOutboxEntity>()
        override suspend fun getAll(): List<SyncOutboxEntity> = rows.values.toList()
        override suspend fun due(nowMs: Long): List<SyncOutboxEntity> = rows.values.filter { it.nextAttemptAt <= nowMs }
        override suspend fun put(entity: SyncOutboxEntity) { rows[entity.id] = entity }
        override suspend fun deleteById(id: String) { rows.remove(id) }
        override suspend fun clear() { rows.clear() }
    }

    suspend fun runDeepLinkPreviewZeroSideEffectsUntilConfirmTest() {
        val issuer = Nip01.generateIdentity()
        val clubEvent = Nip01.finalizeEvent(
            Challenges.buildClubCardTemplate(
                ClubCardFields(id = "0123456789abcdef", name = "Alps Climbers"),
                createdAt = CryptoPrimitives.currentEpochSeconds(),
            ),
            issuer.secretKey,
        )
        val clubLink = Challenges.inviteLink(clubEvent)

        val owner = Nip01.generateIdentity()
        val kv = InMemoryVaultKeyValue()
        val asked = ArrayList<Pair<ReceivedInvite, List<String>>>()
        val clubs = ClubsManager(kv)
        var pairConfirmed: DeepLinkPreview.Pair? = null
        val ctrl = SocialController(
            clubsManager = clubs,
            getPubkey = { owner.pubkey },
            onCircleInvite = { invite, relays -> asked += invite to relays },
            onDeepLinkPairConfirmed = { pairConfirmed = it },
        )
        ctrl.refresh()

        val circleLink = Circles.circleInviteUrl(
            circle = "1234567890abcdef1234567890abcdef",
            owner = issuer.pubkey,
            name = "Summit Crew",
            code = "abcdef1234567890abcdef1234567890",
            mutual = true,
            relays = listOf("wss://relay.example"),
        )
        val now = CryptoPrimitives.currentEpochSeconds()
        val pairLink = PairingV2.encodePairingLinkV2(
            PairingLinkV2(
                hosts = listOf("192.168.1.42"),
                port = 8443,
                fingerprint = ByteArray(32) { 0x11 },
                phoneEphemeralPubkey = ByteArray(32) { 0x22 },
                token = ByteArray(16) { 0x33 },
                expiresAt = now + 300L,
            ),
        )

        // Stage & CANCEL each link -> zero side effects
        ctrl.handle(SocialIntent.StageDeepLink(circleLink))
        assertTrue(ctrl.state.value.pendingDeepLink is DeepLinkPreview.Circle)
        assertTrue(asked.isEmpty())
        ctrl.handle(SocialIntent.CancelPendingDeepLink)
        assertNull(ctrl.state.value.pendingDeepLink)
        assertTrue(asked.isEmpty())

        ctrl.handle(SocialIntent.StageDeepLink(clubLink))
        assertTrue(ctrl.state.value.pendingDeepLink is DeepLinkPreview.Club)
        assertTrue(clubs.list().isEmpty())
        ctrl.handle(SocialIntent.CancelPendingDeepLink)
        assertTrue(clubs.list().isEmpty())

        ctrl.handle(SocialIntent.StageDeepLink(pairLink))
        assertTrue(ctrl.state.value.pendingDeepLink is DeepLinkPreview.Pair)
        assertNull(pairConfirmed)
        ctrl.handle(SocialIntent.CancelPendingDeepLink)
        assertNull(pairConfirmed)

        // Now explicitly CONFIRM each link -> mutations apply
        ctrl.handle(SocialIntent.StageDeepLink(circleLink))
        ctrl.handle(SocialIntent.ConfirmPendingDeepLink)
        assertEquals(issuer.pubkey, asked.single().first.owner)
        assertEquals(listOf("wss://relay.example"), asked.single().second)

        ctrl.handle(SocialIntent.StageDeepLink(clubLink))
        ctrl.handle(SocialIntent.ConfirmPendingDeepLink)
        assertEquals(1, clubs.list().size)

        ctrl.handle(SocialIntent.StageDeepLink(pairLink))
        ctrl.handle(SocialIntent.ConfirmPendingDeepLink)
        assertNotNull(pairConfirmed)
    }

    suspend fun runChallengeGradingAndWitnessLocalTest() {
        val issuer = Nip01.generateIdentity()
        val peer = Nip01.generateIdentity()
        val kv = InMemoryVaultKeyValue()
        val clubs = ClubsManager(kv)

        val rules = ChallengeRules(
            id = "fedcba9876543210",
            title = "10 min Steady",
            tier = "bronze",
            sport = "cycling",
            minDurationS = 60,
        )
        val chEvent = Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, CryptoPrimitives.currentEpochSeconds()), issuer.secretKey)
        val challenge = Challenge(
            issuer = issuer.pubkey,
            d = rules.id,
            coordinate = "${Challenges.CHALLENGE_KIND}:${issuer.pubkey}:${rules.id}",
            rules = rules,
            event = chEvent,
        )
        val fitBytes = ByteArray(128) { 0x42 }
        val fitSha = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(fitBytes))
        val shortRide = GradeRideInput(
            startMs = 1_766_000_000_000L,
            sport = "cycling",
            samples = List(20) { GradeSample(power = 200.0) },
        )
        val passingRide = GradeRideInput(
            startMs = 1_766_000_000_000L,
            sport = "cycling",
            samples = List(120) { GradeSample(power = 220.0) },
        )

        val witnessEngine = WitnessEngine(
            getPubkey = { issuer.pubkey },
            getSecretKey = { issuer.secretKey.copyOf() },
            challengeLookup = { coord -> if (coord == challenge.coordinate) challenge else null },
            loadFitAndRide = { sha -> if (sha == fitSha) fitBytes to shortRide else null },
        )

        val ctrl = SocialController(
            clubsManager = clubs,
            getPubkey = { issuer.pubkey },
            witnessEngine = witnessEngine,
            initialChallenges = listOf(challenge),
        )
        ctrl.refresh()
        assertEquals(ClubTrust.PERSONAL, ctrl.state.value.challenges.single().trustTier)

        // Adding issuer as club upgrades trust tier to CURATED
        ctrl.handle(SocialIntent.AddClub(issuer.pubkey, "Verified Club", curated = true))
        assertEquals(ClubTrust.CURATED, ctrl.state.value.challenges.single().trustTier)

        // Local grading passes on valid ride
        ctrl.handle(SocialIntent.GradeChallengeLocally(challenge.coordinate, passingRide, fitBytes, GradeAthlete(ftp = 250.0)))
        assertEquals(true, ctrl.state.value.challenges.single().lastGradePassed)

        // Witness refuses tampered claim when local ride fails rules
        val bogusProof = Proof(
            medal = "gold",
            fitSha256Prefix = fitSha.take(12),
            completedAt = "2025-12-17T12:00:00Z",
            durationS = 120,
            compliancePct = 100,
            cardiacDriftPct = 1.0,
            minWbalPct = 80,
        )
        ctrl.handle(SocialIntent.WitnessPeerEffort(peer.pubkey, challenge.coordinate, bogusProof, fitSha, GradeAthlete(ftp = 250.0)))
        assertTrue(ctrl.state.value.challenges.single().witnessStatus?.startsWith("refused:") == true)
    }

    suspend fun runStudioValidationTest() {
        val ctrl = SocialController(clubsManager = ClubsManager(InMemoryVaultKeyValue()))
        ctrl.refresh()

        // Invalid studio draft (missing title)
        ctrl.handle(SocialIntent.ValidateStudioDraft)
        assertFalse(ctrl.state.value.studioDraft.bundleValid)
        assertNotNull(ctrl.state.value.studioDraft.bundleValidationError)

        // Valid studio draft
        ctrl.handle(
            SocialIntent.UpdateStudioDraft {
                it.copy(title = "Hill Climb Challenge", targetValue = "1000", durationSec = "1800", noteText = "Ride up steady.")
            },
        )
        ctrl.handle(SocialIntent.ValidateStudioDraft)
        assertTrue(ctrl.state.value.studioDraft.bundleValid)
        assertNotNull(ctrl.state.value.studioDraft.previewJson)
    }
}
