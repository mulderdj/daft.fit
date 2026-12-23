package fit.daft.feature.social

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenges
import fit.daft.protocol.Challenge
import androidx.compose.ui.graphics.ImageBitmap
import fit.daft.fit.FitWorkoutInput
import fit.daft.protocol.CircleRules
import fit.daft.protocol.Circles
import fit.daft.protocol.RelayLists
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.WorkoutPost
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.beacon.LiveBeaconController
import fit.daft.sync.beacon.LiveRider
import fit.daft.sync.relay.PeerRelays
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.CircleComment
import fit.daft.sync.social.CircleItem
import fit.daft.sync.social.CircleMention
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.CircleRide
import fit.daft.sync.social.FollowsManager
import fit.daft.sync.social.GroupRideDraft
import fit.daft.sync.social.MemberName
import fit.daft.sync.social.PhotoUpload
import fit.daft.sync.social.ReceivedInvite
import fit.daft.sync.social.RouteUpload
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.sync.social.SharePosts
import fit.daft.sync.social.shortKey
import fit.daft.training.fit.EventRouteCodec
import fit.daft.training.fit.FitRecords
import fit.daft.training.model.EventRoute
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.TrackCoord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.jetbrains.compose.resources.decodeToImageBitmap

/** A ride of this device with everything a share may carry; the switches decide what goes. */
class RideForShare(
    val ride: RideToShare,
    val samples: List<SampleToShare>,
    val workout: FitWorkoutInput? = null,
    val ftp: Double? = null,
)

/** What sharing needs from the rest of the app: the rider's own rides, their calendar and their phone. */
interface CirclesHost {
    suspend fun loadRide(rideId: String): RideForShare?

    /** The rides of this device with their start, newest first. */
    suspend fun rides(): List<Pair<String, Long>>
    suspend fun hasGroupRide(id: String): Boolean
    suspend fun putGroupRide(id: String, startAt: Long, event: GoalEventData)
    suspend fun dropGroupRide(id: String)

    /** A ride copied from the paired phone: the phone shares it, once the rider says yes there. */
    suspend fun isPhoneRide(rideId: String): Boolean = false
    suspend fun canAskPhone(): Boolean = false
    suspend fun askPhone(rideId: String, circle: String?, withFile: Boolean) {}
}

/** Who a ride went to. [key] is `public` or `circle:<id>`, as the web app names an audience. */
data class SharedTo(val key: String, val kind: Kind, val name: String, val short: String) {
    enum class Kind { PUBLIC, MUTUAL, CIRCLE }
}

data class SharedAudience(val to: SharedTo, val rides: List<String>)

/** The circle feed's posts: the first [pinned] stay on top. */
data class CircleFeedList(val items: List<CircleItem>, val pinned: Int)

data class GroupRiders(val going: List<String>, val mine: String?)

/** A public ride of a rider the user follows, or one from a mutual follower. */
sealed interface FollowingItem {
    val at: Long

    data class Public(val post: WorkoutPost, val who: String) : FollowingItem {
        override val at: Long get() = (post.startS ?: post.createdAt) * 1000
    }

    data class Mutual(val ride: CircleRide) : FollowingItem {
        override val at: Long get() = ride.summary.startMs
    }
}

/**
 * Circles, following and what they share, for the screens. The lists live in the managers; every
 * change moves [revision], so a screen reads them again. Actions run in [scope] and say how they
 * went through [messages].
 */
