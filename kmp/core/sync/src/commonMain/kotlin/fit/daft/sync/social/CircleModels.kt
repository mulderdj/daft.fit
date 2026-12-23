package fit.daft.sync.social

import fit.daft.protocol.CircleRules
import fit.daft.protocol.Circles
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.ParsedCircleChallengeAsset
import fit.daft.protocol.ParsedCircleFile
import fit.daft.protocol.ParsedCircleGroupRide
import fit.daft.protocol.ParsedCircleNote
import fit.daft.protocol.ParsedCirclePhoto
import fit.daft.protocol.SharedSummary
import kotlinx.serialization.Serializable

// What a rider's vault keeps of their circles. Field names are the web app's, so a backup of either
// app reads in the other.

@Serializable
data class CircleMember(
    val pubkey: String,
    /** pending, member, removed or left */
    val status: String,
    val at: Long = 0L,
) {
    val isMember: Boolean get() = status == "member"
}

/**
 * A circle as this rider has it. It carries no keys: those are kept apart, sealed to the rider.
 *
 * @property role owner or member
 * @property status joining, active, removed or left
 * @property mutual the owner approves who accepted an invite
 * @property admins besides the owner, who always is one
 * @property hidden "mutual": the hidden circle of mutual follows, never shown as a circle
 */
@Serializable
data class CircleRecord(
    val id: String,
    val name: String,
    val owner: String,
    val role: String,
    val status: String,
    val mutual: Boolean = true,
    val members: List<CircleMember> = emptyList(),
    val epoch: String? = null,
    val categories: Map<String, Boolean>? = null,
    val createdAt: Long = 0L,
    val epochAt: Long? = null,
    val admins: List<String>? = null,
    val rules: CircleRules? = null,
    val rulesAt: Long? = null,
    val hidden: String? = null,
) {
    val isOwner: Boolean get() = role == "owner"
    val isActive: Boolean get() = status == "active"
    val memberKeys: List<String> get() = members.filter { it.isMember }.map { it.pubkey }
    val pendingKeys: List<String> get() = members.filter { it.status == "pending" }.map { it.pubkey }
}

/** An invite received, or read from a link. */
@Serializable
data class ReceivedInvite(
    val circle: String,
    val owner: String,
    val name: String = "",
    val code: String,
    val mutual: Boolean = true,
)

/** A post in a circle: a shared ride or a note. */
sealed interface CircleItem {
    val circle: String
    val post: String
    val author: String
    val by: String
    val eventId: String
    val createdAt: Long
    val pictures: List<ParsedCirclePhoto>

    /** What comments, reactions and answers point at. */
    val coordinate: String get() = Circles.circlePostCoordinate(circle, post, author)

    /** The name its writer went by, else their short key. */
    val who: String get() = by.ifBlank { shortKey(author) }
}

fun shortKey(pubkey: String): String = "${pubkey.take(8)}…${pubkey.takeLast(4)}"

@Serializable
data class CircleRide(
    override val circle: String,
    override val post: String,
    override val author: String,
    override val by: String = "",
    override val eventId: String,
    override val createdAt: Long,
    val summary: SharedSummary,
    val file: ParsedCircleFile? = null,
    val photos: List<ParsedCirclePhoto> = emptyList(),
    /** the award its rider claims for it, for members to witness */
    val claim: CircleClaim? = null,
) : CircleItem {
    override val pictures: List<ParsedCirclePhoto> get() = photos
}

/** A claim to a challenge that goes with a ride, so members can witness it. */
@Serializable
data class CircleClaim(val coordinate: String, val proof: String)

/** A post that isn't a ride: a post, an announcement, a group ride or a challenge. */
@Serializable
data class CircleNote(
    override val circle: String,
    override val post: String,
    override val author: String,
    override val by: String = "",
    override val eventId: String,
    override val createdAt: Long,
    val type: String,
    val text: String = "",
    val photo: ParsedCirclePhoto? = null,
    val photos: List<ParsedCirclePhoto> = emptyList(),
    val ride: ParsedCircleGroupRide? = null,
    val challenge: NostrEvent? = null,
    val asset: ParsedCircleChallengeAsset? = null,
    val children: List<NostrEvent>? = null,
    val postedAt: Long? = null,
    val mentions: List<String> = emptyList(),
) : CircleItem {
    override val pictures: List<ParsedCirclePhoto> get() = photos.ifEmpty { listOfNotNull(photo) }
    /** When it was written: an edit keeps the first time. */
    val writtenAtMs: Long get() = (postedAt ?: createdAt) * 1000

    companion object {
        fun of(circle: String, post: String, author: String, by: String, eventId: String, createdAt: Long, n: ParsedCircleNote): CircleNote =
            CircleNote(
                circle, post, author, by, eventId, createdAt, n.type, n.text, n.photo, n.photos, n.ride, n.challenge, n.asset, n.children,
                n.postedAt, n.mentions,
            )
    }
}

/** A comment, an answer to a group ride ([rsvp]) or a reaction ([react]). */
@Serializable
data class CircleComment(
    val id: String,
    /** the coordinate of the post it is on */
    val on: String,
    val author: String,
    val by: String = "",
    val createdAt: Long,
    val text: String = "",
    val rsvp: String? = null,
    val react: String? = null,
    val mentions: List<String> = emptyList(),
) {
    val who: String get() = by.ifBlank { shortKey(author) }
}

/** A member's answer or reaction; only their newest counts. */
data class CircleAnswer(val author: String, val by: String, val answer: String, val createdAt: Long) {
    val who: String get() = by.ifBlank { shortKey(author) }
}

/** What this device put in a circle. */
@Serializable
data class SharedPost(
    val rideId: String,
    val circle: String,
    val post: String,
    val eventId: String,
    val fileSha256: String? = null,
)

data class MemberName(val pubkey: String, val name: String)

/** Someone named the rider in [post], or in a comment on it. */
data class CircleMention(val post: CircleItem, val by: String, val comment: Boolean)

/** A photo made small already. */
class PhotoUpload(val bytes: ByteArray, val w: Int, val h: Int)

class RouteUpload(val bytes: ByteArray, val format: String, val name: String, val distanceM: Double, val climbM: Double?)

class GroupRideDraft(val title: String, val startAt: Long, val place: String = "", val route: RouteUpload? = null)

class WitnessMark(val circle: String, val from: String, val coordinate: String, val proof: String, val sig: String)

@Serializable
internal data class CircleKeys(
    val epochs: Map<String, String> = emptyMap(),
    val order: List<String> = emptyList(),
    val code: String? = null,
)

@Serializable
internal data class CircleInbox(val seen: List<String> = emptyList(), val since: Long = 0L)

@Serializable
internal data class CircleProfile(
    val author: String,
    val createdAt: Long,
    val avatar: ParsedCircleFile? = null,
    val by: String? = null,
)
