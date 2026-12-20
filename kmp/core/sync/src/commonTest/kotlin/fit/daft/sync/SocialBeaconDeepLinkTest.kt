package fit.daft.sync

import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.PairingV2
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.deeplink.DeepLinkRouter
import fit.daft.sync.deeplink.PendingDeepLinkStore
import fit.daft.sync.social.ClubTrust
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.StudioBundleValidator
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SocialBeaconDeepLinkTest {

    @Test
    fun deepLinkRouterReturnsPreviewsWithNoSideEffectsAndRejectsBadLinks() {
        val id = Nip01.generateIdentity()
        val fp = CryptoPrimitives.randomBytes(32)
        val nowS = 1_700_000_000L
        val pairing = PairingV2.createPhonePairing(
            certificateFingerprint = fp,
            hosts = listOf("192.168.1.42"),
            port = 8443,
            riderPubkey = id.pubkey,
            now = nowS,
        )

        val pairPreview = DeepLinkRouter.parse(pairing.uri, nowS = nowS)
        assertIs<DeepLinkPreview.Pair>(pairPreview)
        assertEquals(listOf("192.168.1.42"), pairPreview.hosts)
        assertEquals(8443, pairPreview.port)

        val stash = PendingDeepLinkStore()
        stash.stash(pairPreview)
        assertEquals(pairPreview, stash.peek(DeepLinkKind.PAIR))
        assertEquals(pairPreview, stash.take(DeepLinkKind.PAIR))
        assertNull(stash.peek(DeepLinkKind.PAIR))

        val circleUrl = Circles.circleInviteUrl(
            circle = Circles.newCircleId(),
            owner = id.pubkey,
            name = "Test",
            code = Circles.newCircleId(),
            mutual = false,
            relays = listOf("wss://relay.example"),
        )
        assertIs<DeepLinkPreview.Circle>(DeepLinkRouter.parse(circleUrl, nowS = nowS))

        val rules = ChallengeRules(
            id = "0123456789abcdef",
            title = "Endurance",
            description = "60 min",
            sport = "cycling",
            tier = "bronze",
            minDurationS = 3600,
        )
        val ev = Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, nowS), id.secretKey)
        val challengeUrl = Challenges.inviteLink(ev)
        assertIs<DeepLinkPreview.ChallengePreview>(DeepLinkRouter.parse(challengeUrl, nowS = nowS))

        assertIs<DeepLinkPreview.Invalid>(DeepLinkRouter.parse("daftfit://unknown?a=1", nowS = nowS))
        assertIs<DeepLinkPreview.Invalid>(DeepLinkRouter.parse("daftfit://pair?v=1&h=192.168.1.1", nowS = nowS))
        assertIs<DeepLinkPreview.Invalid>(DeepLinkRouter.parse("daftfit://pair?x=" + "a".repeat(9000), nowS = nowS))
        assertIs<DeepLinkPreview.Invalid>(DeepLinkRouter.parse("daftfit://pair?bad space=1", nowS = nowS))
    }

    @Test
    fun clubsTrustAndStudioBundleValidatorWork() {
        val kv = InMemoryVaultKeyValue()
        val clubs = ClubsManager(kv)
        val clubKey = Nip01.generateIdentity()
        val otherKey = Nip01.generateIdentity()
        clubs.add(clubKey.pubkey, "Test Club", curated = true)

        val rules = ChallengeRules(id = "fedcba9876543210", title = "Test", description = "Club test ride", sport = "cycling", tier = "bronze", minDurationS = 600)
        val clubChallenge = Challenges.parseChallenge(
            Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, 1_700_000_000L), clubKey.secretKey),
        )!!
        val personalChallenge = Challenges.parseChallenge(
            Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, 1_700_000_000L), otherKey.secretKey),
        )!!

        assertEquals(ClubTrust.CURATED, clubs.trustOf(clubChallenge))
        assertEquals(ClubTrust.PERSONAL, clubs.trustOf(personalChallenge))

        val assetBytes = "step-data".encodeToByteArray()
        val assetSha = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(assetBytes))
        val goodBundle = buildJsonObject {
            put("assets", buildJsonObject { put(assetSha, ByteEncoding.bytesToBase64(assetBytes)) })
            put("bundleId", "0123456789abcdef0123456789abcdef")
            put("circles", buildJsonArray {})
            put("definitions", buildJsonArray {})
            put("noteText", "Hello")
        }
        assertTrue(StudioBundleValidator.checkStudioBundle(goodBundle).isSuccess)

        val badBundle = buildJsonObject {
            put("assets", buildJsonObject { put(assetSha, ByteEncoding.bytesToBase64("tampered".encodeToByteArray())) })
            put("bundleId", "0123456789abcdef0123456789abcdef")
            put("circles", buildJsonArray {})
            put("definitions", buildJsonArray {})
            put("noteText", "Hello")
        }
        assertTrue(StudioBundleValidator.checkStudioBundle(badBundle).isFailure)
    }
}