class CirclesController(
    private val scope: CoroutineScope,
    val circles: ShareCirclesManager,
    private val follows: FollowsManager,
    private val posts: SharePosts,
    private val peerRelays: PeerRelays,
    private val sharing: SharingController,
    private val beacon: LiveBeaconController,
    private val kv: VaultKeyValue,
    private val host: CirclesHost,
    private val getPubkey: () -> String,
    private val getName: () -> String,
    private val nowMs: () -> Long,
    val dates: SocialDates,
    private val t: (String, Map<String, String>) -> String,
) {
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()
    private val refreshLock = Mutex()
    private var refreshedAt = 0L

    init {
        scope.launch { circles.changes.collect { changed() } }
    }

    private fun changed() = _revision.update { it + 1 }
    fun say(key: String, vararg params: Pair<String, Any>) = tell(t(key, params.associate { it.first to it.second.toString() }))
    fun tell(text: String) {
        _messages.tryEmit(text)
    }

    fun text(key: String, params: Map<String, String> = emptyMap()): String = t(key, params)

    /** Runs [block]; what goes wrong is told. [done] is told after it went well. */
    fun act(done: String? = null, block: suspend () -> Unit) {
        scope.launch {
            attempt(block).onSuccess { done?.let { say(it) } }.onFailure { tell(it.message ?: it.toString()) }
            changed()
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    fun now(): Long = nowMs()
    fun myKey(): String = getPubkey()
    fun myName(): String = getName()

    // --- refreshing ------------------------------------------------------------------------------

    /** Reads the circles, follows and relays again; at most once in [minGapMs] unless [force]. */
    suspend fun refresh(force: Boolean = false, minGapMs: Long = 60_000L): Boolean {
        if (getPubkey().isEmpty()) return false
        if (!force && nowMs() - refreshedAt < minGapMs) return false
        if (refreshLock.isLocked) return false
        return refreshLock.withLock {
            _refreshing.value = true
            try {
                refreshedAt = nowMs()
                attempt { sharing.flush() }
                attempt { peerRelays.publishOwn() }
                attempt { peerRelays.refresh() }
                attempt { follows.pull() }
                val changed = attempt { circles.refresh() }.getOrDefault(false)
                followUpdates()
                val named = circles.takeMentions()
                tellMentions(named)
                if (named.isNotEmpty()) attempt { onMentions(named) }
                changed()
                changed
            } finally {
                _refreshing.value = false
            }
        }
    }

    /** Posts others changed: the rider is told, and a group ride in their calendar moves with it. */
    private suspend fun followUpdates() {
        val notes = circles.takeUpdates()
        if (notes.isEmpty()) return
        attempt { onEdited(notes) }
        for (n in notes) if (n.ride != null) attempt { replan(n) }
        val one = notes.singleOrNull()
        val ride = one?.ride
        when {
            one == null -> say("cpost.changedMany", "n" to notes.size)
            ride == null -> say("cpost.changedPost", "who" to one.who)
            else -> say(
                "cgroup.changed", "who" to one.who, "title" to ride.title,
                "when" to listOf(dates.dayTime(ride.startAt), ride.place).filter { it.isNotBlank() }.joinToString(", "),
            )
        }
    }

    private fun tellMentions(found: List<CircleMention>) {
        val m = found.firstOrNull() ?: return
        if (found.size > 1) return say("mention.many", "n" to found.size)
        say(if (m.comment) "mention.inComment" else "mention.inPost", "who" to m.by.ifBlank { m.post.who }, "what" to titleOf(m.post))
    }

    fun titleOf(x: CircleItem): String = when (x) {
        is CircleRide -> x.summary.name.ifBlank { t("feed.activity", emptyMap()) }
        is CircleNote -> x.ride?.title ?: challengeIn(x)?.rules?.title ?: x.text.lineSequence().first().take(40).ifBlank { t("cpost.post", emptyMap()) }
    }

    // --- circles ---------------------------------------------------------------------------------

    fun active(): List<CircleRecord> = circles.list().filter { it.isActive }
    fun mayIn(what: String, from: List<CircleRecord> = active()): List<CircleRecord> = from.filter { circles.mayI(it.id, what) }
    fun circleName(id: String): String = circles.get(id)?.name.orEmpty()

    fun create(name: String, mutual: Boolean) = act("share.circleMade") { circles.create(name, mutual) }

    /** Reads an invite link; the owner's relays are kept, so the request reaches them. */
    fun join(link: String): Boolean {
        val inv = Circles.parseCircleInviteUrl(link.trim())
        if (inv == null) {
            say("share.linkBad")
            return false
        }
        act("share.asked") {
            peerRelays.learn(inv.owner, inv.relays)
            circles.accept(ReceivedInvite(inv.circle, inv.owner, inv.name, inv.code, inv.mutual))
        }
        return true
    }

    fun accept(inv: ReceivedInvite) = act("share.asked") { circles.accept(inv) }
    fun decline(inv: ReceivedInvite) = act { circles.decline(inv.circle) }
    fun approve(circle: String, who: String) = act("share.approved") { circles.approve(circle, who) }
    fun remove(circle: String, who: String) = act("share.removed") { circles.remove(circle, who) }
    fun leave(circle: String) = act("share.left") { circles.leave(circle) }
    fun invite(circle: String, pubkey: String) = act("share.invited") { circles.invite(circle, pubkey.trim().lowercase()) }
    fun setAdmin(circle: String, who: String, on: Boolean) = act { circles.setAdmin(circle, who, on) }
    fun setRules(circle: String, change: (CircleRules) -> CircleRules) = act { circles.setRules(circle, change) }
    fun setCategories(circle: String, categories: Map<String, Boolean>?) = act { circles.setCategories(circle, categories) }
    fun inviteUrl(circle: String): String? = runCatching { circles.inviteUrl(circle) }.getOrNull()
    fun check() = act("share.checked") { refresh(force = true) }

    /** Whether the owner's own switches or [setCategories] count here. */
    fun hasOwnCategories(circle: String): Boolean = circles.get(circle)?.categories != null

    // Pin and live notifications: on this device only, never sent to members.
    private fun prefs(): JsonObject = kv.getItem(PREFS_KEY)?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: JsonObject(emptyMap())
    private fun pref(id: String, what: String): Boolean? = ((prefs()[id] as? JsonObject)?.get(what) as? JsonPrimitive)?.booleanOrNull

    fun isPinned(id: String): Boolean = pref(id, "pinned") == true

    /** Notify for this circle: as set, else on for pinned circles only. */
    fun notifiesFor(id: String): Boolean = pref(id, "notify") ?: isPinned(id)
    fun setPinned(id: String, on: Boolean) = setPref(id, "pinned", on)
    fun setNotify(id: String, on: Boolean) = setPref(id, "notify", on)
    private fun setPref(id: String, what: String, on: Boolean) {
        val all = prefs()
        val mine = (all[id] as? JsonObject).orEmpty()
        kv.setItem(PREFS_KEY, JsonObject(all + (id to JsonObject(mine + (what to JsonPrimitive(on))))).toString())
        changed()
    }

    // --- the feeds -------------------------------------------------------------------------------

    /** `mine`, `circles` or `following`, as last chosen; `mine` when the rider has nothing else. */
    fun feedView(): String {
        val want = kv.getItem(VIEW_KEY)
        return when {
            want == "circles" && active().isNotEmpty() -> want
            want == "following" && followed().isNotEmpty() -> want
            else -> "mine"
        }
    }

    fun setFeedView(view: String) {
        kv.setItem(VIEW_KEY, view)
        changed()
    }

    /** The circle whose posts show, or `all`. */
    fun feedCircle(): String = kv.getItem(CIRCLE_KEY)?.takeIf { id -> active().any { it.id == id } } ?: ALL
    fun setFeedCircle(id: String) {
        kv.setItem(CIRCLE_KEY, id)
        setFeedView("circles")
    }

    fun setFeedSharedFilter(key: String) {
        kv.setItem(SHARED_KEY, key)
        changed()
    }

    /** My feed's filter: '' every activity, `any` all shared, else an audience key. */
    fun feedSharedFilter(): String = kv.getItem(SHARED_KEY).orEmpty()

    /** Announcements, then group rides still to come (soonest first), then the rest by time. */
    fun feed(): CircleFeedList {
        val chosen = feedCircle()
        fun shows(x: CircleItem) = chosen == ALL || x.circle == chosen
        val notes = circles.notes().filter(::shows)
        fun ahead(n: CircleNote) = n.type == "ride" && (n.ride?.startAt ?: 0L) > nowMs() - AHEAD_MS
        val pinned = notes.filter { it.type == "announce" } + notes.filter(::ahead).sortedBy { it.ride?.startAt ?: 0L }
        val rest = (circles.rides().filter(::shows) + notes.filter { it.type != "announce" && !ahead(it) }).sortedByDescending(::timeOf)
        return CircleFeedList(pinned + rest, pinned.size)
    }

    fun timeOf(x: CircleItem): Long = when (x) {
        is CircleRide -> x.summary.startMs
        is CircleNote -> x.writtenAtMs
    }

    /** `circle:<circle>:<author>:<post>`, as in the web app's links and the calendar. */
    fun idOf(x: CircleItem): String = "$ITEM_PREFIX${x.circle}:${x.author}:${x.post}"
    fun find(id: String): CircleItem? = (circles.rides() + circles.mutualRides() + circles.notes()).firstOrNull { idOf(it) == id }
    fun seen(x: CircleItem) {
        scope.launch { circles.markSeen(x) }
    }

    /** Someone's reaction; the one the rider gave already takes it back. */
    fun react(x: CircleItem, react: String) = act {
        val mine = circles.reactions()[x.coordinate].orEmpty().firstOrNull { it.author == getPubkey() }?.answer
        circles.react(x, if (mine == react) "none" else react)
    }

    fun comment(x: CircleItem, text: String, mentions: List<String>) = act { circles.addComment(x, text, mentions) }
    fun removeComment(c: CircleComment) = act { circles.removeComment(c.id) }

    /** Takes a post of the rider's own back, and a group ride out of their calendar. */
    fun takeBack(x: CircleItem) = act("share.takenBack") {
        circles.takeBack(x)
        if (x is CircleNote && x.ride != null) host.dropGroupRide(idOf(x))
    }

    fun pin(n: CircleNote, on: Boolean) = act(if (on) "cpost.pinned" else "cpost.unpinned") { circles.edit(n, pinned = on) }

    suspend fun post(circle: String, text: String, photos: List<PhotoUpload>, announce: Boolean, mentions: List<String>): Result<Unit> = attempt {
        circles.post(circle, text, photos, announce, mentions = mentions)
        say("cpost.sent")
    }

    /** A group ride for the circle; the organiser's calendar has it too. */
    suspend fun postRide(circle: String, title: String, startAt: Long, place: String, text: String, route: PickedRoute?, mentions: List<String>): Result<Unit> = attempt {
        val file = route?.let {
            RouteUpload(it.bytes, it.format, it.route.name, it.route.distanceM.toDouble(), it.route.climbM?.toDouble())
        }
        val made = circles.post(circle, text, ride = GroupRideDraft(title, startAt, place, file), mentions = mentions)
        attempt { plan(made, route?.route) }
        say("cgroup.sent")
    }

    suspend fun edit(n: CircleNote, text: String, ride: GroupRideDraft?, keep: List<String>, add: List<PhotoUpload>, mentions: List<String>): Result<Unit> = attempt {
        val made = circles.edit(
            n, text = text, ride = ride, mentions = mentions,
            // Photos only when they changed: some taken away, or new ones.
            keepPhotos = keep.takeIf { add.isNotEmpty() || keep.size != n.pictures.size }, addPhotos = add,
        )
        val was = n.ride
        if (was != null && ride != null && (ride.startAt != was.startAt || ride.title != was.title || ride.place != was.place)) attempt { replan(made) }
        say("cpost.saved")
    }

    /** A route file the rider picked: its format and figures; null when it can't be read. */
    fun readRoute(name: String, bytes: ByteArray): PickedRoute? {
        val route = runCatching { EventRouteCodec.routeFromFile(bytes, name) }.getOrNull()?.takeIf { it.distanceM > 0 }
        if (route == null) {
            say("cgroup.badRoute")
            return null
        }
        val isFit = name.endsWith(".fit", ignoreCase = true) || (bytes.size > 12 && bytes.copyOfRange(8, 12).decodeToString() == ".FIT")
        val format = when {
            isFit -> "fit"
            Regex("<TrainingCenterDatabase[\\s>]").containsMatchIn(bytes.decodeToString(0, minOf(bytes.size, 2000))) -> "tcx"
            else -> "gpx"
        }
        return PickedRoute(name, bytes, format, route)
    }

    // --- group rides ------------------------------------------------------------------------------

    /** Who comes (the organiser unless they said no) and the rider's own answer. */
    fun goingTo(n: CircleNote): GroupRiders {
        val answers = circles.rsvps()[n.coordinate].orEmpty()
        val going = buildList {
            if (answers.none { it.author == n.author && it.answer == "no" }) add(n.who)
            answers.filter { it.answer == "going" && it.author != n.author }.forEach { add(it.who) }
        }
        val own = answers.firstOrNull { it.author == getPubkey() && it.answer != "joined" }?.answer
        return GroupRiders(going, own ?: if (circles.isMine(n)) "going" else null)
    }

    /** The answer goes to the circle, the ride in or out of the calendar. */
    fun answer(n: CircleNote, going: Boolean) = act(if (going) "cgroup.inCalendar" else "cgroup.notGoingSaid") {
        circles.rsvp(n, if (going) "going" else "no")
        if (going) plan(n) else host.dropGroupRide(idOf(n))
    }

    private suspend fun plan(n: CircleNote, known: EventRoute? = null) {
        val r = n.ride ?: return
        val id = idOf(n)
        if (host.hasGroupRide(id)) return
        val event = GoalEventData(
            name = r.title, priority = "C", eventType = "group-ride",
            notes = listOf(dates.time(r.startAt), r.place, circleName(n.circle)).filter { it.isNotBlank() }.joinToString(" · ").take(500),
        )
        host.putGroupRide(id, r.startAt, event.copy(route = known))
        // The route comes after, so a slow server never holds up the calendar.
        if (known == null && r.route != null) {
            scope.launch { routeOf(n)?.let { if (host.hasGroupRide(id)) host.putGroupRide(id, r.startAt, event.copy(route = it)) } }
        }
    }

    private suspend fun replan(n: CircleNote) {
        if (!host.hasGroupRide(idOf(n))) return
        host.dropGroupRide(idOf(n))
        plan(n)
    }

    private suspend fun routeOf(n: CircleNote): EventRoute? {
        val route = n.ride?.route ?: return null
        val read = attempt { EventRouteCodec.routeFromFile(circles.fetchFile(route.sha256, route.key), "route.${route.format}") }.getOrNull() ?: return null
        return read.copy(name = read.name.ifBlank { route.name }, distanceM = route.distanceM, climbM = route.climbM)
    }

    // --- files -----------------------------------------------------------------------------------

    private val files = Mutex()
    private val pictures = LinkedHashMap<String, ImageBitmap>()
    private val tracks = LinkedHashMap<String, List<TrackCoord>>()

    private suspend fun <T : Any> kept(cache: LinkedHashMap<String, T>, max: Int, id: String, load: suspend () -> T?): T? {
        files.withLock { cache[id] }?.let { return it }
        val made = attempt { load() }.getOrNull() ?: return null
        files.withLock {
            cache[id] = made
            while (cache.size > max) cache.remove(cache.keys.first())
        }
        return made
    }

    /** A photo from a post, decrypted; null when it can't be fetched. */
    suspend fun picture(sha256: String, key: String): ImageBitmap? = kept(pictures, PICTURES_MAX, sha256) { circles.fetchFile(sha256, key).decodeToImageBitmap() }

    fun avatarOf(author: String) = circles.avatarOf(author)

    fun hasTrack(x: CircleItem): Boolean = when (x) {
        is CircleRide -> x.file != null
        is CircleNote -> x.ride?.route != null || segmentOf(x) != null
    }

    /** The route a tile can draw: a shared ride's file, or a group ride's route. */
    suspend fun trackOf(x: CircleItem): List<TrackCoord>? = when (x) {
        is CircleRide -> x.file?.let { f ->
            kept(tracks, TRACKS_MAX, f.sha256) {
                FitRecords.readRide(circles.fetchFile(f.sha256, f.key)).samples.mapNotNull { s ->
                    val lat = s.lat ?: return@mapNotNull null
                    val lon = s.lon ?: return@mapNotNull null
                    TrackCoord(lat, lon, s.altitude)
                }.let { pts -> pts.filterIndexed { i, _ -> i % (pts.size / TRACK_POINTS + 1) == 0 || i == pts.lastIndex } }
            }
        }
        is CircleNote -> x.ride?.route?.let { r -> kept(tracks, TRACKS_MAX, r.sha256) { routeOf(x)?.let(EventRouteCodec::eventRoutePoints) } } ?: segmentOf(x)?.let { s ->
            // the heights lie spread along the line
            val line = Challenges.decodePolyline(s.polyline!!)
            line.mapIndexed { i, p -> TrackCoord(p.lat, p.lon, s.elevation?.let { e -> e[i * (e.size - 1) / maxOf(1, line.lastIndex)].toDouble() }) }
        }
    }

    private val parsed = HashMap<String, Challenge?>()

    /** The challenge a post carries, checked. */
    private fun challengeIn(n: CircleNote): Challenge? = n.challenge?.let { e -> parsed.getOrPut(e.id) { Challenges.parseChallenge(e) } }

    private fun segmentOf(n: CircleNote): BlockSpec.Segment? = (challengeIn(n)?.spec?.block as? BlockSpec.Segment)?.takeIf { it.polyline != null }

    suspend fun rideFile(x: CircleRide): Result<ByteArray?> = attempt { x.file?.let { circles.fetchFile(it.sha256, it.key) } }

    // --- following -------------------------------------------------------------------------------

    fun followed(): List<fit.daft.protocol.Follow> = follows.list()
    fun myLink(): String {
        val pk = getPubkey()
        return if (pk.isEmpty()) "" else RelayLists.riderLink(pk, getName(), sharing.getEndpoints().relays)
    }

    /** Follows the rider of a link or DAFT.fit ID. Returns whether it was one. */
    fun follow(link: String): Boolean {
        val who = RelayLists.parseRider(link)
        if (who == null || who.pubkey == getPubkey()) {
            say(if (who == null) "follow.bad" else "follow.self")
            return false
        }
        act("follow.followed") { follows.follow(who.pubkey, who.name, who.relays) }
        return true
    }

    fun followMember(m: MemberName) = act("follow.followed") { follows.follow(m.pubkey, m.name.takeIf { it != shortKey(m.pubkey) }.orEmpty()) }
    fun unfollow(pubkey: String) = act { follows.unfollow(pubkey) }

    private val _public = MutableStateFlow<List<WorkoutPost>?>(null)
    val publicRides: StateFlow<List<WorkoutPost>?> = _public.asStateFlow()
    private var publicAt = 0L
    private var publicFor = emptySet<String>()

    /** The public rides of the riders followed; asked at most once a minute, or when who is followed changed. */
    suspend fun loadPublic() {
        val who = followed().map { it.pubkey }.toSet()
        if (who == publicFor && nowMs() - publicAt < 60_000L) return
        publicFor = who
        publicAt = nowMs()
        attempt { posts.fetchFeed(PUBLIC_MAX) }.onSuccess { _public.value = it }.onFailure { if (_public.value == null) _public.value = emptyList() }
    }

    fun following(public: List<WorkoutPost>): List<FollowingItem> {
        val who = followed().associate { it.pubkey to it.label.ifBlank { shortKey(it.pubkey) } }
        return (public.filter { it.pubkey in who }.map { FollowingItem.Public(it, who.getValue(it.pubkey)) } + circles.mutualRides().map { FollowingItem.Mutual(it) })
            .sortedByDescending { it.at }
    }

    // --- what the rider shared -------------------------------------------------------------------

    /** Ride id to who it went to: public, mutual followers, then circles. */
    fun sharedIndex(): Map<String, List<SharedTo>> {
        val out = LinkedHashMap<String, MutableList<SharedTo>>()
        val public = SharedTo(PUBLIC, SharedTo.Kind.PUBLIC, t("share.public", emptyMap()), t("share.audience.public", emptyMap()))
        posts.posts().forEach { out.getOrPut(it.rideId) { ArrayList() } += public }
        for (p in circles.posts()) {
            val c = circles.get(p.circle)?.takeIf { it.isActive } ?: continue
            val to = if (c.hidden != null) {
                SharedTo("circle:${c.id}", SharedTo.Kind.MUTUAL, t("follow.mutualAudience", emptyMap()), t("follow.mutual", emptyMap()))
            } else {
                SharedTo("circle:${c.id}", SharedTo.Kind.CIRCLE, c.name, c.name)
            }
            out.getOrPut(p.rideId) { ArrayList() }.let { list -> if (list.none { it.key == to.key }) list += to }
        }
        return out.mapValues { (_, v) -> v.sortedBy { it.kind } }
    }

    fun sharedAudiences(): List<SharedAudience> {
        val by = LinkedHashMap<String, Pair<SharedTo, MutableList<String>>>()
        for ((ride, list) in sharedIndex()) for (to in list) by.getOrPut(to.key) { to to ArrayList() }.second += ride
        return by.values.map { SharedAudience(it.first, it.second) }.sortedWith(compareBy({ it.to.kind }, { it.to.name }))
    }

    /** Progress of sharing or taking back many rides, by the part of the page it belongs to. */
    private val _progress = MutableStateFlow<Map<String, String>>(emptyMap())
    val progress: StateFlow<Map<String, String>> = _progress.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun note(part: String, key: String, vararg params: Pair<String, Any>) =
        _progress.update { it + (part to t(key, params.associate { p -> p.first to p.second.toString() })) }

    private fun many(part: String, block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            try {
                attempt(block).onFailure { e -> _progress.update { it + (part to (e.message ?: e.toString())) } }
            } finally {
                _busy.value = false
                changed()
            }
        }
    }

    fun mutualCount(): Int = circles.mutuals().size
    fun defaultAudience(): String = posts.getSettings().defaultAudience

    /** Shares the rider's earlier rides, newest first; rides already shared with that audience are skipped. */
    fun shareEarlier(mutual: Boolean, days: Int?, gapMs: Long = GAP_MS) = many(EARLIER) {
        val circle = if (mutual) circles.mutualId() else null
        if (circle != null) circles.reconcileMutual()
        val done = if (circle != null) circles.posts().filter { it.circle == circle }.map { it.rideId }.toSet() else posts.posts().map { it.rideId }.toSet()
        val from = days?.let { nowMs() - it * 86_400_000L } ?: 0L
        val all = host.rides().filter { it.second >= from }
        val todo = all.filter { it.first !in done }.take(EARLIER_MAX)
        val withFile = if (circle != null) circles.categoriesOf(circle).file else posts.getSettings().categories.public.file
        var shared = 0
        var failed = 0
        note(EARLIER, "follow.earlierBusy", "done" to 0, "total" to todo.size)
        for ((id, _) in todo) {
            if (shared + failed > 0) delay(gapMs)
            attempt { shareOne(id, circle, withFile, null, null, null) }.onSuccess { shared++ }.onFailure { failed++ }
            note(EARLIER, "follow.earlierBusy", "done" to shared + failed, "total" to todo.size)
        }
        note(EARLIER, "follow.earlierDone", "shared" to shared, "skipped" to all.count { it.first in done }, "failed" to failed)
    }

    /** Takes back every ride shared with one audience. */
    fun takeBackAll(key: String, gapMs: Long = GAP_MS) = many(SHARED) {
        val rides = sharedAudiences().firstOrNull { it.to.key == key }?.rides.orEmpty()
        var done = 0
        var failed = 0
        note(SHARED, "follow.takingBack", "done" to 0, "total" to rides.size)
        for (id in rides) {
            if (done + failed > 0) delay(gapMs)
            if (attempt { unshareOne(id, key) }.getOrDefault(false)) done++ else failed++
            note(SHARED, "follow.takingBack", "done" to done + failed, "total" to rides.size)
        }
        note(SHARED, "follow.tookBack", "done" to done, "failed" to failed)
    }

    private suspend fun unshareOne(rideId: String, key: String): Boolean =
        if (key == PUBLIC) posts.unshare(rideId) else circles.unshare(key.removePrefix("circle:"), rideId)

    fun unshare(rideId: String, key: String) = act("share.takenBack") { unshareOne(rideId, key) }

    /** Shares one ride of this device; true when it still waits for the rider's server. */
    private suspend fun shareOne(
        rideId: String,
        circle: String?,
        withFile: Boolean,
        categories: Map<String, Boolean>?,
        photos: List<PhotoUpload>?,
        known: RideForShare?,
    ): Boolean {
        val r = known ?: host.loadRide(rideId) ?: error(t("share.hintNoFile", emptyMap()))
        if (circle == null) return posts.sharePublic(rideId, r.ride, r.samples, withFile, categories).published.waiting
        if (circle == circles.mutualId()) circles.reconcileMutual()
        return circles.share(
            circle, rideId, r.ride, r.samples, withFile, claimFor(rideId), r.workout, r.ftp, categories, photos?.takeIf { it.isNotEmpty() },
        ).waiting
    }

    /** Someone named the rider: the app may also show it as a system notification. */
    var onMentions: suspend (List<CircleMention>) -> Unit = {}

    /** Posts others edited: a challenge's new version is kept. */
    var onEdited: suspend (List<CircleNote>) -> Unit = {}

    /** A challenge claimed for a ride goes with it, so members can witness it. */
    var claimFor: (String) -> fit.daft.sync.social.CircleClaim? = { null }

    /** What the Share dialog of a ride starts with; null when there is nothing to open. */
    suspend fun shareDraft(rideId: String): ShareDraft? {
        val phone = host.isPhoneRide(rideId)
        if (phone && !host.canAskPhone()) {
            say("share.phoneNoScope")
            return null
        }
        val ride = if (phone) null else attempt { host.loadRide(rideId) }.getOrNull()
        val mutual = "circle:${circles.mutualId()}"
        val audiences = buildList {
            add(ShareAudience(PUBLIC, t("share.public", emptyMap())))
            add(ShareAudience(mutual, "${t("follow.mutualAudience", emptyMap())} (${mutualCount()})"))
            active().forEach { add(ShareAudience("circle:${it.id}", it.name)) }
        }
        val last = kv.getItem(LAST_KEY)?.let { runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty()
            .filter { k -> audiences.any { it.key == k } }
        val start = last.ifEmpty {
            when (posts.getSettings().defaultAudience) {
                "mutual" -> listOf(mutual)
                "public" -> listOf(PUBLIC)
                "circle" -> active().map { "circle:${it.id}" }
                else -> emptyList()
            }
        }
        return ShareDraft(
            rideId = rideId,
            ride = ride,
            onPhone = phone,
            noServer = !phone && sharing.getEndpoints().relays.isEmpty(),
            audiences = audiences,
            start = start.toSet(),
            shared = if (phone) emptyList() else sharedIndex()[rideId].orEmpty(),
            settings = posts.getSettings(),
            own = audiences.associate { a ->
                a.key to (if (a.key == PUBLIC) posts.getSettings().categories.public else circles.categoriesOf(a.key.removePrefix("circle:"))).toMap()
            },
        )
    }

    /** Shares with everyone chosen, one after the other: each circle's copy has its own key. */
    suspend fun share(draft: ShareDraft, to: List<String>, set: Map<String, Boolean>, photos: List<PhotoUpload>) {
        kv.setItem(LAST_KEY, Json.encodeToString(to))
        val results = ArrayList<String>()
        val failed = ArrayList<String>()
        for (key in to) {
            val cats = draft.switchesFor(key, set)
            val circle = key.takeIf { it != PUBLIC }?.removePrefix("circle:")
            val withFile = cats["file"] == true
            attempt {
                if (draft.onPhone) {
                    host.askPhone(draft.rideId, circle, withFile)
                    "asked"
                } else if (shareOne(draft.rideId, circle, withFile, cats, photos, draft.ride)) {
                    "waiting"
                } else {
                    "shared"
                }
            }.onSuccess { results += it }
                .onFailure { e -> failed += "${draft.audiences.first { it.key == key }.name}: ${e.message}" }
        }
        if (failed.isNotEmpty()) say("share.failedFor", "what" to failed.joinToString("; "))
        if (results.isNotEmpty()) {
            val one = results.distinct().singleOrNull() ?: "waiting"
            if (results.size > 1 && one == "shared") say("share.result.sharedMany", "n" to results.size) else say("share.result.$one")
        }
        changed()
    }

    /** A paired computer asked for this ride to be shared, and the rider said yes here. */
    suspend fun shareForComputer(rideId: String, circle: String?, withFile: Boolean): Result<Unit> = attempt {
        say(if (shareOne(rideId, circle, withFile, null, null, null)) "share.result.waiting" else "share.result.shared")
        changed()
    }

    // --- live ------------------------------------------------------------------------------------

    val liveRiders: StateFlow<List<LiveRider>> = beacon.riders

    fun nameOf(circle: String, pubkey: String): String =
        circles.memberNames(circle).firstOrNull { it.pubkey == pubkey }?.name ?: t("beacon.someone", emptyMap())

    /** Follows the circles' live rides until cancelled; a rider going live is told. */
    suspend fun followLive(onWentLive: (LiveRider) -> Unit = {}) = beacon.follow { r ->
        say("beacon.banner", "name" to nameOf(r.circle, r.rider), "circle" to circleName(r.circle))
        onWentLive(r)
    }

    companion object {
        const val ALL: String = "all"
        const val PUBLIC: String = "public"
        const val EARLIER: String = "earlier"
        const val SHARED: String = "shared"
        const val ITEM_PREFIX: String = "circle:"
        // The web app's keys.
        const val PREFS_KEY: String = "circlePrefs"
        const val VIEW_KEY: String = "feed:view"
        const val CIRCLE_KEY: String = "feed:circle"
        const val SHARED_KEY: String = "feed:shared"
        const val LAST_KEY: String = "daft.share.lastTo"
        private const val AHEAD_MS = 3 * 3_600_000L
        private const val EARLIER_MAX = 50
        private const val GAP_MS = 1500L
        private const val PUBLIC_MAX = 30
        private const val PICTURES_MAX = 40
        private const val TRACKS_MAX = 40
        private const val TRACK_POINTS = 400
    }
}

/** A route file picked for a group ride. */
class PickedRoute(val fileName: String, val bytes: ByteArray, val format: String, val route: EventRoute)
