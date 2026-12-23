package fit.daft.feature.social

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.protocol.Challenges
import fit.daft.protocol.CircleInvite
import fit.daft.protocol.ClubCard
import fit.daft.protocol.ClubCardFields
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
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
