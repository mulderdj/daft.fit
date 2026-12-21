package fit.daft.feature.social

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.CircleInvite
import fit.daft.protocol.ClubCard
import fit.daft.protocol.ClubCardFields
import fit.daft.protocol.RedactedRide
import fit.daft.protocol.SharedSummary
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.ClubEntry
import fit.daft.sync.social.ClubTrust
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.maps.RouteMapPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class SocialRenderSmokeTest {
    private fun render(width: Int, height: Int, mode: DaftThemeMode, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(mode = mode) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    private val sizes = listOf(
        Triple(390, 844, DaftWindowSizeClass.COMPACT),
        Triple(844, 390, DaftWindowSizeClass.MEDIUM),
        Triple(1280, 800, DaftWindowSizeClass.EXPANDED),
    )
    private val themes = listOf(DaftThemeMode.DARK, DaftThemeMode.LIGHT)

    private fun baseState(): SocialUiState {
        val id = Nip01.generateIdentity()
        val rules = ChallengeRules(id = "0123456789abcdef", title = "Col Century", tier = "silver", sport = "cycling", minDistanceM = 100_000)
        val chEv = Nip01.finalizeEvent(Challenges.buildChallengeTemplate(rules, CryptoPrimitives.currentEpochSeconds()), id.secretKey)
        val ch = Challenge(id.pubkey, rules.id, "${Challenges.CHALLENGE_KIND}:${id.pubkey}:${rules.id}", rules, chEv)
        return SocialUiState(
            isLoading = false,
            myPubkey = id.pubkey,
            myNpub = "npub1example00000000000000000000000000000000000000000000000",
            circles = listOf(CircleRecord("c1", "Morning Group", id.pubkey, "ep1", "key", listOf(id.pubkey), listOf(id.pubkey))),
            selectedCircleId = "c1",
            circlePosts = listOf(
                CirclePostItem("p1", "c1", id.pubkey, "Tempo Loop", "cycling", 3600, 32_000.0, false, "Solid ride", 1000L, listOf(CircleCommentItem("cm1", id.pubkey, "Alex", "Nice!", 1010L))),
            ),
            sharePreview = CircleSharePreview(
                rideId = "r1",
                circleId = "c1",
                redacted = RedactedRide("circle", SharedSummary("cycling", "Home Loop", 1000L, 1800L, 15_000L, 120L), emptyList(), false, emptyList(), emptyList()),
                gpsStripped = true,
                zonesApplied = 1,
                note = "Privacy checked",
            ),
            follows = listOf(FollowItem(id.pubkey, "npub1peer0000000000000000000000", "Alex", 1000L, 2, listOf("wss://a", "wss://b"))),
            challenges = listOf(ChallengeItem(ch, ClubTrust.CURATED, effortSummary = "Passed locally (silver)", witnessStatus = "witnessed")),
            studioDraft = StudioDraftState(title = "Spring Gran Fondo", targetValue = "120", durationSec = "14400", noteText = "Steady day", bundleValid = true, previewJson = "{\"bundleId\":\"0000\"}"),
            clubs = listOf(ClubEntry(id.pubkey, "Alps Club", 1000L, curated = true)),
            liveRiders = listOf(
                LiveRiderItem("b1", id.pubkey, "Sam", "cycling", 245, 158, 9.2, 1200, listOf(RouteMapPoint(45.0, 6.0), RouteMapPoint(45.01, 6.01))),
            ),
            selectedLiveBeaconId = "b1",
        )
    }

    @Test
    fun renderAllSocialTabsAcrossSizesAndThemes() {
        val base = baseState()
        for (tab in SocialTab.entries) {
            val st = base.copy(activeTab = tab)
            for ((w, h, cls) in sizes) {
                for (mode in themes) {
                    render(w, h, mode) {
                        SocialContent(state = st, windowSizeClass = cls, preferNativeMap = false)
                    }
                }
            }
        }
    }

    @Test
    fun renderDeepLinkPreviewDialogsAcrossTypesSizesAndThemes() {
        val id = Nip01.generateIdentity()
        val clubEv = Nip01.finalizeEvent(Challenges.buildClubCardTemplate(ClubCardFields("abcdef0123456789", "Alps CC"), 1000L), id.secretKey)
        val previews = listOf(
            DeepLinkPreview.Pair("daftfit://pair?...", listOf("192.168.1.42"), 8443, 2000L, 180L, "1111 2222"),
            DeepLinkPreview.Circle("daftfit://circle?...", CircleInvite("c1", id.pubkey, "Morning Crew", "code123", true, listOf("wss://relay.example"))),
            DeepLinkPreview.Club("daftfit://club?...", ClubCard(id.pubkey, "abcdef0123456789", ClubCardFields("abcdef0123456789", "Alps CC"), clubEv)),
            DeepLinkPreview.Invalid("bad-link", "Not a recognized link"),
        )
        for (p in previews) {
            for ((w, h, _) in sizes) {
                for (mode in themes) {
                    render(w, h, mode) {
                        DeepLinkPreviewDialogContent(preview = p, onCancel = {}, onConfirm = {})
                    }
                }
            }
        }
    }
}
