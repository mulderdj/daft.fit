package fit.daft.sync.social

import fit.daft.protocol.Award
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeBlobRef
import fit.daft.protocol.ChallengeEmblem
import fit.daft.protocol.ChallengeJson
import fit.daft.protocol.ChallengePointer
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.ChallengeV2Input
import fit.daft.protocol.Challenges
import fit.daft.protocol.ClubCardFields
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.Invite
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.Proof
import fit.daft.protocol.ProtocolKinds
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.Witness
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.grading.ChallengeGrader
import fit.daft.protocol.grading.GradeAssetsV2
import fit.daft.protocol.grading.GradeQuestPart
import fit.daft.protocol.grading.Graded
import fit.daft.protocol.grading.GradedV2
import fit.daft.protocol.grading.NextMedalTarget
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.relay.SharingController
import fit.daft.training.model.SimpleWorkout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A medal earned on this device, published or not. */
@Serializable
data class EarnedCompletion(
    val coordinate: String,
    val medal: String,
    val proofJson: String,
    /** the proof as an object, as the web app keeps it next to its text */
    val proof: JsonObject? = null,
    val rideIds: List<String> = emptyList(),
    val earnedAt: Long = 0L,
    /** the version of the challenge it was earned under */
    val definitionId: String? = null,
    val publishedEventId: String? = null,
    val supersededEventId: String? = null,
    val upgradedFrom: String? = null,
)

/** One of the rider's own tries at a one-ride challenge. */
@Serializable
data class ChallengeEffort(val rideId: String, val start: Long, val value: Double, val day: String? = null)

@Serializable
internal data class ChallengesState(
    val definitions: List<NostrEvent> = emptyList(),
    val awards: List<NostrEvent> = emptyList(),
    /** award id to ride id */
    val rides: Map<String, String> = emptyMap(),
    /** coordinate to when the rider joined (ms) */
    val joined: Map<String, Long> = emptyMap(),
    val earned: Map<String, EarnedCompletion> = emptyMap(),
    val trophyPick: List<String> = emptyList(),
    val withdrawn: List<String> = emptyList(),
    /** when an edited version replaced an earlier one (unix s) */
    val revised: Map<String, Long> = emptyMap(),
    val efforts: Map<String, List<ChallengeEffort>> = emptyMap(),
)

data class JoinedChallenge(val challenge: Challenge, val joinedAt: Long)

/** [otherSport]: activities that pass a segment, but in another sport than the challenge counts. */
data class ChallengeProgressNow(val value: Double?, val medal: String?, val next: NextMedalTarget?, val otherSport: Int = 0)

data class EarnedMedal(
    val completion: EarnedCompletion,
    val challenge: Challenge?,
    val award: KeptAward?,
    /** earned before the organiser changed the rules */
    val earlierRules: Boolean,
)

data class KeptAward(
    val award: Award,
    val trust: ClubTrust,
    val challenge: Challenge?,
    val earlierRules: Boolean,
    val rideId: String?,
)

/** A challenge a ride completes: this ride's medal beside the rider's best. */
data class CompletedChallenge(
    val challenge: Challenge,
    val medal: String,
    val proof: Proof?,
    /** the lower medal this ride improved on */
    val upgradedFrom: String?,
    /** the rider's best, when it is higher than this ride's */
    val best: String?,
    val claimed: Boolean,
)

data class QuestStage(val coordinate: String, val challenge: Challenge?, val medal: String?)
data class QuestProgress(val quest: Challenge, val parts: List<QuestStage>, val next: List<QuestStage>, val medal: String?)

data class ChallengeEfforts(
    val kind: String,
    val metric: String?,
    val lowerIsBetter: Boolean,
    val list: List<ChallengeEffort>,
    val best: ChallengeEffort?,
)

data class ChallengeStanding(val athlete: String, val medal: String?, val value: Double?, val at: String, val witnesses: Int)

class AutoGraded(val newlyEarned: List<EarnedCompletion>, val progress: Map<String, ChallengeProgressNow>)

sealed interface ClaimResult {
    data class Passed(val award: Award) : ClaimResult
    data class Failed(val reasons: List<String>) : ClaimResult
}

/** What accepting an invite did. */
sealed interface AcceptedInvite {
    data class Joined(val challenge: Challenge) : AcceptedInvite
    data class Club(val name: String, val challenges: List<Challenge>) : AcceptedInvite
}

/** A draft challenge tried on the rider's own rides. */
sealed interface DryRun {
    data class Quest(val medal: String?, val done: Int, val of: Int) : DryRun
    data class Totals(val totalChecked: Int, val medal: String?, val value: Double?, val next: NextMedalTarget?, val sessions: Int) : DryRun
    data class PerRide(val totalChecked: Int, val hits: List<Hit>, val medalCounts: Map<String, Int>) : DryRun
    data class Hit(val rideId: String, val name: String, val day: String, val medal: String, val value: Double?)
}

/** Files challenges point at (a segment's line, a long workout's steps), by their hash. */
interface ChallengeAssetStore {
    suspend fun get(sha256: String): String?
    suspend fun put(sha256: String, text: String)
}

/** A medal on someone's public profile; [challenge] when its definition could be read. */
data class PublicMedal(val awardId: String, val medal: String, val challenge: Challenge?, val day: String)

/**
 * The rider's challenges: the signed definitions they keep, which they joined, the medals earned
 * from their own rides, and the awards they published. Grading never signs or publishes; that only
 * happens when the rider asks.
 *
 * Ported from `src/daft-backend/challenges.js`; the vault key and shape are the same.
 */
