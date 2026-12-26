package fit.daft.feature.social

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import fit.daft.sync.social.CardAudience
import fit.daft.sync.social.CardParts
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.CoachedRider
import fit.daft.sync.social.ProfileShares
import fit.daft.sync.social.PublicMedal
import fit.daft.sync.social.RiderCard
import fit.daft.sync.social.RiderCards
import fit.daft.sync.social.SharedCard
import fit.daft.sync.social.shortKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow

/** Rider profiles, what others see of the rider, and coaching: what You and the profile pages work with. */
class ProfilesController(
    private val cards: RiderCards,
    private val challenges: ChallengesManager,
    val ui: CirclesController,
) {
    val changes: StateFlow<Int> = cards.changes
    private val medals = LinkedHashMap<String, List<PublicMedal>>()

    class Person(
        val pubkey: String,
        val name: String,
        val followed: Boolean,
        val mutual: Boolean,
        /** They made the rider their coach. */
        val coached: Boolean,
        /** They are the rider's coach. */
        val isCoach: Boolean,
        /** When they said they follow the rider, in ms. */
        val since: Long?,
    )

    fun shares(): ProfileShares = cards.shares()
    fun coached(): List<CoachedRider> = cards.coached()

    fun nameOf(pubkey: String): String = ui.followed().firstOrNull { it.pubkey == pubkey }?.label?.takeIf { it.isNotBlank() }
        ?: ui.circles.nameOf(pubkey).ifBlank { ui.active().firstNotNullOfOrNull { c -> ui.nameOf(c.id, pubkey).takeIf { it.isNotBlank() && it != shortKey(pubkey) } } ?: shortKey(pubkey) }

    fun person(pubkey: String): Person = Person(
        pubkey = pubkey,
        name = nameOf(pubkey),
        followed = ui.followed().any { it.pubkey == pubkey },
        mutual = ui.circles.isMutual(pubkey),
        coached = coached().any { it.pubkey == pubkey },
        isCoach = shares().coach?.pubkey == pubkey,
        since = ui.circles.followers()[pubkey]?.takeIf { it.on }?.at,
    )

    fun following(): List<Person> = ui.followed().map { person(it.pubkey) }

    /** Who follows the rider, the newest first. */
    fun followers(): List<Person> = ui.circles.followers().filter { it.value.on }.entries.sortedByDescending { it.value.at }.map { person(it.key) }

    /** The most this rider gets to see of [pubkey]. */
    fun cardOf(pubkey: String): SharedCard? =
        listOf(CardAudience.COACH, CardAudience.MUTUAL, CardAudience.PUBLIC).firstNotNullOfOrNull { cards.cardOf(pubkey, it) }

    /** Rides [pubkey] shared with this rider: with followers, or in a circle they are both in. */
    fun activitiesOf(pubkey: String, public: List<fit.daft.protocol.WorkoutPost>): List<FollowingItem> {
        val shared = (ui.circles.mutualRides() + ui.circles.rides()).filter { it.author == pubkey }
            .distinctBy { it.summary.startMs }.map { FollowingItem.Mutual(it) }
        // The same ride may also be public.
        val open = public.filter { it.pubkey == pubkey }.map { FollowingItem.Public(it, nameOf(pubkey)) }
            .filter { p -> shared.none { it.at / 1000 == p.at / 1000 } }
        return (shared + open).sortedByDescending { it.at }
    }

    /** The medals on someone's profile; null when they could not be read. */
    suspend fun medalsOf(pubkey: String): List<PublicMedal>? = medals[pubkey] ?: try {
        challenges.trophyCaseOf(pubkey).also { if (it.isNotEmpty()) medals[pubkey] = it }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun preview(audience: CardAudience): RiderCard? = cards.preview(audience)

    /** Reads what others share now, and sends what changed. */
    suspend fun sync() {
        try {
            cards.sync()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Tried again with the next round.
        }
    }

    fun setParts(audience: CardAudience, parts: CardParts) = ui.act { cards.setParts(audience, parts) }
    fun setCoach(pubkey: String) = nameOf(pubkey).let { name -> ui.act { cards.setCoach(pubkey, name); ui.say("kmp.sees.coachSet", "name" to name) } }
    fun endCoach() = ui.act("kmp.sees.coachEnded") { cards.endCoach() }
}

/** Read again on every change of the figures, the choices, the circles or follows. */
@Composable
internal fun <T> ProfilesController.reading(vararg keys: Any?, read: ProfilesController.() -> T): T {
    val at by changes.collectAsState()
    val profiles = this
    return ui.reading(at, *keys) { profiles.read() }
}
