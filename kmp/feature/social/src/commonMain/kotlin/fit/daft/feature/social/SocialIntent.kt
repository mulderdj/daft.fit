package fit.daft.feature.social

import fit.daft.protocol.Proof
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput

/**
 * Unidirectional intents for `:feature:social`.
 */
sealed interface SocialIntent {
    data object Refresh : SocialIntent
    data class SelectTab(val tab: SocialTab) : SocialIntent
    data object DismissStatus : SocialIntent

    // Circles
    data class SelectCircle(val circleId: String) : SocialIntent
    data class CreateCircle(val name: String) : SocialIntent
    data class OpenInvite(val circleId: String) : SocialIntent
    data object CloseInvite : SocialIntent
    data class PrepareCircleSharePreview(
        val circleId: String,
        val ride: RideToShare,
        val samples: List<SampleToShare>,
        val note: String = "",
    ) : SocialIntent
    data object ConfirmPublishCircleShare : SocialIntent
    data object CancelCircleShare : SocialIntent
    data class PostCircleComment(
        val circleId: String,
        val postId: String,
        val author: String,
        val text: String,
    ) : SocialIntent

    // Following
    data class FollowPeer(val npubOrHex: String, val label: String = "") : SocialIntent
    data class UnfollowPeer(val pubkey: String) : SocialIntent

    // Challenges & Studio
    data class GradeChallengeLocally(
        val coordinate: String,
        val ride: GradeRideInput,
        val fitBytes: ByteArray,
        val athlete: GradeAthlete = GradeAthlete(),
    ) : SocialIntent
    data class WitnessPeerEffort(
        val athletePubkey: String,
        val coordinate: String,
        val claimedProof: Proof,
        val fitSha256: String,
        val athlete: GradeAthlete = GradeAthlete(),
    ) : SocialIntent
    data class UpdateStudioDraft(val transform: (StudioDraftState) -> StudioDraftState) : SocialIntent
    data object ValidateStudioDraft : SocialIntent

    // Clubs
    data class AddClub(val npubOrHex: String, val name: String, val curated: Boolean = false) : SocialIntent
    data class RemoveClub(val pubkey: String) : SocialIntent

    // Deep-link preview confirmation (strictly preview-only until explicit confirm)
    data class StageDeepLink(val rawUri: String) : SocialIntent
    data object CancelPendingDeepLink : SocialIntent
    data object ConfirmPendingDeepLink : SocialIntent
}
