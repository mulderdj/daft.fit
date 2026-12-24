package fit.daft.sync.social

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeJson
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.Challenges
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.ProtocolValidation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What a computer asks the phone to sign, once checked. Everything in it is what to do, never a result. */
sealed interface SignAsk {
    /** asking the same again replaces the older request */
    val key: String

    data class Create(val rules: ChallengeRules) : SignAsk { override val key get() = "c:${rules.id}" }
    data class Claim(val coordinate: String, val rideId: String) : SignAsk { override val key get() = "a:$coordinate:$rideId" }
    data class ClaimBlock(val coordinate: String, val rideIds: List<String>) : SignAsk { override val key get() = "b:$coordinate" }
    data class ClaimQuest(val coordinate: String) : SignAsk { override val key get() = "b:$coordinate" }
    data class WitnessRide(val circle: String, val post: String) : SignAsk { override val key get() = "w:$circle:$post" }
    data class PublishStudio(val bundle: StudioBundle) : SignAsk { override val key get() = "s:${bundle.bundleId}" }
    data class Trophies(val awardIds: List<String>) : SignAsk { override val key get() = "t" }
    data class Withdraw(val coordinate: String) : SignAsk { override val key get() = "x:$coordinate" }

    companion object {
        private const val RIDES_MAX = 120

        /** Reads a request with exactly the fields of its type; null for anything else. */
        fun read(d: JsonObject): SignAsk? {
            fun text(k: String) = (d[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun texts(k: String) = (d[k] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull ?: return null }
            fun fields(vararg k: String) = d.keys == setOf("type", *k)
            fun coordinate() = text("coordinate")?.takeIf { Challenges.readCoordinate(it) != null }
            fun isRide(id: String) = id.isNotEmpty() && id.length <= DeviceSync.SYNC_MAX_ID_LENGTH
            return when (text("type")) {
                "challenge" -> if (!fields("rules")) null else ChallengeJson.rulesFromJson(d["rules"])?.let(::Create)
                "claim" -> if (!fields("coordinate", "rideId")) null else coordinate()?.let { c -> text("rideId")?.takeIf(::isRide)?.let { Claim(c, it) } }
                "block-claim" -> if (!fields("coordinate", "rideIds")) null else coordinate()?.let { c ->
                    texts("rideIds")?.takeIf { it.size in 1..RIDES_MAX && it.all(::isRide) }?.let { ClaimBlock(c, it) }
                }
                "quest-claim" -> if (!fields("coordinate", "partAwardIds")) null else coordinate()?.let { c ->
                    texts("partAwardIds")?.takeIf { it.size <= 12 && it.all(ProtocolValidation::isSha256Hex) }?.let { ClaimQuest(c) }
                }
                "witness" -> if (!fields("circle", "post")) null else text("circle")?.takeIf(ProtocolValidation::isHex32)?.let { c ->
                    text("post")?.takeIf(ProtocolValidation::isHex32)?.let { WitnessRide(c, it) }
                }
                "studio-publish" -> if (!fields("bundle")) null else StudioBundle.check(d["bundle"])?.let(::PublishStudio)
                "trophy-case" -> if (!fields("awardIds")) null else texts("awardIds")
                    ?.takeIf { it.size in 1..ChallengesManager.TROPHIES_MAX && it.all(ProtocolValidation::isSha256Hex) }?.let(::Trophies)
                "challenge-withdraw" -> if (!fields("coordinate")) null else coordinate()?.let(::Withdraw)
                else -> null
            }
        }
    }
}

/** A request waiting on the phone. */
@Serializable
data class SignRequest(val id: String, val device: String, val data: JsonObject, val at: Long) {
    val ask: SignAsk? get() = SignAsk.read(data)
}

sealed interface SignOutcome {
    data object Done : SignOutcome
    data class Failed(val reasons: List<String>) : SignOutcome
}

/**
 * What the phone does once the rider says yes to a computer's request. The computer sends only what
 * to do; the phone grades the rides itself, from its own copies, and signs with the rider's key.
 *
 * Ported from `src/daft-backend/sign-requests.js`.
 */
class SignRequests(
    private val challenges: ChallengesManager,
    private val circles: ShareCirclesManager,
    private val witnessing: Witnessing,
    /** a ride with its file, and the rider's numbers of its own day */
    private val loadRide: suspend (id: String) -> ChallengeRide?,
) {
    suspend fun run(ask: SignAsk): SignOutcome {
        when (ask) {
            is SignAsk.Create -> challenges.create(ask.rules)
            is SignAsk.PublishStudio -> publish(ask.bundle)
            is SignAsk.Withdraw -> {
                challenges.withdraw(ask.coordinate)
                retractPosts(circles, ask.coordinate)
            }
            is SignAsk.Trophies -> challenges.publishTrophyCase(ask.awardIds)
            is SignAsk.ClaimBlock -> return claimed(challenges.claimRegraded(ask.coordinate, ask.rideIds.asFlow().mapNotNull { loadRide(it) }))
            is SignAsk.ClaimQuest -> return claimed(challenges.claimRegraded(ask.coordinate))
            is SignAsk.Claim -> {
                val ride = loadRide(ask.rideId) ?: throw ShareException("This phone does not have that ride")
                return claimed(challenges.claimRegraded(ask.coordinate, flowOf(ride)))
            }
            is SignAsk.WitnessRide -> {
                val post = circles.rides().firstOrNull { it.circle == ask.circle && it.post == ask.post } ?: throw ShareException("That ride is no longer in the circle")
                witnessing.verify(post)
            }
        }
        return SignOutcome.Done
    }

    private fun claimed(r: ClaimResult): SignOutcome = when (r) {
        is ClaimResult.Passed -> SignOutcome.Done
        is ClaimResult.Failed -> SignOutcome.Failed(r.reasons)
    }

    private suspend fun publish(b: StudioBundle) {
        val made = b.definitions.map { i -> challenges.createV2(i.copy(blob = null), i.blob?.let { b.assets[it.sha256]?.decodeToString() }) }
        postTo(circles, challenges, made.last(), b.circles, b.noteText, b.main.blob?.let { b.assets[it.sha256] })
    }

    companion object {
        /** A quest's stages kept on this device, so who joins the quest from a circle gets them too. */
        fun questChildren(challenges: ChallengesManager, c: Challenge): List<NostrEvent> =
            (c.spec?.block as? BlockSpec.Quest)?.parts?.mapNotNull { challenges.definition(it)?.event }.orEmpty()

        /** Posts a challenge in [to], with its file and a quest's stages. */
        suspend fun postTo(circles: ShareCirclesManager, challenges: ChallengesManager, c: Challenge, to: List<String>, note: String, asset: ByteArray?, mentions: List<String> = emptyList()) {
            val children = questChildren(challenges, c)
            for (circle in to) circles.post(circle, note, mentions = mentions, challenge = c.event, challengeAsset = asset, challengeChildren = children)
        }

        /** The rider's own circle posts of a challenge, taken back. */
        suspend fun retractPosts(circles: ShareCirclesManager, coordinate: String): Int {
            val mine = circles.notes().filter { n -> circles.isMine(n) && n.challenge?.let { Challenges.parseChallenge(it)?.coordinate } == coordinate }
            for (n in mine) try {
                circles.takeBack(n)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // the next one still goes
            }
            return mine.size
        }
    }
}
