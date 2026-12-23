package fit.daft.feature.social

import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class DesktopSocialTest {
    @Test
    fun deepLinkPreviewZeroSideEffectsUntilConfirm() = runTest {
        SocialControllerSuites.runDeepLinkPreviewZeroSideEffectsUntilConfirmTest()
    }

    @Test
    fun challengeGradingAndWitnessLocal() = runTest {
        SocialControllerSuites.runChallengeGradingAndWitnessLocalTest()
    }

    @Test
    fun studioValidation() = runTest {
        SocialControllerSuites.runStudioValidationTest()
    }
}
