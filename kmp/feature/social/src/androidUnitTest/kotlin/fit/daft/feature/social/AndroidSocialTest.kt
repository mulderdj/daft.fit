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
    fun circleShareRedactsGpsAndZones() = runTest {
        SocialControllerSuites.runCircleShareRedactsGpsAndZonesTest()
    }

    @Test
    fun deepLinkPreviewZeroSideEffectsUntilConfirm() = runTest {
        SocialControllerSuites.runDeepLinkPreviewZeroSideEffectsUntilConfirmTest()
    }

    @Test
    fun challengeGradingAndWitnessLocal() = runTest {
        SocialControllerSuites.runChallengeGradingAndWitnessLocalTest()
    }

    @Test
    fun followsNpubAndStudioValidation() = runTest {
        SocialControllerSuites.runFollowsNpubAndStudioValidationTest()
    }
}
