package fit.daft.feature.social

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeJson
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.ChallengeV2Input
import fit.daft.protocol.Challenges
import fit.daft.protocol.DateWindow
import fit.daft.protocol.Invite
import fit.daft.protocol.LatLon
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.grading.ChallengeGrader
import fit.daft.protocol.grading.CropSample
import fit.daft.protocol.grading.GradeAssetsV2
import fit.daft.protocol.grading.GradeQuestPart
import fit.daft.protocol.grading.NextMedalTarget
import fit.daft.protocol.grading.SegmentCrop
import fit.daft.protocol.grading.TrackPoint
import fit.daft.protocol.grading.TrackSample
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.social.AcceptedInvite
import fit.daft.sync.social.AutoGraded
import fit.daft.sync.social.ChallengeProgressNow
import fit.daft.sync.social.ChallengeRide
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.CircleClaim
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.CircleRide
import fit.daft.sync.social.ClaimResult
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.CompletedChallenge
import fit.daft.sync.social.DryRun
import fit.daft.sync.social.EarnedCompletion
import fit.daft.sync.social.JoinedChallenge
import fit.daft.sync.social.SignAsk
import fit.daft.sync.social.SignOutcome
import fit.daft.sync.social.SignRequest
import fit.daft.sync.social.SignRequests
import fit.daft.sync.social.StudioBundle
import fit.daft.sync.social.WitnessCheck
import fit.daft.sync.social.Witnessing
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.Sports
import fit.daft.training.model.TrackCoord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/** How many files that aren't on this device may still be fetched. */
class FileBudget(var left: Int)

/** What challenges need from the rest of the app: the rider's own rides, their library and their phone. */
interface ChallengesHost {
    /** The rides of this device, copies of one ride merged; without hidden and unreadable ones. */
    suspend fun rides(): List<RideSummary>

    /** One ride read for grading, with the rider's numbers of its own day; null without its file. */
    suspend fun load(ride: RideSummary, budget: FileBudget? = null): ChallengeRide?

    /** Changes when anything a grading follows from changes, besides the challenges themselves. */
    suspend fun gradingKey(rides: List<RideSummary>): String

    fun ftp(): Double
    fun today(): String

    /** Puts a workout in the library, unless one with its id is there; true when it was added. */
    suspend fun addWorkout(workout: SimpleWorkout): Boolean

    /** A computer whose phone signs for it: the phone is asked, the rider says yes there. */
    fun phoneSigns(): Boolean = false
    suspend fun askPhone(data: JsonObject) {}

    /** The phone's circles that take a challenge from the rider, when the phone tells them. */
    suspend fun phoneCircles(): List<Pair<String, String>>? = null

    /** The phone's challenges, awards and joined dates. */
    suspend fun phoneRecords(): List<Pair<String, JsonObject>> = emptyList()
}

/** A ride of a circle partner that says it met a challenge, and what this device found. */
data class VerifiablePost(val post: CircleRide, val result: WitnessCheck, val done: Boolean = false)

/** An activity a segment can be cut from. */
data class CropCandidate(val id: String, val name: String, val day: String, val km: Double, val sport: String = "cycling")

/** A ride of the rider that passes both ends of a segment. */
data class SegmentRide(val id: String, val name: String, val day: String, val samples: List<TrackSample>)

sealed interface Made {
    data class Published(val challenge: Challenge) : Made
    data object AskedPhone : Made
    data class Edited(val circlePosts: Int) : Made
}

/**
 * The rider's challenges for the screens: graded by themselves on this device, published only after
 * a tap. The lists live in [challenges] and [clubs]; every change moves [revision]. What went well
 * or wrong is told through [ui], as for the circles.
 *
 * Ported from the web app's `challenge-actions.js`.
 */
