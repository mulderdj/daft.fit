package fit.daft.feature.social

import fit.daft.protocol.Award
import fit.daft.protocol.Challenge
import fit.daft.protocol.RedactedRide
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.ClubEntry
import fit.daft.sync.social.ClubTrust
import fit.daft.ui.maps.RouteMapPoint

enum class SocialTab(val label: String) {
    CIRCLES("Circles"),
    FOLLOWING("Following"),
    CHALLENGES("Challenges"),
    STUDIO("Studio"),
    CLUBS("Clubs"),
    LIVE("Live Now"),
}

data class CircleCommentItem(
    val id: String,
    val authorPubkey: String,
    val authorLabel: String,
    val text: String,
    val createdAt: Long,
)

data class CirclePostItem(
    val postId: String,
    val circleId: String,
    val authorPubkey: String,
    val title: String,
    val sport: String,
    val durationSec: Int,
    val distanceM: Double?,
    val hasRoute: Boolean,
    val note: String,
    val createdAt: Long,
    val comments: List<CircleCommentItem> = emptyList(),
)

data class CircleSharePreview(
    val rideId: String,
    val circleId: String,
    val redacted: RedactedRide,
    val gpsStripped: Boolean,
    val zonesApplied: Int,
    val note: String,
)

data class FollowItem(
    val pubkey: String,
    val npub: String,
    val label: String,
    val addedAt: Long,
    val relayCount: Int,
    val relays: List<String> = emptyList(),
)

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

data class LiveRiderItem(
    val beaconId: String,
    val pubkey: String,
    val label: String,
    val sport: String,
    val power: Int?,
    val hr: Int?,
    val speedMps: Double?,
    val elapsedSec: Int,
    val points: List<RouteMapPoint> = emptyList(),
    val updatedAtMs: Long = 0L,
)

data class SocialUiState(
    val isLoading: Boolean = false,
    val activeTab: SocialTab = SocialTab.CIRCLES,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val myPubkey: String = "",
    val myNpub: String = "",
    val circles: List<CircleRecord> = emptyList(),
    val selectedCircleId: String? = null,
    val activeInviteUrl: String? = null,
    val circlePosts: List<CirclePostItem> = emptyList(),
    val sharePreview: CircleSharePreview? = null,
    val follows: List<FollowItem> = emptyList(),
    val challenges: List<ChallengeItem> = emptyList(),
    val studioDraft: StudioDraftState = StudioDraftState(),
    val clubs: List<ClubEntry> = emptyList(),
    val liveRiders: List<LiveRiderItem> = emptyList(),
    val selectedLiveBeaconId: String? = null,
    val ownBeaconActive: Boolean = false,
    val pendingDeepLink: DeepLinkPreview? = null,
)
