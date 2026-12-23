package fit.daft.feature.social

import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidSocialTest {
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