class ChallengesController(
    private val scope: CoroutineScope,
    val challenges: ChallengesManager,
    val clubs: ClubsManager,
    val ui: CirclesController,
    private val witnessing: Witnessing,
    private val host: ChallengesHost,
    private val kv: VaultKeyValue,
    private val getPubkey: () -> String,
    private val nowMs: () -> Long,
) {
    private val circles get() = ui.circles
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, ChallengeProgressNow>>(emptyMap())

    /** How far each joined challenge is, by its coordinate. */
    val progress: StateFlow<Map<String, ChallengeProgressNow>> = _progress.asStateFlow()

    /** An invite opened from a link or a code: only shown, until the rider taps join. */
    private val _invite = MutableStateFlow("")
    val invite: StateFlow<String> = _invite.asStateFlow()

    init {
        scope.launch { combine(challenges.changes, ui.revision) { _, _ -> }.drop(1).collect { changed() } }
        ui.onEdited = { notes -> notes.forEach { adoptEdited(it) } }
        ui.claimFor = ::claimOf
    }

    private fun changed() = _revision.update { it + 1 }
    fun myKey(): String = getPubkey()
    fun phoneSigns(): Boolean = host.phoneSigns()
    fun today(): String = host.today()

    /** What to call someone: the name they post under in a circle, else the organiser's name, else a short code. */
    fun memberName(pubkey: String): String =
        (circles.rides() + circles.notes()).filter { it.author == pubkey && it.by.isNotBlank() }.maxByOrNull { it.createdAt }?.by
            ?: clubs.nameOf(pubkey).ifBlank { short(pubkey) }

    /** The name a member posts under in one circle, else a short code. */
    fun nameIn(circle: String, pubkey: String): String =
        (circles.rides() + circles.notes()).filter { it.author == pubkey && it.circle == circle && it.by.isNotBlank() }.maxByOrNull { it.createdAt }?.by
            ?: short(pubkey)

    // --- the rides to grade ----------------------------------------------------------------------

    private fun ofSport(s: RideSummary, sport: String) =
        sport == "multisport" || Sports.familyOf(s) == sport || (sport == "running" && ChallengeGrader.isOnFoot(s.sport))

    /** The rides that can count, newest first; the newest earlier one when none can, so there is still a zero to show. */
    private suspend fun candidates(sport: String = "multisport", window: DateWindow? = null, max: Int = 120, from: Long = 0L): List<RideSummary> {
        val kept = host.rides().filter { s ->
            ofSport(s, sport) && (window !is DateWindow.Dates || s.day in window.from..window.to)
        }.sortedByDescending { it.start }
        val counting = if (from > 0) kept.filterNot { it.start in 1 until from } else kept
        return counting.ifEmpty { kept.take(1) }.take(max)
    }

    /** Reads rides one by one, so many of them never sit in memory at once. */
    private fun read(rides: List<RideSummary>, budget: FileBudget? = null, since: Long = 0L, onRead: (RideSummary) -> Unit = {}): Flow<ChallengeRide> = flow {
        for (s in rides) {
            yield()
            val ride = host.load(s, budget?.takeIf { s.start >= since }) ?: continue
            onRead(s)
            emit(ride)
        }
    }

    // --- grading by itself -----------------------------------------------------------------------

    private val grading = Mutex()
    private var kept: Pair<String, Map<String, ChallengeProgressNow>>? = null
    private var due: Job? = null
    private val newMedals = MutableStateFlow<List<EarnedCompletion>>(emptyList())

    /** The medals earned since this was last asked, for the notifications. */
    fun takeNewMedals(): List<EarnedCompletion> {
        val out = newMedals.value
        newMedals.update { it - out.toSet() }
        return out
    }

    /** Rides or challenges changed: grades again soon, once for changes close together. */
    fun gradeSoon() {
        due?.cancel()
        due = scope.launch {
            delay(GRADE_AFTER_MS)
            runCatching { refreshProgress() }
        }
    }

    private fun joinedKey() = buildString {
        for (j in challenges.joinedChallenges()) append(j.challenge.event.id).append(j.joinedAt).append(';')
        for (e in challenges.earned()) append(e.completion.coordinate).append(e.completion.medal).append(';')
    }

    /** Grades the joined challenges on this device's rides; never signs or publishes. Nothing changed: the last answer. */
    suspend fun refreshProgress(): Map<String, ChallengeProgressNow> = grading.withLock {
        runCatching { adoptPhone() }
        val joined = challenges.joinedChallenges()
        if (joined.isEmpty()) {
            _progress.value = emptyMap()
            return@withLock emptyMap()
        }
        val rides = host.rides()
        val base = host.gradingKey(rides) + host.today()
        val key = hash(base + joinedKey())
        val before = kept ?: readKept()
        if (before?.first == key) {
            kept = before
            _progress.value = before.second
            return@withLock before.second
        }
        val picked = candidates(max = GRADED_RIDES, from = gradingFrom(joined))
        val since = countsSince(joined)
        val done = HashSet<String>()
        val res: AutoGraded = challenges.autoGrade(read(picked, FileBudget(DOWNLOADS), since) { done += it.id })
        if (res.newlyEarned.isNotEmpty()) newMedals.update { it + res.newlyEarned }
        _progress.value = res.progress
        runCatching { installQuestStages() }
        // not kept with a file still to fetch, or a challenge whose own file isn't here yet
        val complete = picked.none { it.id !in done && it.start >= since && it.fitStatus != "none" } &&
            joined.all { (c, _) -> c.spec?.block is BlockSpec.Quest || c.coordinate in res.progress }
        keep(if (complete) hash(base + joinedKey()) else null, res.progress)
        res.progress
    }

    private fun hash(s: String) = ByteEncoding.bytesToHex(CryptoPrimitives.sha256("$GRADING_VERSION|$s".encodeToByteArray()))

    private fun keep(key: String?, progress: Map<String, ChallengeProgressNow>) {
        kept = key?.let { it to progress }
        if (key == null) return kv.removeItem(KEPT_KEY)
        val json = buildJsonObject {
            put("key", key)
            put(
                "progress",
                JsonObject(
                    progress.mapValues { (_, p) ->
                        buildJsonObject {
                            put("value", p.value)
                            put("medal", p.medal)
                            put("otherSport", p.otherSport)
                            put("next", p.next?.let { n -> buildJsonObject { put("medal", n.medal); put("target", n.target) } } ?: JsonNull)
                        }
                    },
                ),
            )
        }
        kv.setItem(KEPT_KEY, json.toString())
    }

    private fun readKept(): Pair<String, Map<String, ChallengeProgressNow>>? = runCatching {
        val o = Json.parseToJsonElement(kv.getItem(KEPT_KEY) ?: return null) as JsonObject
        fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.number(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
        o.text("key")!! to (o["progress"] as JsonObject).mapValues { (_, v) ->
            v as JsonObject
            val next = v["next"] as? JsonObject
            ChallengeProgressNow(v.number("value"), v.text("medal"), next?.let { NextMedalTarget(it.text("medal")!!, it.number("target")!!) }, v.number("otherSport")?.toInt() ?: 0)
        }
    }.getOrNull()

    private fun startOf(day: String): Long = ui.dates.startOf(day) ?: 0L

    /** The earliest ride any of these could count: files of rides before it are not fetched. */
    private fun countsSince(joined: List<JoinedChallenge>): Long = joined.minOf { (c, joinedAt) ->
        when (val w = c.spec?.window) {
            is DateWindow.Dates -> startOf(w.from)
            is DateWindow.Rolling -> nowMs() - w.days * DAY_MS
            null -> joinedAt
        }
    }

    /** The earliest start that can change the grading; 0 when a ride of any date may (a one-ride goal keeps every try). */
    private fun gradingFrom(joined: List<JoinedChallenge>): Long {
        val bounds = joined.mapNotNull { (c, joinedAt) ->
            val spec = c.spec ?: return@mapNotNull joinedAt
            if (spec.block is BlockSpec.Quest) return@mapNotNull null
            if (spec.block !is BlockSpec.Totals) return 0L
            val w = spec.window
            val from = (w as? DateWindow.Dates)?.let { startOf(it.from) }
            when {
                w?.countEarlierInWindow != true -> maxOf(joinedAt, from ?: 0L)
                else -> from ?: return 0L
            }
        }
        // a day early, for a ride's day in its own time zone
        return bounds.minOrNull()?.let { maxOf(0L, it - DAY_MS) } ?: 0L
    }

    /** The workout of each quest stage the rider can ride next goes into their library, once. */
    private suspend fun installQuestStages() {
        val ftp = host.ftp()
        for (part in challenges.questStages().flatMap { it.next }) {
            val c = part.challenge ?: continue
            if ((c.spec?.block as? BlockSpec.Workout)?.targetType != "power") continue
            val steps = challenges.assetsOf(c)?.workoutSteps
            val w = ChallengesManager.workoutOf(c, ftp, steps) ?: continue
            host.addWorkout(
                w.copy(
                    id = "challenge-${c.issuer.take(8)}-${c.rules.id}",
                    meta = w.meta.copy(category = "challenge"),
                    // the library keeps power as a share of FTP
                    intervals = w.intervals.map { iv ->
                        iv.copy(steps = iv.steps.map { s -> s.copy(power = s.power?.let { (it / ftp * 100).roundToInt() / 100.0 }) })
                    },
                ),
            )
        }
    }

    /** Takes in the phone's challenges, awards and joined dates on a computer. */
    private suspend fun adoptPhone() {
        val records = host.phoneRecords()
        if (records.isNotEmpty() && challenges.adoptReplica(records) > 0) changed()
    }

    // --- one ride's medals -----------------------------------------------------------------------

    /** The challenges this ride completes, for its page. */
    suspend fun completedBy(rideId: String): List<CompletedChallenge> {
        if (challenges.definitions().isEmpty()) return emptyList()
        val s = host.rides().firstOrNull { it.id == rideId || rideId in it.mergedIds } ?: return emptyList()
        // goals over more rides first
        if (challenges.joinedChallenges().any { (c, _) -> c.spec?.block is BlockSpec.Totals || c.rules.minSessions != null }) refreshProgress()
        val ride = host.load(s) ?: return emptyList()
        return challenges.completedBy(ride, (s.mergedIds + s.id + rideId).toSet())
    }

    /** What to ask the phone for a medal earned here: it grades again from its own rides before it signs. */
    private fun claimAsk(item: EarnedCompletion): JsonObject {
        val c = challenges.definition(item.coordinate)
        val block = c?.spec?.block
        return buildJsonObject {
            put("coordinate", item.coordinate)
            when {
                block is BlockSpec.Quest -> {
                    put("type", "quest-claim")
                    put("partAwardIds", buildJsonArray { block.parts.mapNotNull { challenges.earnedFor(it)?.publishedEventId }.forEach { add(it) } })
                }
                c?.spec != null || c?.rules?.minSessions != null -> {
                    put("type", "block-claim")
                    val ids = if (block is BlockSpec.Totals || c.spec == null) item.rideIds.takeLast(120) else item.rideIds.takeLast(1)
                    put("rideIds", buildJsonArray { ids.forEach { add(it) } })
                }
                else -> {
                    put("type", "claim")
                    put("rideId", item.rideIds.last())
                }
            }
        }
    }

    /** Publishes a medal, or asks the phone to. [rideId]: the ride it was seen on, for a challenge the rider didn't join. */
    fun publishAward(coordinate: String, rideId: String? = null) = ui.act {
        val item = challenges.earnedFor(coordinate)
        if (host.phoneSigns()) {
            host.askPhone(claimAsk(item ?: EarnedCompletion(coordinate, "", "", rideIds = listOf(rideId!!))))
            ui.say("ch.done.asked")
        } else {
            if (item != null) {
                challenges.publishAward(coordinate)
            } else {
                val s = host.rides().first { it.id == rideId || rideId in it.mergedIds }
                val ride = host.load(s) ?: error(ui.text("share.hintNoFile"))
                if (challenges.claimRegraded(coordinate, flowOf(ride)) is ClaimResult.Failed) return@act ui.say("ch.req.notMet")
            }
            ui.say("ch.done.published")
        }
        changed()
    }

    /** A published medal for a ride goes with the ride to a circle, so members can verify it. */
    private fun claimOf(rideId: String): CircleClaim? =
        challenges.awards(getPubkey()).filter { it.rideId == rideId }.maxByOrNull { it.award.createdAt }?.let { CircleClaim(it.award.coordinate, it.award.proofJson) }

    fun toggleTrophy(awardId: String, on: Boolean) {
        val picked = challenges.trophySelection()
        if (on && picked.size >= ChallengesManager.TROPHIES_MAX) return ui.say("ch.trophy.max", "n" to ChallengesManager.TROPHIES_MAX)
        ui.act { challenges.setTrophySelection(if (on) picked + awardId else picked - awardId) }
    }

    fun publishTrophies() = ui.act {
        val ids = challenges.trophySelection()
        if (host.phoneSigns()) {
            host.askPhone(buildJsonObject { put("type", "trophy-case"); put("awardIds", buildJsonArray { ids.forEach { add(it) } }) })
            ui.say("ch.done.asked")
        } else {
            challenges.publishTrophyCase(ids)
            ui.say("ch.trophy.published")
        }
    }

    // --- joining, leaving, withdrawing -----------------------------------------------------------

    /** Shows what a link holds. Nothing changes until the rider joins. */
    fun openLink(link: String) {
        _invite.value = link.trim()
        if (link.isNotBlank() && challenges.openInvite(link.trim()) == null) ui.say("ch.join.invalid")
    }

    fun inviteOf(link: String): Invite? = if (link.isBlank()) null else challenges.openInvite(link)

    fun acceptInvite(link: String) = ui.act {
        when (val done = challenges.acceptInvite(link)) {
            is AcceptedInvite.Club -> ui.say("ch.join.joinedNote", "name" to done.name)
            is AcceptedInvite.Joined -> ui.say("ch.join.added")
        }
        gradeSoon()
        changed()
    }

    fun join(coordinate: String) = ui.act {
        challenges.join(coordinate)
        gradeSoon()
    }

    fun leave(coordinate: String) = ui.act { challenges.leave(coordinate) }

    /** The organiser takes their challenge back for everyone; members keep the medals they earned. */
    fun withdraw(coordinate: String) = ui.act {
        if (host.phoneSigns()) {
            host.askPhone(buildJsonObject { put("type", "challenge-withdraw"); put("coordinate", coordinate) })
            // the phone's copy brings it back if the rider says no there
            challenges.forget(coordinate)
            ui.say("ch.withdrawAsked")
        } else {
            challenges.withdraw(coordinate)
            SignRequests.retractPosts(circles, coordinate)
            ui.say("ch.withdrawn")
        }
    }

    fun forget(coordinate: String) = ui.act("ch.forgotten") { if (!challenges.isJoined(coordinate)) challenges.forget(coordinate) }

    fun unfollowClub(pubkey: String) = ui.act("ch.clubs.removed") {
        clubs.unsubscribe(pubkey)
        changed()
    }

    /** A card for the rider's own club, as a link to share; null when it failed. */
    suspend fun createClub(name: String): String? =
        runCatching { challenges.createClub(name) }.onFailure { ui.tell(it.message ?: it.toString()) }.getOrNull()

    // --- making ----------------------------------------------------------------------------------

    suspend fun create(rules: ChallengeRules): Result<Made> = making {
        if (host.phoneSigns()) {
            host.askPhone(buildJsonObject { put("type", "challenge"); put("rules", ChallengeJson.rulesToJson(rules)) })
            Made.AskedPhone
        } else {
            Made.Published(challenges.create(rules))
        }
    }

    suspend fun publishStudio(input: ChallengeV2Input, asset: ByteArray?, to: List<String>, note: String): Result<Made> = making {
        if (host.phoneSigns()) {
            val bundle = StudioBundle.build(input, asset, to, note)
            host.askPhone(buildJsonObject { put("type", "studio-publish"); put("bundle", bundle) })
            Made.AskedPhone
        } else {
            val c = challenges.createV2(input, asset?.decodeToString())
            SignRequests.postTo(circles, challenges, c, to, note, asset)
            Made.Published(c)
        }
    }

    /** A new version of the rider's own challenge, also in each circle post of theirs that has it. */
    suspend fun saveEdit(input: ChallengeV2Input, asset: ByteArray?): Result<Made> = making {
        if (host.phoneSigns()) error(ui.text("ch.edit.onPhone"))
        val c = challenges.createV2(input, asset?.decodeToString())
        val posts = circles.notes().filter { n -> n.type == "challenge" && circles.isMine(n) && n.challenge?.let(challenges::parse)?.coordinate == c.coordinate }
        for (n in posts) circles.edit(n, challenge = c.event, challengeAsset = asset)
        Made.Edited(posts.size)
    }

    private suspend fun making(block: suspend () -> Made): Result<Made> {
        val res = runCatching { block() }
        if (res.isSuccess) gradeSoon()
        changed()
        return res
    }

    /** The circles a challenge can go to: the phone's, when it signs for this computer. */
    suspend fun postableCircles(): List<Pair<String, String>> =
        (if (host.phoneSigns()) host.phoneCircles() else null) ?: ui.mayIn("challenges").map { it.id to it.name }

    /** Tries a draft on the rider's own rides. */
    suspend fun dryRun(sport: String, spec: ChallengeSpecV2, assets: GradeAssetsV2): DryRun {
        val quest = spec.block as? BlockSpec.Quest
        if (quest != null) {
            return ChallengesManager.dryRunQuest(
                spec,
                quest.parts.map { p -> challenges.earnedFor(p).let { e -> GradeQuestPart(p, e?.medal, e?.proofJson?.let(Challenges::parseProof)) } },
            )
        }
        return ChallengesManager.dryRun(sport, spec, read(candidates(sport, spec.window, DRY_RUN_RIDES)), assets)
    }

    private val withGps = HashMap<String, Boolean>()

    private fun located(ride: ChallengeRide) = ride.ride.samples.filter { s -> s.lat != null && s.lon != null && !(s.lat == 0.0 && s.lon == 0.0) }

    /** Outdoor rides and runs a segment can be cut from, newest first. */
    suspend fun cropCandidates(): List<CropCandidate> {
        val indoor = Regex("virtual|indoor|trainer|treadmill", RegexOption.IGNORE_CASE)
        val rides = host.rides().filter { s ->
            Sports.familyOf(s).let { it == "cycling" || it == "running" } && !indoor.containsMatchIn("${s.sport} ${s.subSport}") && (s.distance ?: 0.0) >= 500
        }.sortedByDescending { it.start }.take(CROP_LIST)
        return rides.mapNotNull { s ->
            yield()
            val gps = withGps.getOrPut(s.id) { host.load(s)?.let { located(it).isNotEmpty() } == true }
            if (gps) CropCandidate(s.id, s.name.orEmpty(), s.day, (s.distance!! / 100).roundToInt() / 10.0, Sports.familyOf(s)) else null
        }
    }

    /** An activity's GPS track, measured along the way; empty without GPS. */
    suspend fun trackOf(rideId: String): List<TrackPoint> {
        val ride = host.rides().firstOrNull { it.id == rideId }?.let { host.load(it) } ?: return emptyList()
        return SegmentCrop.trackOf(ride.ride.samples.map { CropSample(it.t, it.lat, it.lon, it.altitude) })
    }

    private val _cut = MutableStateFlow<StudioState?>(null)

    /** A stretch picked on an activity's page, for the Studio to start from. */
    internal val cut: StateFlow<StudioState?> = _cut.asStateFlow()

    /** Starts a segment challenge from a stretch of an activity, in seconds from its start. */
    fun startSegment(rideId: String, fromS: Int, toS: Int) = ui.act {
        val s = host.rides().firstOrNull { it.id == rideId || rideId in it.mergedIds } ?: return@act
        val track = trackOf(s.id)
        val from = track.firstOrNull { (it.t ?: -1.0) >= fromS }?.d ?: 0.0
        val to = track.lastOrNull { (it.t ?: Double.MAX_VALUE) <= toS }?.d ?: 0.0
        val sport = if (ChallengeGrader.isOnFoot(s.sport)) "running" else "cycling"
        _cut.value = StudioState.new(host.today(), sport).copy(kind = "segment")
            .withCrop(StudioCrop(s.id, s.name.orEmpty(), track, from, maxOf(to, from)))
    }

    internal fun takeCut(): StudioState? = _cut.value.also { _cut.value = null }

    /** The rider's recent rides that pass near both ends of a segment, to try its worm on. */
    suspend fun segmentRides(line: List<LatLon>): List<SegmentRide> {
        if (line.size < 2) return emptyList()
        val k = cos(line.first().lat * PI / 180)
        fun near(s: TrackSample, p: LatLon) = hypot((s.lat!! - p.lat) * M_PER_DEG, (s.lon!! - p.lon) * M_PER_DEG * k) <= NEAR_M
        val found = ArrayList<SegmentRide>()
        for (s in candidates(max = SEGMENT_RIDES)) {
            yield()
            val ride = host.load(s) ?: continue
            val samples = located(ride).map { TrackSample(it.t, it.lat, it.lon) }
            if (samples.any { near(it, line.first()) } && samples.any { near(it, line.last()) }) found += SegmentRide(s.id, s.name.orEmpty(), s.day, samples)
        }
        return found
    }

    // --- the rider's own tries -------------------------------------------------------------------

    /** Looks for earlier tries in the rides of the last year; returns how many rides had one. */
    suspend fun findEfforts(coordinate: String, onProgress: (Int, Int) -> Unit): Int {
        val c = challenges.definition(coordinate) ?: return 0
        val since = nowMs() - 365 * DAY_MS
        val rides = host.rides().filter { it.start >= since && ofSport(it, c.rules.sport) }.sortedByDescending { it.start }
        onProgress(0, rides.size)
        val found = challenges.scanEfforts(
            coordinate,
            flow {
                rides.forEachIndexed { i, s ->
                    yield()
                    host.load(s)?.let { emit(it) }
                    onProgress(i + 1, rides.size)
                }
            },
        ) ?: 0
        changed()
        return found
    }

    /** Posts a challenge the rider has to a circle, with its file and its stages; false when it failed. */
    suspend fun postTo(circle: String, c: Challenge, note: String, mentions: List<String>): Boolean = runCatching {
        val asset = c.blob?.let { challenges.getAsset(it.sha256) ?: error(ui.text("ch.edit.missing")) }
        SignRequests.postTo(circles, challenges, c, listOf(circle), note, asset?.encodeToByteArray(), mentions)
    }.onSuccess { ui.say("ccha.sent") }.onFailure { ui.tell(it.message ?: it.toString()) }.isSuccess

    // --- in a circle -----------------------------------------------------------------------------

    fun challengeOf(n: CircleNote): Challenge? = n.challenge?.let(challenges::parse)

    /** Who joined (whoever posted it first), and whether the rider did. */
    fun joinedTo(n: CircleNote): Pair<List<String>, Boolean> {
        val answers = circles.rsvps()[n.coordinate].orEmpty().filter { it.answer == "joined" && it.author != n.author }
        val mine = circles.isMine(n) || answers.any { it.author == getPubkey() } || challengeOf(n)?.let { challenges.isJoined(it.coordinate) } == true
        return (listOf(n.who) + answers.map { it.who }) to mine
    }

    private suspend fun fileOf(n: CircleNote): String? {
        val a = n.asset ?: return null
        val bytes = circles.fetchFile(a.sha256, a.key)
        return if (ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes)) == a.plainSha256) bytes.decodeToString() else null
    }

    /** Join from a circle post: the challenge, its stages and its file are kept here, and the circle is told. */
    fun joinFrom(n: CircleNote) = ui.act("ccha.joinedToast") {
        val event = n.challenge ?: error("Not a challenge")
        for (child in n.children.orEmpty()) runCatching { challenges.keepDefinition(child, join = true) }
        challenges.keepDefinition(event, join = true)
        if (n.asset != null) challenges.putAsset(fileOf(n) ?: error("The challenge file did not match its signed definition"))
        circles.rsvp(n, "joined")
        gradeSoon()
    }

    /** An edited challenge the rider has: the new version takes its place, with its file. */
    private suspend fun adoptEdited(n: CircleNote) {
        val c = challengeOf(n)?.takeIf { n.type == "challenge" } ?: return
        if (challenges.definition(c.coordinate) == null) return
        val blob = c.blob
        if (n.asset != null && blob != null && challenges.getAsset(blob.sha256) == null) challenges.putAsset(fileOf(n) ?: return)
        challenges.keepDefinition(c.event)
        gradeSoon()
    }

    /** A segment's line; from the post's own file when the rider hasn't joined: looked at, not kept. */
    suspend fun lineOf(c: Challenge, from: CircleNote? = null): List<LatLon>? {
        if (c.spec?.block !is BlockSpec.Segment) return null
        val text = challenges.assetsOf(c)?.segmentPolyline
            ?: from?.let { n -> runCatching { fileOf(n) }.getOrNull()?.takeIf { ByteEncoding.bytesToHex(CryptoPrimitives.sha256(it.encodeToByteArray())) == c.blob?.sha256 } }
        return text?.let { runCatching { Challenges.decodePolyline(it) }.getOrNull() }
    }

    suspend fun stepsOf(c: Challenge): List<WorkoutStepV2>? = (c.spec?.block as? BlockSpec.Workout)?.let { it.steps ?: challenges.assetsOf(c)?.workoutSteps }

    /** The rows of the challenge's standings among the circle's members. */
    suspend fun standings(circle: String, c: Challenge) =
        circles.get(circle)?.memberKeys?.let { runCatching { challenges.standings(c.coordinate, it, c) }.getOrNull() }.orEmpty()

    private val _verifiable = MutableStateFlow<List<VerifiablePost>?>(null)

    /** Partners' rides that claim a challenge; null until the rider asked to check. */
    val verifiable: StateFlow<List<VerifiablePost>?> = _verifiable.asStateFlow()
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    fun checkCircles() {
        if (_checking.value) return
        _checking.value = true
        ui.act {
            try {
                ui.refresh(force = true)
                _verifiable.value = circles.rides().filter { it.claim != null && it.author != getPubkey() }.map { VerifiablePost(it, witnessing.check(it)) }
            } finally {
                _checking.value = false
            }
        }
    }

    fun verify(x: VerifiablePost) = ui.act {
        if (host.phoneSigns()) {
            host.askPhone(buildJsonObject { put("type", "witness"); put("circle", x.post.circle); put("post", x.post.post) })
            ui.say("ch.verify.asked")
        } else {
            witnessing.verify(x.post)
            ui.say("ch.verify.sent")
        }
        _verifiable.update { l -> l?.map { if (it.post == x.post) it.copy(done = true) else it } }
    }

    // --- on the phone: what a computer asks ------------------------------------------------------

    private val signer = SignRequests(challenges, circles, witnessing) { id ->
        host.rides().firstOrNull { it.id == id || id in it.mergedIds }?.let { host.load(it) }
    }

    /** Does what the rider said yes to, and says how it went. */
    suspend fun sign(r: SignRequest) {
        val ask = r.ask ?: return
        runCatching { signer.run(ask) }
            .onSuccess { ui.say(if (it is SignOutcome.Failed) "ch.req.notMet" else "ch.req.done") }
            .onFailure { ui.tell(it.message ?: it.toString()) }
        gradeSoon()
        changed()
    }

    private fun titleOf(coordinate: String) = challenges.definition(coordinate)?.rules?.title ?: ui.text("ch.unknownChallenge")

    /** What a computer asks, in one line. */
    fun lineOf(r: SignRequest): String {
        fun say(key: String, vararg p: Pair<String, Any>) = ui.text(key, p.associate { it.first to it.second.toString() })
        return when (val ask = r.ask) {
            is SignAsk.Create -> say("ch.req.challenge", "title" to ask.rules.title)
            is SignAsk.PublishStudio -> {
                val b = ask.bundle
                val line = if (b.stages > 0) say("ch.req.studioStages", "title" to b.main.title, "n" to b.stages) else say("ch.req.studio", "title" to b.main.title)
                if (b.circles.isEmpty()) line else say("ch.req.studioTo", "line" to line, "circles" to b.circles.joinToString(", ") { ui.circleName(it).ifBlank { short(it) } })
            }
            is SignAsk.Withdraw -> say("ch.req.withdraw", "title" to titleOf(ask.coordinate))
            is SignAsk.Trophies -> say("ch.req.trophy", "n" to ask.awardIds.size)
            is SignAsk.ClaimBlock -> say("ch.req.blockClaim", "title" to titleOf(ask.coordinate))
            is SignAsk.ClaimQuest -> say("ch.req.blockClaim", "title" to titleOf(ask.coordinate))
            is SignAsk.Claim -> say("ch.req.claim", "title" to titleOf(ask.coordinate))
            is SignAsk.WitnessRide, null -> say("ch.req.witness")
        }
    }

    companion object {
        /** Raise when grading changes: progress kept from before is then not used. */
        private const val GRADING_VERSION = 2
        const val KEPT_KEY: String = "daft:challenge-grading"
        private const val GRADE_AFTER_MS = 400L
        private const val GRADED_RIDES = 100
        private const val DOWNLOADS = 10
        private const val DRY_RUN_RIDES = 80
        private const val SEGMENT_RIDES = 60
        private const val CROP_LIST = 40
        private const val NEAR_M = 150.0
        private const val M_PER_DEG = 111_195.0
        private const val DAY_MS = 86_400_000L

        internal fun short(key: String): String = if (key.length > 12) "${key.take(8)}…${key.takeLast(4)}" else key
    }
}

/** Read again on every change of the challenges, organisers or circles. */
@Composable
fun <T> ChallengesController.reading(vararg keys: Any?, read: ChallengesController.() -> T): T {
    val at by revision.collectAsState()
    return remember(this, at, *keys) { read() }
}
