package fit.daft.feature.social

import fit.daft.sync.social.ReceivedInvite
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.ClubCardFields
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.PairingLinkV2
import fit.daft.protocol.PairingV2
import fit.daft.sync.deeplink.DeepLinkPreview
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shared test suite for `:feature:social` invoked on both Desktop JVM and Android Robolectric.
 */
object SocialControllerSuites {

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
        val asked = ArrayList<Pair<ReceivedInvite, List<String>>>()
        val challengeLinks = ArrayList<String>()
        var pairConfirmed: DeepLinkPreview.Pair? = null
        val ctrl = SocialController(
            getPubkey = { owner.pubkey },
            onCircleInvite = { invite, relays -> asked += invite to relays },
            onChallengeLink = { challengeLinks += it },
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

        // an organiser's card goes to the Challenges page, which has its own Join
        ctrl.handle(SocialIntent.StageDeepLink(clubLink))
        assertNull(ctrl.state.value.pendingDeepLink)
        assertEquals(listOf(clubLink), challengeLinks)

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

        ctrl.handle(SocialIntent.StageDeepLink(pairLink))
        ctrl.handle(SocialIntent.ConfirmPendingDeepLink)
        assertNotNull(pairConfirmed)
    }
}
