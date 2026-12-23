package fit.daft.feature.social

import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class DesktopSocialTest {
    @Test
    fun deepLinkPreviewZeroSideEffectsUntilConfirm() = runTest {
        SocialControllerSuites.runDeepLinkPreviewZeroSideEffectsUntilConfirmTest()
    }
}