class ChallengesManager(
    storage: VaultKeyValue,
    private val sharing: SharingController,
    private val clubs: ClubsManager,
    private val getPubkey: () -> String,
    private val getKnownPeers: () -> Set<String> = { emptySet() },
    private val assets: ChallengeAssetStore? = null,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
) {
    private class Snapshot(val state: ChallengesState, val definitions: List<Challenge>, val awards: List<Award>) {
        val byCoordinate = definitions.associateBy { it.coordinate }
    }

    private val cell = RiderCell(storage, STORE_KEY, ChallengesState.serializer(), ChallengesState())
    private val gate = Mutex()
    private val _changes = MutableStateFlow(0)
    /** Goes up on every change, for the screens. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    // Checking a signature is slow: each event is checked once.
    private val checkedChallenges = MutableStateFlow<Map<String, Pair<NostrEvent, Challenge>>>(emptyMap())
    private val checkedAwards = MutableStateFlow<Map<String, Pair<NostrEvent, Award>>>(emptyMap())
    private val snapshot = MutableStateFlow<Snapshot?>(null)
    private val memoryAssets = MutableStateFlow<Map<String, String>>(emptyMap())

    private fun nowS() = nowMs() / 1000L

    private fun <T : Any> checked(cache: MutableStateFlow<Map<String, Pair<NostrEvent, T>>>, e: NostrEvent, parse: (NostrEvent) -> T?): T? {
        val key = "${e.id}:${e.sig}"
        cache.value[key]?.let { (seen, parsed) -> if (seen == e) return parsed }
        val parsed = parse(e) ?: return null
        cache.update { (if (it.size >= MAX_CHECKED) it.entries.drop(it.size / 2).associate { x -> x.toPair() } else it) + (key to (e to parsed)) }
        return parsed
    }

    /** A challenge from its signed event, or null when it isn't one. */
    fun parse(e: NostrEvent): Challenge? = checked(checkedChallenges, e, Challenges::parseChallenge)
    private fun parseAward(e: NostrEvent): Award? = checked(checkedAwards, e, Challenges::parseAward)

    private fun now(): Snapshot {
        val state = cell.get()
        snapshot.value?.let { if (it.state === state) return it }
        return Snapshot(state, state.definitions.mapNotNull(::parse), state.awards.mapNotNull(::parseAward)).also { snapshot.value = it }
    }

    private suspend fun change(block: (ChallengesState) -> ChallengesState): ChallengesState = gate.withLock {
        val before = cell.get()
        val after = block(before)
        if (after != before) {
            cell.set(after)
            _changes.update { it + 1 }
        }
        after
    }

    // --- files -----------------------------------------------------------------------------------

    /** Keeps a file a challenge points at; returns its hash. */
    suspend fun putAsset(text: String): String {
        DeviceSync.assertNoSecrets(text)
        val hash = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(text.encodeToByteArray()))
        memoryAssets.update { it + (hash to text) }
        assets?.put(hash, text)
        return hash
    }

    suspend fun getAsset(sha256: String): String? =
        memoryAssets.value[sha256] ?: assets?.get(sha256)?.also { t -> memoryAssets.update { it + (sha256 to t) } }

    /**
     * What a one-ride challenge needs besides its definition: a segment's line or a workout's steps.
     * Null when its file isn't on this device.
     */
    suspend fun assetsOf(c: Challenge): GradeAssetsV2? = when (val b = c.spec?.block) {
        is BlockSpec.Segment -> (b.polyline ?: c.blob?.takeIf { it.kind == "segment" }?.let { getAsset(it.sha256) })?.let { GradeAssetsV2(segmentPolyline = it) }
        is BlockSpec.Workout -> if (!b.steps.isNullOrEmpty()) {
            GradeAssetsV2()
        } else {
            c.blob?.takeIf { it.kind == "workout" }?.let { getAsset(it.sha256) }?.let(ChallengeJson::stepsFromJson)
                ?.takeIf { Challenges.workoutStepsSha256(it) == b.workoutSha256 }?.let { GradeAssetsV2(workoutSteps = it) }
        }
        else -> GradeAssetsV2()
    }

    // --- definitions and joining -----------------------------------------------------------------

    fun definitions(): List<Challenge> = now().definitions
    fun definition(coordinate: String): Challenge? = now().byCoordinate[coordinate]
    fun joinedAt(coordinate: String): Long? = cell.get().joined[coordinate]
    fun isJoined(coordinate: String): Boolean = joinedAt(coordinate) != null
    fun isWithdrawn(coordinate: String): Boolean = coordinate in cell.get().withdrawn
    fun joinedChallenges(): List<JoinedChallenge> = now().let { s -> s.definitions.mapNotNull { c -> s.state.joined[c.coordinate]?.let { JoinedChallenge(c, it) } } }

    /** Keeps a signed definition (from a QR code, a club, a circle, a server): the newest version wins. */
    suspend fun keepDefinition(event: NostrEvent, join: Boolean = false, joinedAt: Long? = null): Challenge {
        val c = parse(event) ?: throw ShareException("Not a valid challenge")
        var chosen = c
        change { s ->
            if (c.coordinate in s.withdrawn) throw ShareException("This challenge was withdrawn")
            val old = s.definitions.firstNotNullOfOrNull { e -> parse(e)?.takeIf { it.coordinate == c.coordinate } }
            var next = s
            if (old != null && old.event.createdAt >= c.event.createdAt) {
                chosen = old
            } else {
                next = s.copy(definitions = s.definitions.filter { parse(it)?.coordinate != c.coordinate } + event)
                if (next.definitions.size > MAX_DEFINITIONS) throw ShareException("Too many challenges")
                if (old != null) {
                    // An edit: medals earned before it were earned under the earlier rules, and tries at
                    // an earlier segment or workout don't compare with the new one.
                    next = next.copy(
                        revised = next.revised + (c.coordinate to c.event.createdAt),
                        efforts = if (old.spec != c.spec || old.blob != c.blob) next.efforts - c.coordinate else next.efforts,
                    )
                }
            }
            val joined = next.joined.toMutableMap()
            if (join && chosen.coordinate !in joined) joined[chosen.coordinate] = joinedAt ?: nowMs()
            // A joined quest's stages are graded too: join those kept here.
            val quest = chosen.spec?.block as? BlockSpec.Quest
            val since = joined[chosen.coordinate]
            if (quest != null && since != null) {
                val kept = next.definitions.mapNotNull { parse(it)?.coordinate }.toSet()
                for (part in quest.parts) if (part in kept && part !in joined) joined[part] = since
            }
            // A stage that arrives after its quest was joined; one the rider left stays left.
            if (old == null && chosen.coordinate !in joined) {
                next.definitions.firstNotNullOfOrNull { e ->
                    val q = parse(e)
                    joined[q?.coordinate]?.takeIf { (q?.spec?.block as? BlockSpec.Quest)?.parts?.contains(chosen.coordinate) == true }
                }?.let { joined[chosen.coordinate] = it }
            }
            next.copy(joined = joined)
        }
        return chosen
    }

    suspend fun join(coordinate: String, at: Long = nowMs()) {
        if (definition(coordinate) == null) throw ShareException("Unknown challenge")
        change { s -> if (coordinate in s.joined) s else s.copy(joined = s.joined + (coordinate to at)) }
    }

    /** Leaves a challenge; its medals and awards stay. */
    suspend fun leave(coordinate: String) {
        change { it.copy(joined = it.joined - coordinate) }
    }

    /** Takes a challenge off this device; medals already earned stay. */
    suspend fun forget(coordinate: String, withdrawn: Boolean = false) {
        change { s ->
            s.copy(
                definitions = s.definitions.filter { parse(it)?.coordinate != coordinate },
                joined = s.joined - coordinate,
                efforts = s.efforts - coordinate,
                withdrawn = if (withdrawn) (s.withdrawn - coordinate + coordinate).takeLast(MAX_DEFINITIONS) else s.withdrawn,
            )
        }
    }

    // --- making and withdrawing ------------------------------------------------------------------

    private suspend fun publish(t: NostrEventTemplate): NostrEvent {
        DeviceSync.assertNoSecrets(t.content)
        t.tags.forEach { tag -> tag.forEach { DeviceSync.assertNoSecrets(it) } }
        return sharing.publish(t).event
    }

    private suspend fun publishDeletion(tags: List<List<String>>, createdAt: Long = nowS(), content: String = "") =
        publish(NostrEventTemplate(ProtocolKinds.DELETION_EVENT_KIND, createdAt, tags, content))

    /** Makes and publishes a classic challenge. */
    suspend fun create(rules: ChallengeRules): Challenge = keepDefinition(publish(Challenges.buildChallengeTemplate(rules, nowS())), join = true)

    /** Makes (or, under an id used before, edits) and publishes a Studio challenge, with its file when it has one. */
    suspend fun createV2(input: ChallengeV2Input, asset: String? = null): Challenge {
        val blob = asset?.let { ChallengeBlobRef(putAsset(it), if (input.spec.block is BlockSpec.Segment) "segment" else "workout") }
        val old = definition("${Challenges.CHALLENGE_KIND}:${getPubkey()}:${Challenges.CHALLENGE_D_PREFIX}${input.id}")
        // an edit within the same second still replaces the version before
        val at = maxOf(nowS(), (old?.event?.createdAt ?: -1L) + 1)
        return keepDefinition(publish(Challenges.buildChallengeV2Template(input.copy(blob = blob ?: input.blob), at)), join = true)
    }

    /** The organiser withdraws their own challenge, for good. Members keep the medals they earned. */
    suspend fun withdraw(coordinate: String) {
        val c = definition(coordinate) ?: throw ShareException("Unknown challenge")
        if (c.issuer != getPubkey()) throw ShareException("Only the organiser can withdraw a challenge")
        publishDeletion(
            listOf(listOf("e", c.event.id), listOf("a", coordinate), listOf("k", c.event.kind.toString())),
            content = "Withdrawn by the organiser",
        )
        forget(coordinate, withdrawn = true)
    }

    // --- grading ---------------------------------------------------------------------------------

    private class Hit(val medal: String, val proof: Proof, val rideIds: List<String>)
    private class GradedChallenge(val hits: List<Hit>, val perRide: Boolean, val progress: ChallengeProgressNow, val reasons: List<String>)

    /** Keeps a medal earned here, or a higher one than before. Never publishes. */
    private suspend fun recordEarned(coordinate: String, hit: Hit): EarnedCompletion? {
        var made: EarnedCompletion? = null
        val proofJson = Challenges.canonicalProof(hit.proof)
        change { s ->
            val prev = s.earned[coordinate]
            if (prev != null && ChallengeGrader.medalRankOf(hit.medal) <= ChallengeGrader.medalRankOf(prev.medal)) return@change s
            val next = EarnedCompletion(
                coordinate = coordinate,
                medal = hit.medal,
                proofJson = proofJson,
                proof = socialJson.parseToJsonElement(proofJson) as JsonObject,
                rideIds = hit.rideIds.distinct(),
                earnedAt = nowMs(),
                definitionId = definition(coordinate)?.event?.id,
                supersededEventId = prev?.publishedEventId ?: prev?.supersededEventId,
                upgradedFrom = prev?.medal,
            )
            made = next
            s.copy(earned = s.earned + (coordinate to next))
        }
        return made
    }

    /** One challenge graded over some rides, given one by one. */
    private inner class Grading(val c: Challenge, val joinedAt: Long?, private val files: GradeAssetsV2) {
        private val spec = c.spec
        private val rules = c.rules
        private val totals = spec?.takeIf { it.block is BlockSpec.Totals }?.let { ChallengeGraderAdapters.Totals(rules.sport, it, joinedAt) }
        private val lower = spec?.let(::lowerIsBetter) == true
        private val hits = ArrayList<Hit>()
        private val reasons = LinkedHashSet<String>()
        private val sessions = ArrayList<Pair<String, Graded>>()
        private val found = ArrayList<ChallengeEffort>()
        private var best: Double? = null
        private var otherSport = 0

        fun add(e: ChallengeRide) {
            if (totals != null) return totals.add(e)
            if (spec == null) {
                if (joinedAt != null && e.startMs < joinedAt) return
                val g = ChallengeGraderAdapters.gradeV1(e, rules)
                when {
                    rules.minSessions != null -> sessions += e.rideId to g
                    g.pass -> hits += Hit(rules.tier, g.proof, listOf(e.rideId))
                    else -> reasons += g.reasons
                }
                return
            }
            val g = ChallengeGraderAdapters.gradeV2(e, rules.sport, spec, joinedAt, files)
            val v = g.value
            if (v != null && v.isFinite() && "sport" in g.reasons) {
                if (spec.block is BlockSpec.Segment) otherSport++
            } else if (v != null && v.isFinite()) {
                if (best.let { it == null || (if (lower) v < it else v > it) }) best = v
                // a try of the rider's own, also before joining or outside the dates
                if ("env" !in g.reasons) found += ChallengeEffort(e.rideId, e.startMs, v, e.summary?.day)
            }
            if (g.pass && g.medal != null && g.proof != null) hits += Hit(g.medal!!, g.proof!!, listOf(e.rideId)) else reasons += g.reasons
        }

        suspend fun finish(): GradedChallenge {
            if (totals != null) {
                val g = totals.grade()
                if (g.pass && g.medal != null && g.proof != null) hits += Hit(g.medal!!, g.proof!!, g.rideIds) else reasons += g.reasons
                return GradedChallenge(hits, false, ChallengeProgressNow(g.value, g.medal, g.next), reasons.toList())
            }
            if (spec != null) {
                if (found.isNotEmpty()) logEfforts(c.coordinate, found)
                return GradedChallenge(hits, true, ChallengeProgressNow(best, null, null, otherSport), reasons.toList())
            }
            val need = rules.minSessions ?: return GradedChallenge(hits, false, ChallengeProgressNow(null, rules.tier.takeIf { hits.isNotEmpty() }, null), reasons.toList())
            val b = ChallengeGrader.gradeBlock(rules, sessions.map { it.second })
            if (b.pass && b.proof != null) hits += Hit(rules.tier, b.proof!!, sessions.filter { it.second.pass }.map { it.first }) else reasons += "sessions"
            val next = if (b.pass) null else NextMedalTarget(rules.tier, need.toDouble())
            return GradedChallenge(hits, false, ChallengeProgressNow(b.sessions.toDouble(), rules.tier.takeIf { b.pass }, next), reasons.toList())
        }
    }

    /** Null when a file it needs is missing, and for a quest: that is graded from its stages. */
    private suspend fun gradingOf(c: Challenge, joinedAt: Long?): Grading? =
        if (c.spec?.block is BlockSpec.Quest) null else assetsOf(c)?.let { Grading(c, joinedAt, it) }

    private fun gradeQuest(c: Challenge): GradedV2 {
        val earned = cell.get().earned
        val parts = (c.spec!!.block as BlockSpec.Quest).parts.map { p ->
            GradeQuestPart(p, earned[p]?.medal, earned[p]?.proofJson?.let(Challenges::parseProof))
        }
        return ChallengeGrader.gradeQuestV2(c.spec!!, parts)
    }

    private fun questHit(c: Challenge, g: GradedV2): Hit {
        val earned = cell.get().earned
        return Hit(g.medal!!, g.proof!!, (c.spec!!.block as BlockSpec.Quest).parts.flatMap { earned[it]?.rideIds.orEmpty() })
    }

    /** Grades every joined challenge against the rider's rides. Never signs or publishes. */
    suspend fun autoGrade(rides: Flow<ChallengeRide>): AutoGraded {
        val joined = joinedChallenges()
        val new = ArrayList<EarnedCompletion>()
        val progress = LinkedHashMap<String, ChallengeProgressNow>()
        if (joined.isEmpty()) return AutoGraded(new, progress)
        val (quests, others) = joined.partition { it.challenge.spec?.block is BlockSpec.Quest }
        val gradings = others.mapNotNull { (c, since) -> quietly { gradingOf(c, since) } }.toMutableList()
        var any = false
        rides.collect { ride ->
            any = true
            // one challenge that can't be graded never stops the others
            gradings.retainAll { g -> runCatching { g.add(ride) }.isSuccess }
        }
        if (!any) return AutoGraded(new, progress)
        for (grading in gradings) {
            val c = grading.c
            val g = quietly { grading.finish() } ?: continue
            for (h in g.hits) recordEarned(c.coordinate, h)?.let { new += it }
            val medal = cell.get().earned[c.coordinate]?.medal
            progress[c.coordinate] = if (g.perRide) {
                ChallengeProgressNow(g.progress.value, medal, medalsOf(c.spec!!.block)?.let { ChallengeGrader.nextMedalTargetOf(it, medal) }, g.progress.otherSport)
            } else {
                g.progress
            }
        }
        // quests last: they roll up the medals just earned on their stages
        for ((c, _) in quests) {
            val g = quietly { gradeQuest(c) } ?: continue
            progress[c.coordinate] = ChallengeProgressNow(g.value, g.medal, null)
            if (g.pass) recordEarned(c.coordinate, questHit(c, g))?.let { new += it }
        }
        return AutoGraded(new, progress)
    }

    private suspend fun <T> quietly(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * Once the rider said yes: grades the challenge again from this device's own rides (a quest from
     * its own medals), keeps the best result, signs and publishes it. Nothing is signed when it fails.
     */
    suspend fun claimRegraded(coordinate: String, rides: Flow<ChallengeRide> = emptyFlow()): ClaimResult {
        val c = definition(coordinate) ?: throw ShareException("This phone does not have that challenge yet")
        if (c.spec?.block is BlockSpec.Quest) {
            val g = gradeQuest(c)
            if (!g.pass) return ClaimResult.Failed(g.reasons)
            recordEarned(coordinate, questHit(c, g))
            return ClaimResult.Passed(publishAward(coordinate))
        }
        // a classic one-ride challenge counts whenever it was ridden, as when it is claimed by hand
        val oneRide = c.spec == null && c.rules.minSessions == null
        val grading = gradingOf(c, if (oneRide) null else joinedAt(coordinate)) ?: return ClaimResult.Failed(listOf("file"))
        rides.collect(grading::add)
        val g = grading.finish()
        if (g.hits.isEmpty()) return ClaimResult.Failed(g.reasons)
        recordEarned(coordinate, g.hits.maxBy { ChallengeGrader.medalRankOf(it.medal) })
        return ClaimResult.Passed(publishAward(coordinate))
    }

    /**
     * The challenges a ride completes, graded here; medals of joined ones are kept, never published.
     * A challenge over more rides counts when this ride (any of [ids]) is one of those it was earned with.
     */
    suspend fun completedBy(ride: ChallengeRide, ids: Set<String> = setOf(ride.rideId)): List<CompletedChallenge> {
        val claimedHere = awards(getPubkey()).filter { it.rideId in ids }.map { it.award.coordinate }.toSet()
        fun completed(c: Challenge, medal: String, proof: Proof?): CompletedChallenge {
            val e = earnedFor(c.coordinate)
            return CompletedChallenge(
                c, medal, proof,
                upgradedFrom = e?.upgradedFrom?.takeIf { e.medal == medal && it != medal && e.rideIds.any(ids::contains) },
                best = e?.medal?.takeIf { ChallengeGrader.medalRankOf(it) > ChallengeGrader.medalRankOf(medal) },
                claimed = e?.publishedEventId != null || c.coordinate in claimedHere,
            )
        }
        return definitions().mapNotNull { c ->
            val spec = c.spec
            if (spec?.block is BlockSpec.Totals || spec?.block is BlockSpec.Quest || c.rules.minSessions != null) {
                return@mapNotNull earnedFor(c.coordinate)?.takeIf { it.rideIds.any(ids::contains) }?.let { completed(c, it.medal, Challenges.parseProof(it.proofJson)) }
            }
            quietly {
                val grading = gradingOf(c, if (spec == null) null else joinedAt(c.coordinate)) ?: return@quietly null
                grading.add(ride)
                val hit = grading.finish().hits.firstOrNull() ?: return@quietly null
                if (isJoined(c.coordinate)) recordEarned(c.coordinate, hit)
                completed(c, hit.medal, hit.proof)
            }
        }
    }

    // --- the rider's own tries -------------------------------------------------------------------

    private suspend fun logEfforts(coordinate: String, found: List<ChallengeEffort>) {
        change { s ->
            val log = s.efforts[coordinate].orEmpty().associateBy { it.rideId } + found.associateBy { it.rideId }
            s.copy(efforts = s.efforts + (coordinate to log.values.sortedByDescending { it.start }.take(MAX_EFFORTS)))
        }
    }

    /** The rider's own tries at a one-ride challenge, newest first. Null for other kinds. */
    fun efforts(coordinate: String): ChallengeEfforts? {
        val spec = definition(coordinate)?.spec ?: return null
        val b = spec.block
        if (b is BlockSpec.Totals || b is BlockSpec.Quest) return null
        val lower = lowerIsBetter(spec)
        val list = cell.get().efforts[coordinate].orEmpty()
        return ChallengeEfforts(
            b.kind, (b as? BlockSpec.BestEffort)?.metric, lower, list,
            if (lower) list.minByOrNull { it.value } else list.maxByOrNull { it.value },
        )
    }

    /** Fills a one-ride challenge's log from earlier rides, joined or not. Null when it can't be graded here. */
    suspend fun scanEfforts(coordinate: String, rides: Flow<ChallengeRide>): Int? {
        val c = definition(coordinate) ?: return null
        val grading = efforts(coordinate)?.let { gradingOf(c, null) } ?: return null
        val ids = HashSet<String>()
        rides.collect {
            ids += it.rideId
            grading.add(it)
        }
        grading.finish()
        return cell.get().efforts[coordinate].orEmpty().count { it.rideId in ids }
    }

    // --- medals and awards -----------------------------------------------------------------------

    private fun earlierRules(s: Snapshot, coordinate: String, definitionId: String?, atS: Long): Boolean {
        val current = s.byCoordinate[coordinate] ?: return false
        if (definitionId != null) return definitionId != current.event.id
        return s.state.revised[coordinate]?.let { atS < it } == true
    }

    /** Awards with how they count right now. */
    fun awards(athlete: String? = null): List<KeptAward> {
        val s = now()
        val peers = getKnownPeers()
        return s.awards.filter { athlete == null || it.athlete == athlete }.map { a ->
            KeptAward(a, clubs.trustOf(a, peers), s.byCoordinate[a.coordinate], earlierRules(s, a.coordinate, null, a.createdAt), s.state.rides[a.id])
        }
    }

    fun earned(): List<EarnedMedal> {
        val s = now()
        val published = awards(getPubkey()).associateBy { it.award.id }
        return s.state.earned.values.map { e ->
            EarnedMedal(e, s.byCoordinate[e.coordinate], e.publishedEventId?.let(published::get), earlierRules(s, e.coordinate, e.definitionId, e.earnedAt / 1000L))
        }
    }

    fun earnedFor(coordinate: String): EarnedCompletion? = cell.get().earned[coordinate]

    /** The rider's joined quests with each stage, and which may be ridden next. */
    fun questStages(): List<QuestProgress> {
        val s = now()
        return joinedChallenges().mapNotNull { (c, _) ->
            val block = c.spec?.block as? BlockSpec.Quest ?: return@mapNotNull null
            val parts = block.parts.map { QuestStage(it, s.byCoordinate[it], s.state.earned[it]?.medal) }
            val open = parts.filter { it.medal == null }
            QuestProgress(c, parts, if (block.mode == "ordered") open.take(1) else open, s.state.earned[c.coordinate]?.medal)
        }
    }

    private suspend fun keepAward(event: NostrEvent): Award {
        val a = parseAward(event) ?: throw ShareException("Not a valid award")
        change { s -> if (s.awards.any { it.id == event.id }) s else s.copy(awards = (s.awards + event).takeLast(MAX_AWARDS)) }
        return a
    }

    /** Signs and publishes a medal earned here, in place of a lower one published before. */
    suspend fun publishAward(coordinate: String): Award {
        val item = earnedFor(coordinate) ?: throw ShareException("No earned completion to publish")
        item.publishedEventId?.let { id -> now().awards.firstOrNull { it.id == id }?.let { return it } }
        val old = item.supersededEventId
        val oldAt = old?.let { id -> now().awards.firstOrNull { it.id == id }?.createdAt }
        val at = maxOf(nowS(), (oldAt ?: -1L) + 1)
        val proof = Challenges.parseProof(item.proofJson) ?: throw ShareException("No earned completion to publish")
        val award = keepAward(publish(Challenges.buildAwardTemplate(getPubkey(), coordinate, proof, createdAt = at)))
        change { s ->
            val rides = (if (old != null) s.rides - old else s.rides).let { r -> item.rideIds.lastOrNull()?.let { r + (award.id to it) } ?: r }
            s.copy(
                awards = if (old != null) s.awards.filter { it.id != old } else s.awards,
                rides = rides,
                earned = s.earned[coordinate]?.let { s.earned + (coordinate to it.copy(publishedEventId = award.id, supersededEventId = null)) } ?: s.earned,
            )
        }
        if (old != null) quietly { publishDeletion(listOf(listOf("e", old), listOf("k", Challenges.AWARD_KIND.toString())), at) }
        return award
    }

    /** A circle partner witnessed one of the rider's awards: it is published again with their mark. */
    suspend fun takeWitness(mark: WitnessMark): Award? {
        val me = getPubkey()
        val mine = now().awards.filter { it.athlete == me && it.coordinate == mark.coordinate && it.proofJson == mark.proof }.maxByOrNull { it.createdAt }
        val w = Witness(mark.from, mark.sig)
        if (mine == null || !Challenges.verifyWitness(w, me, mark.coordinate, mark.proof)) return null
        if (mine.witnesses.any { it.pubkey == mark.from }) return mine
        val next = keepAward(
            publish(Challenges.buildAwardTemplate(me, mark.coordinate, mine.proof, mine.witnesses + w, maxOf(nowS(), mine.createdAt + 1))),
        )
        change { s ->
            s.copy(
                awards = s.awards.filter { it.id != mine.id },
                rides = s.rides[mine.id]?.let { s.rides - mine.id + (next.id to it) } ?: s.rides,
                trophyPick = s.trophyPick.map { if (it == mine.id) next.id else it },
                earned = s.earned[mark.coordinate]?.takeIf { it.publishedEventId == mine.id }
                    ?.let { s.earned + (mark.coordinate to it.copy(publishedEventId = next.id)) } ?: s.earned,
            )
        }
        publishDeletion(listOf(listOf("e", mine.id), listOf("k", Challenges.AWARD_KIND.toString())))
        return next
    }

    fun trophySelection(): List<String> = cell.get().trophyPick
    suspend fun setTrophySelection(ids: List<String>) {
        change { it.copy(trophyPick = ids.distinct().take(TROPHIES_MAX)) }
    }

    /** Publishes the Trophy Case: only awards from clubs the rider follows go in. */
    suspend fun publishTrophyCase(awardIds: List<String>) {
        val mine = awards(getPubkey()).filter { it.award.id in awardIds }
        if (mine.any { it.trust != ClubTrust.CURATED }) throw ShareException("Only club challenges go in the Trophy Case")
        setTrophySelection(awardIds)
        publish(Challenges.buildTrophyCaseTemplate(mine.map { it.award }, nowS()))
    }

    /** The medals a rider put on their profile (public), newest first. */
    suspend fun trophyCaseOf(pubkey: String): List<PublicMedal> {
        if (!ProtocolValidation.isPubkeyHex(pubkey)) return emptyList()
        val case = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(Challenges.PROFILE_BADGES_KIND) })
                put("authors", buildJsonArray { add(pubkey) })
            },
        ).filter { it.pubkey == pubkey && it.kind == Challenges.PROFILE_BADGES_KIND && Nip01.verifySignedEvent(it) != null }.maxByOrNull { it.createdAt }
        val ids = case?.tags.orEmpty().filter { it.size >= 2 && it[0] == "e" }.map { it[1] }.filter { ProtocolValidation.isSha256Hex(it) }.distinct().take(TROPHIES_MAX)
        if (ids.isEmpty()) return emptyList()
        val awards = sharing.query(
            buildJsonObject {
                put("ids", buildJsonArray { ids.forEach { add(it) } })
                put("kinds", buildJsonArray { add(Challenges.AWARD_KIND) })
            },
        ).filter { it.id in ids }.mapNotNull(::parseAward).filter { it.athlete == pubkey }.distinctBy { it.id }
        return awards.sortedByDescending { it.proof.completedAt }.map { a ->
            val c = definition(a.coordinate) ?: Challenges.readCoordinate(a.coordinate)?.let { (issuer, d) ->
                fetch(issuer, d).mapNotNull(::parse).filter { it.coordinate == a.coordinate }.maxByOrNull { it.event.createdAt }
            }
            PublicMedal(a.id, a.proof.medal ?: c?.rules?.tier ?: "bronze", c, a.proof.completedAt.take(10))
        }
    }

    // --- the paired phone and computer -----------------------------------------------------------

    /** What a paired computer may read: signed public events, and when the rider joined. */
    fun replicaRecords(): List<Pair<String, JsonObject>> {
        val s = now()
        fun json(e: NostrEvent) = socialJson.encodeToJsonElement(NostrEvent.serializer(), e)
        return s.definitions.map { c -> "d:${c.coordinate}" to JsonObject(mapOf("event" to json(c.event), "joinedAt" to JsonPrimitive(s.state.joined[c.coordinate]))) } +
            s.awards.map { a -> "a:${a.id}" to JsonObject(mapOf("event" to json(a.event), "rideId" to JsonPrimitive(s.state.rides[a.id]))) }
    }

    /** Takes the phone's copy on a computer, each event checked by its signature. Never signs. */
    suspend fun adoptReplica(records: List<Pair<String, JsonObject>>): Int {
        var added = 0
        for ((id, data) in records) quietly {
            val event = socialJson.decodeFromJsonElement(NostrEvent.serializer(), data.getValue("event"))
            if (id.startsWith("d:")) {
                val before = definition(id.drop(2))
                val since = (data["joinedAt"] as? JsonPrimitive)?.longOrNull
                val c = keepDefinition(event, join = since != null, joinedAt = since)
                if (before?.event?.id != c.event.id) added++
            } else if (id.startsWith("a:") && cell.get().awards.none { it.id == event.id }) {
                val a = keepAward(event)
                change { s ->
                    // the phone published a medal earned here too: it no longer waits
                    val mine = s.earned[a.coordinate]?.takeIf { a.athlete == getPubkey() && it.publishedEventId == null && it.proofJson == a.proofJson }
                    s.copy(
                        rides = (data["rideId"] as? JsonPrimitive)?.contentOrNull?.let { s.rides + (a.id to it) } ?: s.rides,
                        earned = mine?.let { s.earned + (a.coordinate to it.copy(publishedEventId = a.id, supersededEventId = null)) } ?: s.earned,
                    )
                }
                added++
            }
        }
        return added
    }

    // --- servers and invites ---------------------------------------------------------------------

    private suspend fun fetch(issuer: String, d: String? = null): List<NostrEvent> = sharing.query(
        buildJsonObject {
            put("kinds", buildJsonArray { add(Challenges.CHALLENGE_KIND) })
            put("authors", buildJsonArray { add(issuer) })
            if (d != null) put("#d", buildJsonArray { add(d) })
        },
    )

    /** Fetches an organiser's challenges from the rider's servers. */
    suspend fun fetchFrom(issuer: String): List<Challenge> = fetch(issuer).mapNotNull { e -> quietly { keepDefinition(e) } }

    /**
     * A challenge's standings among given riders: the best medal each chose to publish, best first.
     * [about] is the challenge when it isn't kept here.
     */
    suspend fun standings(coordinate: String, athletes: Collection<String>, about: Challenge? = null): List<ChallengeStanding> {
        val who = athletes.filter { ProtocolValidation.isPubkeyHex(it) }.distinct().take(MAX_STANDINGS)
        if (who.isEmpty()) return emptyList()
        val events = quietly {
            sharing.query(
                buildJsonObject {
                    put("kinds", buildJsonArray { add(Challenges.AWARD_KIND) })
                    put("authors", buildJsonArray { who.forEach { add(it) } })
                    put("#a", buildJsonArray { add(coordinate) })
                },
            )
        }.orEmpty()
        val c = definition(coordinate) ?: about
        val lower = c?.spec?.let(::lowerIsBetter) == true
        val order = Comparator<ChallengeStanding> { x, y ->
            val medal = ChallengeGrader.medalRankOf(y.medal) - ChallengeGrader.medalRankOf(x.medal)
            val a = x.value
            val b = y.value
            when {
                medal != 0 -> medal
                a != null && b != null && a != b -> if (lower) a.compareTo(b) else b.compareTo(a)
                else -> x.at.compareTo(y.at)
            }
        }
        return events.mapNotNull(::parseAward).filter { it.coordinate == coordinate && it.athlete in who }
            .map { a ->
                val p = a.proof
                val value = p.segmentTimeS ?: p.bestValue ?: p.totalValue ?: p.compliancePct?.toDouble()
                ChallengeStanding(a.athlete, p.medal ?: c?.takeIf { it.spec == null }?.rules?.tier, value, p.completedAt, a.witnesses.size)
            }
            .groupBy { it.athlete }.map { (_, rows) -> rows.minWith(order) }.sortedWith(order)
    }

    /** Makes and publishes a card for the rider's own club; returns the link to share. */
    suspend fun createClub(name: String, emblem: ChallengeEmblem? = null): String =
        Challenges.inviteLink(publish(Challenges.buildClubCardTemplate(ClubCardFields(newId(), name.trim(), emblem), nowS())))

    /** What an invite holds, without acting on it. A pointer to a challenge kept here opens offline. */
    fun openInvite(link: String): Invite? {
        val inv = Challenges.readInviteLink(link)
        val p: ChallengePointer = (inv as? Invite.PointerInvite)?.pointer ?: return inv
        return definition(p.coordinate)?.takeIf { it.event.id == p.eventId }?.let { Invite.ChallengeInvite(it) } ?: inv
    }

    /** Joins a challenge, or follows a club and fetches its challenges. */
    suspend fun acceptInvite(link: String): AcceptedInvite = when (val inv = openInvite(link)) {
        null -> throw ShareException("This invite is not valid")
        is Invite.ChallengeInvite -> AcceptedInvite.Joined(keepDefinition(inv.challenge.event, join = true))
        is Invite.PointerInvite -> {
            val p = inv.pointer
            val exact = fetch(p.issuer, p.d).firstOrNull { it.id == p.eventId } ?: throw ShareException("Challenge could not be fetched from your connected servers")
            AcceptedInvite.Joined(keepDefinition(exact, join = true))
        }
        is Invite.ClubInvite -> {
            clubs.subscribe(inv.club.issuer, inv.club.card.name)
            _changes.update { it + 1 }
            AcceptedInvite.Club(inv.club.card.name, quietly { fetchFrom(inv.club.issuer) }.orEmpty())
        }
    }

    companion object {
        const val STORE_KEY: String = "daftfit:challenges.v1"
        const val MAX_DEFINITIONS: Int = 500
        const val MAX_AWARDS: Int = 2000
        const val MAX_EFFORTS: Int = 200
        const val TROPHIES_MAX: Int = 4
        private const val MAX_STANDINGS = 200
        private const val MAX_CHECKED = 4000

        /** An id for a new challenge or club card. */
        fun newId(): String = ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(8))

        /** Whether a lower number is better: a segment, or the time over a distance. */
        fun lowerIsBetter(spec: ChallengeSpecV2): Boolean =
            spec.block is BlockSpec.Segment || (spec.block as? BlockSpec.BestEffort)?.metric == "run_distance_s"

        fun medalsOf(block: BlockSpec): MedalThresholds? = when (block) {
            is BlockSpec.Totals -> block.medals
            is BlockSpec.Segment -> block.medals
            is BlockSpec.BestEffort -> block.medals
            is BlockSpec.Workout -> block.medals
            is BlockSpec.Quest -> null
        }

        /** A stage's own workout at [ftp], to ride it; null when it has none with watts. */
        fun workoutOf(c: Challenge, ftp: Double, steps: List<WorkoutStepV2>? = null): SimpleWorkout? {
            if (ftp <= 0.0) return null
            val block = c.spec?.block
            val own = steps ?: (block as? BlockSpec.Workout)?.takeIf { it.targetType == "power" }?.steps
                ?: c.rules.steps?.map { WorkoutStepV2(it.durationS, it.pct.toDouble()) }
            if (own.isNullOrEmpty() || (block is BlockSpec.Workout && block.targetType != "power")) return null
            return ChallengeGraderAdapters.toSimpleWorkout(ChallengeGrader.workoutFromSteps(own, ftp, c.rules.title, c.rules.description.orEmpty()))
        }

        /** Tries a draft quest on its stages' medals. */
        fun dryRunQuest(spec: ChallengeSpecV2, parts: List<GradeQuestPart>): DryRun.Quest =
            ChallengeGrader.gradeQuestV2(spec, parts).let { DryRun.Quest(it.medal, it.progressDone ?: 0, it.progressOf ?: 0) }

        /** Tries a draft on earlier rides. Keeps and signs nothing. */
        suspend fun dryRun(sport: String, spec: ChallengeSpecV2, rides: Flow<ChallengeRide>, assets: GradeAssetsV2 = GradeAssetsV2()): DryRun {
            if (spec.block is BlockSpec.Totals) {
                val totals = ChallengeGraderAdapters.Totals(sport, spec)
                rides.collect(totals::add)
                val g = totals.grade()
                return DryRun.Totals(totals.count, g.medal, g.value, g.next, g.rideIds.size)
            }
            var count = 0
            val hits = ArrayList<DryRun.Hit>()
            rides.collect { e ->
                count++
                val g = ChallengeGraderAdapters.gradeV2(e, sport, spec, null, assets)
                val medal = g.medal
                if (g.pass && medal != null) hits += DryRun.Hit(e.rideId, e.name, e.summary?.day ?: g.proof!!.completedAt.take(10), medal, g.value)
            }
            val lower = lowerIsBetter(spec)
            hits.sortWith(
                compareByDescending<DryRun.Hit> { ChallengeGrader.medalRankOf(it.medal) }
                    .thenBy { it.value?.let { v -> if (lower) v else -v } ?: Double.MAX_VALUE }
                    .thenByDescending { it.day },
            )
            return DryRun.PerRide(count, hits, hits.groupingBy { it.medal }.eachCount())
        }
    }
}
