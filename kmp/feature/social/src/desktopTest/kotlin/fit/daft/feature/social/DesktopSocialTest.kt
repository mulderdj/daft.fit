package fit.daft.feature.social

import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class DesktopSocialTest {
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
