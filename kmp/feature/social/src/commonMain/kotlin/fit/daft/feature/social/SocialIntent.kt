package fit.daft.feature.social

import fit.daft.protocol.Proof
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput

/**
 * Unidirectional intents for `:feature:social`.
 */
sealed interface SocialIntent {
    data object Refresh : SocialIntent
    data class SelectTab(val tab: SocialTab) : SocialIntent
    data object DismissStatus : SocialIntent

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
