package fit.daft.sync

import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.PairingV2
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.deeplink.DeepLinkRouter
import fit.daft.sync.deeplink.PendingDeepLinkStore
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
}
