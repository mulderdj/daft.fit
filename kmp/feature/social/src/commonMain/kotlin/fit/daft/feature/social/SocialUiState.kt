package fit.daft.feature.social

import fit.daft.protocol.Award
import fit.daft.protocol.Challenge
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.social.ClubEntry
import fit.daft.sync.social.ClubTrust

enum class SocialTab(val label: String) {
    CHALLENGES("Challenges"),
    STUDIO("Studio"),
    CLUBS("Clubs"),
}

data class ChallengeItem(
    val challenge: Challenge,
    val trustTier: ClubTrust,
    val award: Award? = null,
    val witnessStatus: String? = null,
    val effortSummary: String? = null,
    val lastGradePassed: Boolean? = null,
    val lastGradeMedal: String? = null,
)

data class StudioDraftState(
    val title: String = "",
    val sport: String = "cycling",
    val metric: String = "distance",
    val targetValue: String = "100",
    val durationSec: String = "3600",
    val noteText: String = "",
    val bundleValidationError: String? = null,
    val bundleValid: Boolean = false,
    val previewJson: String? = null,
)

data class SocialUiState(
    val isLoading: Boolean = false,
    val activeTab: SocialTab = SocialTab.CHALLENGES,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val myPubkey: String = "",
    val myNpub: String = "",
    val challenges: List<ChallengeItem> = emptyList(),
    val studioDraft: StudioDraftState = StudioDraftState(),
    val clubs: List<ClubEntry> = emptyList(),
    val pendingDeepLink: DeepLinkPreview? = null,
)
