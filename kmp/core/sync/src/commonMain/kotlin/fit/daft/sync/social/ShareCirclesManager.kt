package fit.daft.sync.social

import fit.daft.protocol.Challenge
import fit.daft.protocol.Challenges
import fit.daft.protocol.CircleMessage
import fit.daft.protocol.CirclePostFile
import fit.daft.protocol.CircleRules
import fit.daft.protocol.Circles
import fit.daft.protocol.CategorySwitches
import fit.daft.protocol.Follower
import fit.daft.protocol.LiveCircleInfo
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.OpenedCirclePost
import fit.daft.protocol.ParsedCircleFile
import fit.daft.protocol.ParsedCircleRoute
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.RedactedRide
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.SharedSummary
import fit.daft.protocol.UnwrappedCircleMessage
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.fit.FitWorkoutInput
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.relay.PublishedShareResult
import fit.daft.sync.relay.SharingController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.max

/**
 * Training circles: create one, invite, approve, share encrypted rides, post, comment, react,
 * remove or leave, and read what the circle posts.
 *
 * The owner runs the circle: only they invite, approve, remove and hand out keys, and every change
 * of members makes a new epoch key. Circle records carry no keys; epoch keys and invite codes are
 * kept per circle, sealed to the rider, and never logged or synced. What was read last is kept
 * sealed too, so it is there offline.
 *
 * Mutual follows: each rider has one hidden circle whose members are the riders they follow who
 * follow them back. Follow and unfollow notices travel gift-wrapped, so relays never see who
 * follows whom. Its key goes to each mutual with only the owner and them as members, so mutuals
 * never learn of each other.
 *
 * Mandatory invariant: [share] always passes rides through [SharePrivacy.redactForShare] before
 * encrypting or publishing anything.
 *
 * Every change runs on one thread at a time ([confined]), as in the web app, so a read followed by
 * a write is never split by another one.
 *
 * Ported from `src/daft-backend/share-circles.js`; the vault keys and shapes are the same.
 */
class ShareCirclesManager(
    private val sharing: SharingController,
    private val storage: VaultKeyValue,
    private val getSecretKey: () -> ByteArray,
    private val getPubkey: () -> String,
    private val getSettings: () -> ShareSettings,
    private val getName: () -> String = { "" },
    private val getFollows: () -> List<String> = { emptyList() },
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
    private val onWitness: suspend (WitnessMark) -> Unit = {},
    /** A rider made this one their coach, or stopped. */
    private val onCoach: suspend (from: String, CircleMessage) -> Unit = { _, _ -> },
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val confined = dispatcher.limitedParallelism(1)
    /** The inbox and the member changes that follow from it: one after the other. */
    private val members = Mutex()
    private val reading = Mutex()

    private val _changes = MutableStateFlow(0)
    /** Goes up on every change, for the screens. */
    val changes: StateFlow<Int> = _changes.asStateFlow()
    private fun changed() = _changes.update { it + 1 }

    private val circlesCell = RiderCell(storage, CIRCLES_KEY, ListSerializer(CircleRecord.serializer()), emptyList())
    private val invitesCell = RiderCell(storage, INVITES_KEY, ListSerializer(ReceivedInvite.serializer()), emptyList())
    private val postsCell = RiderCell(storage, POSTS_KEY, ListSerializer(SharedPost.serializer()), emptyList())
    private val inboxCell = RiderCell(storage, INBOX_KEY, CircleInbox.serializer(), CircleInbox())
    private val followersCell = RiderCell(storage, FOLLOWERS_KEY, MapSerializer(String.serializer(), Follower.serializer()), emptyMap())
    private val myProfileCell = RiderCell(storage, MY_PROFILE_KEY, MapSerializer(String.serializer(), String.serializer()), emptyMap())

    private fun <T> sealed(key: String, item: kotlinx.serialization.KSerializer<T>) = SealedList(storage, key, item, getPubkey, getSecretKey)
    private val ridesList = sealed(RIDES_KEY, CircleRide.serializer())
    private val notesList = sealed(NOTES_KEY, CircleNote.serializer())
    private val commentsList = sealed(COMMENTS_KEY, CircleComment.serializer())
    private val profilesList = sealed(PROFILES_KEY, CircleProfile.serializer())
    private val updatedList = sealed(UPDATED_KEY, String.serializer())
    private val mentionedList = sealed(MENTIONED_KEY, String.serializer())

    private val keysCache = MutableStateFlow<Map<String, Triple<String, String, CircleKeys>>>(emptyMap())

    /** Taken back or deleted here since the app started: a relay may still return it. */
    private val withdrawn = HashSet<String>()
    private var untold = emptyList<CircleNote>()
    private var untoldMentions = emptyList<CircleMention>()

    private fun nowS() = nowMs() / 1000L
    private fun me() = getPubkey()
    private fun myName() = getName().trim().take(NAME_MAX)

    private inline fun <R> withKey(block: (ByteArray) -> R): R {
        val sk = getSecretKey()
        return try {
            block(sk)
        } finally {
            sk.fill(0)
        }
    }

    // --- circles ---------------------------------------------------------------------------------

    private fun all(): List<CircleRecord> = circlesCell.get()

    /** The circles the rider sees and manages: never the hidden mutual one. */
    fun list(): List<CircleRecord> = all().filter { it.hidden == null }

    fun get(id: String): CircleRecord? = all().firstOrNull { it.id == id }

    private fun manageable(id: String): CircleRecord? {
        val c = get(id)
        if (c?.hidden != null) throw ShareException("Not a circle you manage")
        return c
    }

    private fun owned(id: String, refusal: String): CircleRecord =
        manageable(id)?.takeIf { it.isOwner } ?: throw ShareException(refusal)

    private fun save(circle: CircleRecord): CircleRecord {
        circlesCell.set(all().filter { it.id != circle.id } + circle)
        changed()
        return circle
    }

    private fun keysOf(id: String): CircleKeys {
        val raw = storage.getItem(KEYS_PREFIX + id) ?: return CircleKeys()
        val pk = me()
        keysCache.value[id]?.let { (r, p, v) -> if (r == raw && p == pk) return v }
        val keys = runCatching {
            withKey { sk -> socialJson.decodeFromString(CircleKeys.serializer(), Circles.openForSelf(raw, sk)) }
        }.getOrNull() ?: return CircleKeys()
        keysCache.update { it + (id to Triple(raw, pk, keys)) }
        return keys
    }

    private fun saveKeys(id: String, keys: CircleKeys) {
        val order = keys.order.takeLast(MAX_EPOCHS)
        val clean = keys.copy(order = order, epochs = keys.epochs.filterKeys { it in order })
        val sealed = withKey { sk -> Circles.sealForSelf(socialJson.encodeToString(CircleKeys.serializer(), clean), sk) }
        storage.setItem(KEYS_PREFIX + id, sealed)
        keysCache.update { it + (id to Triple(sealed, me(), clean)) }
    }

    internal fun keyFor(circle: String, epoch: String): String? = keysOf(circle).epochs[epoch]

    private class ActiveKey(val circle: CircleRecord, val epoch: String, val key: String)

    private fun activeKey(id: String): ActiveKey {
        val c = get(id)
        val epoch = c?.epoch
        if (c == null || !c.isActive || epoch == null) throw ShareException("Not an active member of this circle")
        return ActiveKey(c, epoch, keyFor(id, epoch) ?: throw ShareException("No key for this circle yet"))
    }

    /** An active circle's current epoch, its key and who is in it now, for the Live Beacon. */
    fun liveKeyOf(id: String): LiveCircleInfo? {
        val c = get(id)?.takeIf { it.isActive } ?: return null
        val epoch = c.epoch ?: return null
        val key = keyFor(c.id, epoch) ?: return null
        return LiveCircleInfo(c.id, epoch, key, (listOf(c.owner) + c.memberKeys).distinct(), coach = rulesOf(c).live == "coach")
    }

    /** Every active circle's live key, for following their beacons. */
    fun liveKeys(): List<LiveCircleInfo> = list().mapNotNull { liveKeyOf(it.id) }

    /** Where a mutual follower puts what they share: their hidden circle, while both follow. */
    internal fun mutualCircleOf(pubkey: String): String? =
        if (isMutual(pubkey)) theirMutual(pubkey)?.takeIf { it.isActive }?.id else null

    internal suspend fun send(msg: CircleMessage, to: String) {
        if (to == me()) return
        sharing.publishSigned(withKey { sk -> Circles.wrapCircleMessage(msg, sk, to, nowS()) })
    }

    /** New epoch key, sent to every member (owner only). */
    private suspend fun rotate(circle: CircleRecord) {
        val epoch = Circles.newEpochId()
        val key = Circles.newEpochKey()
        val keys = keysOf(circle.id)
        saveKeys(circle.id, keys.copy(epochs = keys.epochs + (epoch to key), order = keys.order + epoch))
        // Later than the one before, also when the clock was set back.
        val at = max(nowMs(), (circle.epochAt ?: 0L) + 1)
        save(circle.copy(epoch = epoch, epochAt = at))
        val members = circle.memberKeys
        val admins = adminsOf(circle).filter { it != circle.owner }
        for (m in members) {
            send(
                CircleMessage.Key(
                    circle = circle.id, name = circle.name, epoch = epoch, key = key,
                    // A mutual circle's key names only the owner and that one rider.
                    members = if (circle.hidden != null) listOf(circle.owner, m) else members,
                    at = at, admins = admins, rules = rulesOf(circle),
                ),
                m,
            )
        }
    }

    private fun rulesOf(c: CircleRecord): CircleRules = c.rules ?: Circles.defaultCircleRules()

    /** The owner and the admins they chose, while members. */
    private fun adminsOf(c: CircleRecord): List<String> =
        listOf(c.owner) + c.admins.orEmpty().filter { it != c.owner && it in c.memberKeys }

    fun rulesOf(id: String): CircleRules = get(id)?.let(::rulesOf) ?: Circles.defaultCircleRules()
    fun adminsOf(id: String): List<String> = get(id)?.let(::adminsOf).orEmpty()

    /**
     * Whether a rider may post this in a circle: "announce", "rides" (group rides) or "challenges".
     * Checked by every member's app when a post arrives.
     */
    fun may(id: String, pubkey: String, what: String): Boolean {
        val c = get(id) ?: return false
        if (pubkey !in c.memberKeys) return false
        val rules = rulesOf(c)
        val who = when (what) {
            "announce" -> rules.announce
            "rides" -> rules.rides
            else -> rules.challenges
        }
        return who == "all" || pubkey in adminsOf(c)
    }

    /** Whether this rider may post it there. */
    fun mayI(id: String, what: String): Boolean = may(id, me(), what)

    /** Owner: sends admins and rules to every member; no new key. */
    private suspend fun sendRules(c: CircleRecord) {
        val at = max(nowMs(), (c.rulesAt ?: 0L) + 1)
        val saved = save(c.copy(rulesAt = at))
        val msg = CircleMessage.RulesUpdate(c.id, adminsOf(saved).filter { it != c.owner }, rulesOf(saved), at)
        for (m in saved.memberKeys) send(msg, m)
    }

    /** One change of members or keys at a time, on the confined thread. */
    private suspend fun <T> membership(block: suspend () -> T): T = members.withLock { withContext(confined) { block() } }

    suspend fun setAdmin(id: String, pubkey: String, on: Boolean): Unit = membership {
        val c = owned(id, "Only the circle owner can choose admins")
        if (pubkey == c.owner) return@membership
        if (on && pubkey !in c.memberKeys) throw ShareException("Not a member of this circle")
        val admins = c.admins.orEmpty().filter { it != pubkey }
        sendRules(c.copy(admins = if (on) admins + pubkey else admins))
    }

    /** Owner: who may post what, and how the circle follows live rides. */
    suspend fun setRules(id: String, change: (CircleRules) -> CircleRules): Unit = membership {
        val c = owned(id, "Only the circle owner can change this")
        sendRules(c.copy(rules = change(rulesOf(c))))
    }

    /** [mutual]: who accepts an invite waits until the owner approves. */
    suspend fun create(name: String, mutual: Boolean = true): CircleRecord = membership {
        val circle = save(
            CircleRecord(
                id = Circles.newCircleId(), name = name.trim().take(60).ifEmpty { "Training circle" }, owner = me(), role = "owner",
                status = "active", mutual = mutual, members = listOf(CircleMember(me(), "member", nowMs())), createdAt = nowMs(),
            ),
        )
        saveKeys(circle.id, keysOf(circle.id).copy(code = Circles.newCircleId()))
        rotate(circle)
        get(circle.id)!!
    }

    /** What an invite carries. Owner only. */
    private fun invitation(id: String): ReceivedInvite {
        val c = owned(id, "Only the circle owner can invite")
        val code = keysOf(id).code ?: throw ShareException("Circle has no invite code")
        return ReceivedInvite(c.id, c.owner, c.name, code, c.mutual)
    }

    /** The link (and QR code) that invites to a circle, with the owner's relays. */
    fun inviteUrl(id: String): String {
        val i = invitation(id)
        return Circles.circleInviteUrl(i.circle, i.owner, i.name, i.code, i.mutual, sharing.getEndpoints().relays)
    }

    /** Sends an invite straight to one rider. */
    suspend fun invite(id: String, pubkey: String): Unit = withContext(confined) {
        if (!ProtocolValidation.isPubkeyHex(pubkey)) throw ShareException("Not a rider key")
        val i = invitation(id)
        send(CircleMessage.Invite(i.circle, i.name, i.code, i.mutual), pubkey)
    }

    /** Invites received and not yet answered. */
    fun invites(): List<ReceivedInvite> = invitesCell.get()

    /** Accepts an invite, from a link or one received: the owner hears of it. */
    suspend fun accept(inv: ReceivedInvite): CircleRecord = membership {
        if (!ProtocolValidation.isPubkeyHex(inv.owner) || !ProtocolValidation.isHex32(inv.circle) || !ProtocolValidation.isHex32(inv.code)) {
            throw ShareException("Not a circle invite")
        }
        manageable(inv.circle)?.takeIf { it.isActive }?.let { return@membership it }
        val circle = save(
            CircleRecord(
                id = inv.circle, name = inv.name.take(60), owner = inv.owner, role = "member", status = "joining",
                mutual = inv.mutual, createdAt = nowMs(),
            ),
        )
        invitesCell.set(invites().filter { it.circle != inv.circle })
        send(CircleMessage.Accept(inv.circle, inv.code), inv.owner)
        circle
    }

    suspend fun decline(circle: String): Unit = withContext(confined) {
        invitesCell.set(invites().filter { it.circle != circle })
        changed()
    }

    /** Owner: lets a pending rider in. */
    suspend fun approve(id: String, pubkey: String): Unit = membership { letIn(id, pubkey) }

    private suspend fun letIn(id: String, pubkey: String) {
        val c = owned(id, "Only the circle owner can approve")
        if (pubkey !in c.pendingKeys) throw ShareException("Nobody waiting with that key")
        if (c.memberKeys.size >= Circles.CIRCLE_MAX_MEMBERS) throw ShareException("The circle is full")
        rotate(save(c.withMember(pubkey, "member")))
    }

    private fun CircleRecord.withMember(pubkey: String, status: String): CircleRecord =
        copy(members = members.map { if (it.pubkey == pubkey) CircleMember(pubkey, status, nowMs()) else it })

    /** Owner: takes a rider out; the next key leaves them out. */
    suspend fun remove(id: String, pubkey: String): Unit = membership {
        val c = owned(id, "Only the circle owner can remove")
        val was = c.members.firstOrNull { it.pubkey == pubkey && it.status != "removed" } ?: return@membership
        if (pubkey == c.owner) return@membership
        val saved = save(c.withMember(pubkey, "removed"))
        if (was.isMember) {
            send(CircleMessage.Removed(id), pubkey)
            rotate(saved)
        }
    }

    /** Member: leaves; the owner makes a new key without them. */
    suspend fun leave(id: String): Unit = membership {
        val c = manageable(id)?.takeIf { !it.isOwner } ?: throw ShareException("Only a member can leave")
        save(c.copy(status = "left"))
        send(CircleMessage.Leave(id), c.owner)
    }

    /** What a circle gets: its own switches, else those of the share settings. */
    fun categoriesOf(id: String): CategorySwitches {
        val c = get(id)
        val base = if (c?.hidden != null) getSettings().categories.mutual else getSettings().categories.circle
        return c?.categories?.let { switchesOf(it, base) } ?: base
    }

    /** Per-circle switches laid over what it has now; null goes back to the share settings. */
    suspend fun setCategories(id: String, categories: Map<String, Boolean>?): Unit = withContext(confined) {
        val c = get(id) ?: throw ShareException("No such circle")
        save(c.copy(categories = categories?.let { switchesOf(it, categoriesOf(id)).toMap() }))
    }

    // --- mutual follows ------------------------------------------------------------------------

    /** Who told the rider they follow them. */
    fun followers(): Map<String, Follower> = followersCell.get()

    private fun saveFollowers(f: Map<String, Follower>) =
        followersCell.set(f.entries.sortedByDescending { it.value.at }.take(MUTUALS_MAX).associate { it.key to it.value })

    /** The rider's hidden mutual circle id, made once. */
    fun mutualId(): String =
        storage.getItem(MUTUAL_KEY)?.takeIf { ProtocolValidation.isHex32(it) } ?: Circles.newCircleId().also { storage.setItem(MUTUAL_KEY, it) }

    private fun mutualCircle(): CircleRecord {
        val id = mutualId()
        get(id)?.takeIf { it.isOwner }?.let { return it }
        return save(
            CircleRecord(
                id = id, name = "", owner = me(), role = "owner", status = "active", hidden = "mutual", mutual = false,
                members = listOf(CircleMember(me(), "member", nowMs())), createdAt = nowMs(),
            ),
        )
    }

    fun isMutual(pubkey: String): Boolean = pubkey in getFollows() && followers()[pubkey]?.on == true

    /** Riders the rider follows who follow them back. */
    fun mutuals(): List<String> = getFollows().distinct().filter { followers()[it]?.on == true }.take(MUTUALS_MAX)

    /**
     * Makes the hidden circle hold exactly the mutual follows. A new key only when that set changed,
     * or this device has no key yet.
     */
    private suspend fun reconcile() {
        val c = mutualCircle()
        val want = mutuals()
        val have = c.memberKeys.filter { it != me() }
        val epoch = c.epoch
        if (want.toSet() == have.toSet() && epoch != null && keyFor(c.id, epoch) != null) return
        val was = c.members.filter { it.isMember }.associateBy { it.pubkey }
        rotate(save(c.copy(members = (listOf(me()) + want).map { was[it] ?: CircleMember(it, "member", nowMs()) })))
    }

    suspend fun reconcileMutual(): Unit = membership { reconcile() }

    /** The rider started following someone: tells them privately, and updates the mutual circle. */
    suspend fun followed(pubkey: String): Unit = membership {
        if (!ProtocolValidation.isPubkeyHex(pubkey) || pubkey == me()) throw ShareException("Not a rider key")
        // Their hidden circle, left when the rider unfollowed before: its next key is welcome again.
        theirMutual(pubkey)?.takeIf { !it.isActive }?.let { save(it.copy(status = "joining")) }
        send(CircleMessage.FollowToggle("follow", mutualId(), nowMs()), pubkey)
        reconcile()
    }

    /** The rider stopped following someone: tells them privately; a new key leaves them out at once. */
    suspend fun unfollowed(pubkey: String): Unit = membership {
        if (!ProtocolValidation.isPubkeyHex(pubkey)) throw ShareException("Not a rider key")
        theirMutual(pubkey)?.let { save(it.copy(status = "left")) }
        send(CircleMessage.FollowToggle("unfollow", mutualId(), nowMs()), pubkey)
        reconcile()
    }

    private fun theirMutual(pubkey: String): CircleRecord? =
        followers()[pubkey]?.circle?.let(::get)?.takeIf { it.hidden != null && it.owner == pubkey }

    /** Followers from the rider's private list (another device): the newest per rider counts. */
    suspend fun mergeFollowers(theirs: Map<String, Follower>): Unit = membership {
        val mine = followers()
        val newer = theirs.filter { (pk, f) -> ProtocolValidation.isPubkeyHex(pk) && (mine[pk]?.at ?: 0L) < f.at }
        if (newer.isNotEmpty()) saveFollowers(mine + newer)
    }

    /** Takes on the mutual circle id another device made first, so followers' notices keep pointing at it. */
    suspend fun adoptMutual(id: String): Unit = membership {
        val old = storage.getItem(MUTUAL_KEY)
        if (!ProtocolValidation.isHex32(id) || id == old) return@membership
        circlesCell.set(all().filter { !(it.id == old && it.hidden != null && it.isOwner) })
        storage.setItem(MUTUAL_KEY, id)
    }

    // --- the inbox -----------------------------------------------------------------------------

    private suspend fun handle(m: UnwrappedCircleMessage) {
        val from = m.from
        val msg = m.msg
        if (msg is CircleMessage.Coach || msg is CircleMessage.CoachEnd) {
            if (from != me()) onCoach(from, msg)
            return
        }
        var c = get(msg.circle)
        // A hidden mutual circle only takes keys.
        if (c?.hidden != null && msg !is CircleMessage.Key && msg !is CircleMessage.FollowToggle) return
        when (msg) {
            is CircleMessage.FollowToggle -> {
                if (from == me()) return
                val f = followers()
                val before = f[from]
                // The newest counts, whatever order they arrive in.
                if ((before?.at ?: 0L) >= msg.at) return
                val off = msg.type == "unfollow"
                saveFollowers(f + (from to Follower(msg.circle, msg.at, !off)))
                // They stopped following, or moved to another circle id: their old mutual circle is done.
                for (id in setOfNotNull(before?.circle, msg.circle.takeIf { off })) {
                    val theirs = get(id) ?: continue
                    if (theirs.hidden != null && theirs.owner == from && (off || id != msg.circle)) save(theirs.copy(status = "removed"))
                }
                reconcile()
                changed()
            }
            is CircleMessage.Invite -> {
                if (c?.isActive == true) return
                invitesCell.set(
                    (invites().filter { it.circle != msg.circle } + ReceivedInvite(msg.circle, from, msg.name, msg.code, msg.mutual)).takeLast(MAX_INVITES),
                )
                changed()
            }
            is CircleMessage.Accept -> {
                if (c == null || !c.isOwner || keysOf(c.id).code != msg.code) return
                // Removed stays out; pending or member: nothing new.
                if (c.members.any { it.pubkey == from && it.status != "left" }) return
                save(c.copy(members = c.members.filter { it.pubkey != from } + CircleMember(from, "pending", nowMs())))
                if (!c.mutual) letIn(c.id, from)
            }
            is CircleMessage.Key -> {
                // The first key of a mutual's hidden circle: only from someone the rider follows who said this is theirs.
                if (c == null) {
                    val f = followers()[from]
                    if (f?.on == true && f.circle == msg.circle && from in getFollows()) {
                        c = save(
                            CircleRecord(
                                id = msg.circle, name = "", owner = from, role = "member", status = "joining", hidden = "mutual",
                                mutual = false, createdAt = nowMs(),
                            ),
                        )
                    }
                }
                if (c == null || c.isOwner || from != c.owner || c.status == "left" || me() !in msg.members) return
                val keys = keysOf(c.id)
                if (msg.epoch !in keys.epochs) saveKeys(c.id, keys.copy(epochs = keys.epochs + (msg.epoch to msg.key), order = keys.order + msg.epoch))
                // An older key that came late only opens what was written with it.
                val at = msg.at ?: (m.sentAt * 1000)
                if (at < (c.epochAt ?: 0L)) return
                val withRules = msg.rules != null && at >= (c.rulesAt ?: 0L)
                save(
                    c.copy(
                        name = msg.name.ifEmpty { c.name }, status = "active", epoch = msg.epoch, epochAt = at,
                        admins = if (withRules) msg.admins.orEmpty() else c.admins,
                        rules = if (withRules) msg.rules else c.rules,
                        rulesAt = if (withRules) at else c.rulesAt,
                        members = msg.members.map { CircleMember(it, "member", nowMs()) },
                    ),
                )
            }
            is CircleMessage.RulesUpdate ->
                if (c != null && !c.isOwner && from == c.owner && msg.at >= (c.rulesAt ?: 0L)) {
                    save(c.copy(admins = msg.admins, rules = msg.rules, rulesAt = msg.at))
                }
            is CircleMessage.Leave -> {
                if (c == null || !c.isOwner) return
                val was = c.members.firstOrNull { it.pubkey == from && it.status != "removed" } ?: return
                val saved = save(c.withMember(from, "left"))
                if (was.isMember) rotate(saved)
            }
            is CircleMessage.Removed ->
                if (c != null && !c.isOwner && from == c.owner) {
                    save(c.copy(status = "removed", epochAt = max(c.epochAt ?: 0L, m.sentAt * 1000) + 1))
                }
            is CircleMessage.WitnessMsg ->
                // Only from someone in that circle with the rider, now.
                if (c != null && c.isActive && from in c.memberKeys) onWitness(WitnessMark(msg.circle, from, msg.coordinate, msg.proof, msg.sig))
            is CircleMessage.Coach, is CircleMessage.CoachEnd -> Unit
        }
    }

    /**
     * Reads new gift wraps addressed to the rider and acts on them: invites, accepts, keys, leaving,
     * removal. Returns how many were new.
     */
    suspend fun sync(): Int = reading.withLock {
        withContext(confined) {
            val since = max(0L, inboxCell.get().since - WRAP_SKEW_S)
            val wraps = sharing.query(
                buildJsonObject {
                    put("kinds", kinds(Circles.GIFT_WRAP_KIND))
                    put("#p", strings(listOf(me())))
                    put("since", since)
                },
            )
            var fresh = 0
            // In the order they were sent: a wrap's own time is random (NIP-59). Following someone back sends
            // "I follow you" and the key in the same second, and the key is only taken after the first.
            val seen = inboxCell.get().seen.toSet()
            val news = wraps.filter { it.id !in seen }
                .map { w -> w to withKey { sk -> Circles.unwrapCircleMessage(w, sk) } }
                .sortedWith(compareBy({ it.second?.sentAt ?: 0L }, { if (it.second?.msg is CircleMessage.FollowToggle) 0 else 1 }))
            for ((w, opened) in news) {
                members.withLock {
                    if (opened != null) {
                        handle(opened)
                        fresh++
                    }
                    val box = inboxCell.get()
                    inboxCell.set(box.copy(seen = (box.seen + w.id).takeLast(SEEN_MAX)))
                }
            }
            // Only once a relay sent something: offline, the next check must not skip ahead.
            if (wraps.isNotEmpty()) inboxCell.get().let { inboxCell.set(it.copy(since = max(it.since, nowS()))) }
            fresh
        }
    }

    // --- sharing and posting ---------------------------------------------------------------------

    /** What this device put in circles. */
    fun posts(): List<SharedPost> = postsCell.get()

    private suspend fun upload(sealed: ByteArray, keyB64: String): CirclePostFile =
        sharing.uploadBlob(sealed).let { CirclePostFile(it.url, it.sha256, it.size, keyB64) }

    private suspend fun uploadPhotos(list: List<PhotoUpload>): List<JsonObject> = list.take(Circles.CIRCLE_PHOTOS_MAX).map { p ->
        val sealed = Circles.encryptFile(p.bytes)
        if (sealed.data.size > Circles.CIRCLE_PHOTO_MAX_BYTES) throw ShareException("The photo is too large")
        photoJson(upload(sealed.data, sealed.keyB64), p.w, p.h)
    }

    private fun photoJson(f: CirclePostFile, w: Int, h: Int): JsonObject =
        JsonObject((fileJson(f) as JsonObject) + mapOf("w" to JsonPrimitive(w), "h" to JsonPrimitive(h)))

    private fun fileJson(f: CirclePostFile): JsonElement = socialJson.encodeToJsonElement(CirclePostFile.serializer(), f)

    /** What the rider would share with a circle, without sharing it; [categories] for this ride only. */
    fun preview(circle: String, ride: RideToShare, samples: List<SampleToShare>, categories: Map<String, Boolean>? = null): RedactedRide? {
        val settings = getSettings()
        val own = categoriesOf(circle)
        val cats = categories?.let { switchesOf(it, own) } ?: own
        return SharePrivacy.redactForShare(ride, samples, "circle", settings.copy(categories = settings.categories.copy(circle = cats)))
    }

    /**
     * Shares a ride with a circle: redacted with the circle's switches, encrypted with the current
     * epoch key, the .fit encrypted once. The workout goes along with laps on, the FTP with
     * thresholds on; both with a [claim], so members can grade it again.
     *
     * @param photos replace the ride's; null keeps those it was shared with
     */
    suspend fun share(
        circle: String,
        rideId: String,
        ride: RideToShare,
        samples: List<SampleToShare> = emptyList(),
        withFile: Boolean = false,
        claim: CircleClaim? = null,
        workout: FitWorkoutInput? = null,
        ftp: Double? = null,
        categories: Map<String, Boolean>? = null,
        photos: List<PhotoUpload>? = null,
    ): PublishedShareResult = withContext(confined) {
        val k = activeKey(circle)
        val redacted = preview(circle, ride, samples, categories) ?: throw ShareException("Nothing to share")
        val cats = categoriesOf(circle).let { own -> categories?.let { switchesOf(it, own) } ?: own }
        val file = if (withFile && redacted.samples.isNotEmpty()) {
            val fit = RedactedFit.encode(redacted, workout.takeIf { claim != null || cats.laps }, ftp.takeIf { claim != null || cats.thresholds })
            Circles.encryptFile(fit).let { upload(it.data, it.keyB64) }
        } else {
            null
        }
        val before = posts().firstOrNull { it.circle == circle && it.rideId == rideId }
        val post = before?.post ?: Circles.newCircleId()
        val by = myName()
        val had = allRides().firstOrNull { it.post == post && it.author == me() }?.photos.orEmpty()
        val pics = photos?.let { uploadPhotos(it) } ?: had.map { photoJson(CirclePostFile("", it.sha256, 0, it.key), it.w, it.h) }
        val payload = buildJsonObject {
            put("v", Circles.CIRCLE_POST_VERSION)
            put("summary", socialJson.encodeToJsonElement(SharedSummary.serializer(), redacted.summary))
            put("file", file?.let(::fileJson) ?: JsonNull)
            claim?.let {
                put("claim", socialJson.encodeToJsonElement(CircleClaim.serializer(), it))
            }
            if (by.isNotEmpty()) put("by", by)
            if (pics.isNotEmpty()) put("photos", buildJsonArray { pics.forEach { add(it) } })
        }
        val result = sharing.publish(Circles.buildCirclePost(circle, post, k.epoch, k.key, payload.toString(), nowS()))
        postsCell.set(posts().filter { !(it.circle == circle && it.rideId == rideId) } + SharedPost(rideId, circle, post, result.event.id, file?.sha256))
        val kept = Circles.readCirclePhotos(payload["photos"])
        saveRides(
            allRides().filter { !(it.post == post && it.author == me()) } +
                CircleRide(circle, post, me(), by, result.event.id, result.event.createdAt, redacted.summary, file?.let { ParsedCircleFile(it.sha256, it.key) }, kept, claim),
        )
        changed()
        if (before?.fileSha256 != null && before.fileSha256 != file?.sha256) sharing.removeBlobQuietly(before.fileSha256)
        had.filter { old -> kept.none { it.sha256 == old.sha256 } }.forEach { sharing.removeBlobQuietly(it.sha256) }
        result
    }

    /** Takes a ride back from a circle. */
    suspend fun unshare(circle: String, rideId: String): Boolean = withContext(confined) {
        val p = posts().firstOrNull { it.circle == circle && it.rideId == rideId } ?: return@withContext false
        retract(circle, p.post, me(), p.eventId, p.fileSha256)
        true
    }

    /** Takes back one of the rider's own shared rides or posts, also one shared from another device. */
    suspend fun takeBack(item: CircleItem): Unit = withContext(confined) {
        if (!isMine(item)) throw ShareException("Not your ride")
        val files = when (item) {
            is CircleRide -> listOfNotNull(item.file?.sha256)
            is CircleNote -> listOfNotNull(item.ride?.route?.sha256, item.asset?.sha256)
        } + item.pictures.map { it.sha256 }
        retract(item.circle, item.post, item.author, item.eventId, null)
        files.distinct().forEach { sharing.removeBlobQuietly(it) }
    }

    private suspend fun retract(circle: String, post: String, author: String, eventId: String, file: String?) {
        withdrawn += eventId
        sharing.drop(eventId)
        postsCell.set(posts().filter { !(it.circle == circle && it.post == post) })
        saveRides(allRides().filter { it.eventId != eventId })
        saveNotes(allNotes().filter { it.eventId != eventId })
        changed()
        sharing.publish(
            NostrEventTemplate(
                kind = DELETE_KIND, createdAt = nowS(), content = "Deleted by the rider",
                tags = listOf(
                    listOf("e", eventId), listOf("a", Circles.circlePostCoordinate(circle, post, author)),
                    listOf("k", ShareEndpointRules.CIRCLE_POST_KIND.toString()),
                ),
            ),
        )
        file?.let { sharing.removeBlobQuietly(it) }
    }

    private fun checkRide(title: String, startAt: Long) {
        if (title.isBlank() || startAt <= 0) throw ShareException("A group ride needs a title and a start")
    }

    /** The definition's own file (a segment's track, a workout), sealed for the circle. */
    private suspend fun uploadAsset(bytes: ByteArray): CirclePostFile {
        val sealed = Circles.encryptFile(bytes)
        if (sealed.data.size > Circles.CIRCLE_ROUTE_MAX_BYTES) throw ShareException("The challenge file is too large")
        return upload(sealed.data, sealed.keyB64)
    }

    private fun event(e: NostrEvent): JsonElement = socialJson.encodeToJsonElement(NostrEvent.serializer(), e)

    private fun JsonObjectBuilder.putPhotos(photos: List<JsonObject>) {
        put("photo", photos.firstOrNull() ?: JsonNull)
        if (photos.size > 1) put("photos", buildJsonArray { photos.forEach { add(it) } })
    }

    private suspend fun publishNote(k: ActiveKey, post: String, note: JsonObject): CircleNote {
        val by = myName()
        val payload = buildJsonObject {
            put("v", Circles.CIRCLE_POST_VERSION)
            put("note", note)
            if (by.isNotEmpty()) put("by", by)
        }
        val read = Circles.readCircleNote(note) ?: throw ShareException("Nothing to post")
        val ev = sharing.publish(Circles.buildCirclePost(k.circle.id, post, k.epoch, k.key, payload.toString(), nowS())).event
        return CircleNote.of(k.circle.id, post, me(), by, ev.id, ev.createdAt, read)
    }

    /**
     * Posts a note in a circle: text, photos (made small already) or both; an announcement with
     * [announce], a group ride with [ride], a signed challenge with [challenge], where the circle
     * lets this rider. A group ride's route file goes along encrypted, as the organiser made it.
     */
    suspend fun post(
        circle: String,
        text: String = "",
        photos: List<PhotoUpload> = emptyList(),
        announce: Boolean = false,
        ride: GroupRideDraft? = null,
        challenge: NostrEvent? = null,
        challengeAsset: ByteArray? = null,
        challengeChildren: List<NostrEvent> = emptyList(),
        mentions: List<String> = emptyList(),
    ): CircleNote = withContext(confined) {
        activeKey(circle)
        if (announce && !mayI(circle, "announce")) throw ShareException("Only admins may post announcements here")
        if (ride != null && !mayI(circle, "rides")) throw ShareException("Only admins may invite to group rides here")
        if (challenge != null && !mayI(circle, "challenges")) throw ShareException("Only admins may post challenges here")
        val definition: Challenge? = challenge?.let { Challenges.parseChallenge(it) ?: throw ShareException("Not a valid challenge") }
        val body = text.trim().take(Circles.CIRCLE_NOTE_MAX)
        if (body.isEmpty() && photos.isEmpty() && ride == null && challenge == null) throw ShareException("Nothing to post")
        ride?.let { checkRide(it.title, it.startAt) }
        val files = uploadPhotos(photos)
        val route = ride?.route?.let { r ->
            val sealed = Circles.encryptFile(r.bytes)
            if (sealed.data.size > Circles.CIRCLE_ROUTE_MAX_BYTES) throw ShareException("The route file is too large")
            val f = upload(sealed.data, sealed.keyB64)
            JsonObject(
                (fileJson(f) as JsonObject) + mapOf(
                    "format" to JsonPrimitive(r.format), "name" to JsonPrimitive(r.name.take(120)),
                    "distanceM" to JsonPrimitive(kotlin.math.round(r.distanceM).toLong()),
                    "climbM" to (r.climbM?.let { JsonPrimitive(kotlin.math.round(it).toLong()) } ?: JsonNull),
                ),
            )
        }
        val asset = challengeAsset?.takeIf { definition?.blob != null }?.let { uploadAsset(it) }
        val children = challengeChildren.take(12).mapNotNull { Challenges.parseChallenge(it)?.event }
        val named = namedIn(circle, mentions)
        val type = when {
            ride != null -> "ride"
            challenge != null -> "challenge"
            announce -> "announce"
            else -> "post"
        }
        val note = buildJsonObject {
            put("type", type)
            put("text", body)
            putPhotos(files)
            if (named.isNotEmpty()) put("mentions", strings(named))
            challenge?.let { put("challenge", event(it)) }
            asset?.let { put("asset", fileJson(it)) }
            if (children.isNotEmpty()) put("children", buildJsonArray { children.forEach { add(event(it)) } })
            ride?.let { put("ride", rideJson(it.title, it.startAt, it.place, route)) }
        }
        val id = Circles.newCircleId()
        // The key may have changed while the files went up.
        val kept = publishNote(activeKey(circle), id, note)
        postsCell.set(
            posts() + SharedPost("note:$id", circle, id, kept.eventId, kept.photo?.sha256 ?: kept.ride?.route?.sha256 ?: asset?.sha256),
        )
        saveNotes(allNotes() + kept)
        changed()
        kept
    }

    private fun rideJson(title: String, startAt: Long, place: String, route: JsonObject?): JsonObject = buildJsonObject {
        put("title", title.trim().take(120))
        put("startAt", startAt)
        put("place", place.trim().take(200))
        put("route", route ?: JsonNull)
    }

    /**
     * Edits one of the rider's own posts: sent again under the same post, so it replaces the one
     * before and keeps its comments, reactions and answers. Its route and challenge stay.
     *
     * @param pinned turns a post into an announcement, on top, or back
     * @param keepPhotos the hashes of the photos to keep, in order; null keeps them all
     * @param challenge the organiser's edited version of the challenge the post carries
     */
    suspend fun edit(
        n: CircleNote,
        text: String? = null,
        pinned: Boolean? = null,
        ride: GroupRideDraft? = null,
        keepPhotos: List<String>? = null,
        addPhotos: List<PhotoUpload> = emptyList(),
        mentions: List<String>? = null,
        challenge: NostrEvent? = null,
        challengeAsset: ByteArray? = null,
    ): CircleNote = withContext(confined) {
        if (!isMine(n)) throw ShareException("Only its writer may edit a post")
        activeKey(n.circle)
        var type = n.type
        if (pinned != null && (n.type == "post" || n.type == "announce")) {
            if (pinned && !mayI(n.circle, "announce")) throw ShareException("Only admins may pin posts here")
            type = if (pinned) "announce" else "post"
        }
        val body = (text ?: n.text).trim().take(Circles.CIRCLE_NOTE_MAX)
        val had = n.pictures
        val stay = keepPhotos?.mapNotNull { h -> had.firstOrNull { it.sha256 == h } } ?: had
        if (stay.size + addPhotos.size > Circles.CIRCLE_PHOTOS_MAX) throw ShareException("At most ${Circles.CIRCLE_PHOTOS_MAX} photos")
        if (body.isEmpty() && stay.isEmpty() && addPhotos.isEmpty() && n.ride == null && n.challenge == null) throw ShareException("Nothing to post")
        // Readers find a file by its hash and key; where it lives is the writer's servers.
        fun kept(sha: String, key: String) = CirclePostFile("", sha, 0, key)
        val files = stay.map { photoJson(kept(it.sha256, it.key), it.w, it.h) } + uploadPhotos(addPhotos)
        val group = n.ride?.let { was ->
            val title = ride?.title ?: was.title
            val startAt = ride?.startAt ?: was.startAt
            checkRide(title, startAt)
            rideJson(title, startAt, ride?.place ?: was.place, was.route?.let(::routeJson))
        }
        val newer = challenge?.let { c ->
            Challenges.parseChallenge(c)?.takeIf { p -> n.challenge?.let { Challenges.parseChallenge(it)?.coordinate } == p.coordinate }
                ?: throw ShareException("Not the same challenge")
        }
        val asset = n.asset?.takeIf { newer == null || newer.blob?.sha256 == it.plainSha256 }?.let { kept(it.sha256, it.key) }
            ?: challengeAsset?.takeIf { newer?.blob != null }?.let { uploadAsset(it) }
        val named = namedIn(n.circle, mentions ?: n.mentions)
        val note = buildJsonObject {
            put("type", type)
            put("text", body)
            putPhotos(files)
            (newer?.event ?: n.challenge)?.let { put("challenge", event(it)) }
            asset?.let { put("asset", fileJson(it)) }
            n.children?.takeIf { it.isNotEmpty() }?.let { c -> put("children", buildJsonArray { c.forEach { add(event(it)) } }) }
            group?.let { put("ride", it) }
            put("postedAt", n.postedAt ?: n.createdAt)
            if (named.isNotEmpty()) put("mentions", strings(named))
        }
        val made = publishNote(activeKey(n.circle), n.post, note)
        postsCell.set(
            posts().map {
                if (it.circle == n.circle && it.post == n.post) {
                    it.copy(eventId = made.eventId, fileSha256 = made.photo?.sha256 ?: n.ride?.route?.sha256 ?: asset?.sha256)
                } else {
                    it
                }
            },
        )
        saveNotes(allNotes().filter { !(it.circle == n.circle && it.post == n.post) } + made)
        changed()
        had.filter { p -> made.pictures.none { it.sha256 == p.sha256 } }.forEach { sharing.removeBlobQuietly(it.sha256) }
        n.asset?.takeIf { it.sha256 != asset?.sha256 }?.let { sharing.removeBlobQuietly(it.sha256) }
        made
    }

    private fun routeJson(r: ParsedCircleRoute): JsonObject = buildJsonObject {
        put("url", "")
        put("size", 0)
        put("sha256", r.sha256)
        put("key", r.key)
        put("format", r.format)
        put("name", r.name)
        put("distanceM", r.distanceM)
        put("climbM", r.climbM)
    }

    /** The circle's posts this rider can open, newest first. */
    private suspend fun feed(c: CircleRecord, limit: Int = 50): List<Pair<String, OpenedCirclePost>> {
        val authors = c.members.map { it.pubkey }.filter { ProtocolValidation.isPubkeyHex(it) }
        if (authors.isEmpty()) return emptyList()
        val events = sharing.query(
            buildJsonObject {
                put("kinds", kinds(ShareEndpointRules.CIRCLE_POST_KIND))
                put("authors", strings(authors))
                put("limit", limit * 2)
            },
        ).filter { it.pubkey in authors }
        if (events.isEmpty()) return emptyList()
        val byId = events.associateBy { it.id }
        val deleted = sharing.query(
            buildJsonObject {
                put("kinds", kinds(DELETE_KIND))
                put("authors", strings(authors))
                put("#e", strings(events.map { it.id }))
            },
        ).filter { it.kind == DELETE_KIND }
            .flatMap { d -> d.tags.filter { it.size >= 2 && it[0] == "e" && byId[it[1]]?.pubkey == d.pubkey }.map { it[1] } }.toSet()
        return events.filter { it.id !in deleted }
            .mapNotNull { ev -> Circles.openCirclePost(ev, ::keyFor)?.takeIf { it.circle == c.id }?.let { ev.id to it } }
            .sortedByDescending { it.second.createdAt }.take(limit)
    }

    fun isMine(x: CircleItem): Boolean = x.author == me()
    fun isMine(x: CircleComment): Boolean = x.author == me()

    // --- what was read last ----------------------------------------------------------------------

    private fun activeIds(): Set<String> = all().filter { it.isActive }.map { it.id }.toSet()

    private fun allRides(): List<CircleRide> = activeIds().let { on -> ridesList.get().filter { it.circle in on } }
    private fun saveRides(all: List<CircleRide>) =
        ridesList.set(all.sortedByDescending { it.summary.startMs }.firstPer(RIDES_MAX) { it.circle })

    private fun allNotes(): List<CircleNote> = activeIds().let { on -> notesList.get().filter { it.circle in on } }
    private fun saveNotes(all: List<CircleNote>) = notesList.set(all.sortedByDescending { it.createdAt }.firstPer(NOTES_MAX) { it.circle })

    private fun allComments(): List<CircleComment> = commentsList.get()
    private fun saveComments(all: List<CircleComment>) = commentsList.set(
        all.sortedByDescending { it.createdAt }.firstPer(COMMENTS_MAX) { c -> c.on.split(':').let { it.getOrNull(it.size - 2).orEmpty() } }.reversed(),
    )

    private fun <T> List<T>.firstPer(max: Int, group: (T) -> String): List<T> {
        val n = HashMap<String, Int>()
        return filter { x -> group(x).let { g -> ((n[g] ?: 0) + 1).also { n[g] = it } <= max } }
    }

    /** The rides shared in the rider's circles, newest first; works offline. */
    fun rides(): List<CircleRide> = allRides().filter { get(it.circle)?.hidden == null }

    /** Rides that mutual follows shared with the rider, newest first. */
    fun mutualRides(): List<CircleRide> =
        allRides().filter { r -> r.author != me() && get(r.circle).let { it?.hidden != null && !it.isOwner } }

    /**
     * The notes to show, newest first: by who is in the circle now, and announcements, group rides
     * and challenges only from who may post them, by the circle's rules as they are now.
     */
    fun notes(): List<CircleNote> = allNotes().filter { n ->
        when (n.type) {
            "announce" -> may(n.circle, n.author, "announce")
            "ride" -> may(n.circle, n.author, "rides")
            "challenge" -> may(n.circle, n.author, "challenges")
            else -> n.author in get(n.circle)?.memberKeys.orEmpty()
        }
    }

    private fun answers(of: (CircleComment) -> String?): Map<String, List<CircleAnswer>> {
        val by = LinkedHashMap<String, LinkedHashMap<String, CircleAnswer>>()
        for (c in allComments()) {
            val answer = of(c) ?: continue
            val on = by.getOrPut(c.on) { LinkedHashMap() }
            if ((on[c.author]?.createdAt ?: -1L) <= c.createdAt) on[c.author] = CircleAnswer(c.author, c.by, answer, c.createdAt)
        }
        return by.mapValues { it.value.values.toList() }
    }

    /** Who answered each group ride or joined each challenge, by its coordinate. */
    fun rsvps(): Map<String, List<CircleAnswer>> = answers { it.rsvp }

    /** The reactions on each post, by its coordinate; one taken back is left out. */
    fun reactions(): Map<String, List<CircleAnswer>> = answers { it.react }.mapValues { (_, v) -> v.filter { it.answer != "none" } }

    /** The comments on each post, oldest first, by its coordinate. */
    fun comments(): Map<String, List<CircleComment>> = allComments().filter { it.rsvp == null && it.react == null }.groupBy { it.on }

    private suspend fun publishComment(
        post: CircleItem,
        text: String = "",
        rsvp: String? = null,
        react: String? = null,
        mentions: List<String> = emptyList(),
    ): CircleComment {
        val k = activeKey(post.circle)
        val by = myName()
        val ev = sharing.publish(
            Circles.buildCircleComment(post.circle, post.post, post.author, k.epoch, k.key, text, by, nowS(), rsvp, react, mentions),
        ).event
        return CircleComment(ev.id, post.coordinate, ev.pubkey, by, ev.createdAt, text, rsvp, react, mentions)
    }

    private suspend fun deleteComment(id: String, reason: String) {
        withdrawn += id
        sharing.drop(id)
        sharing.publish(
            NostrEventTemplate(
                kind = DELETE_KIND, createdAt = nowS(), content = reason,
                tags = listOf(listOf("e", id), listOf("k", Circles.CIRCLE_COMMENT_KIND.toString())),
            ),
        )
    }

    /** Publishes [made] in place of the rider's earlier ones that match [same]. */
    private suspend fun replaceMine(post: CircleItem, reason: String, same: (CircleComment) -> Boolean, make: suspend () -> CircleComment) {
        val made = make()
        val before = allComments().filter { it.on == post.coordinate && isMine(it) && same(it) }
        saveComments(allComments().filter { c -> before.none { it.id == c.id } } + made)
        changed()
        for (b in before) deleteComment(b.id, reason)
    }

    /** Reacts to a post or ride; "none" takes the rider's reaction back. */
    suspend fun react(post: CircleItem, react: String): Unit = withContext(confined) {
        if (react != "none" && react !in Circles.CIRCLE_REACTIONS) throw ShareException("Not a reaction")
        replaceMine(post, "Reaction changed", { it.react != null }) { publishComment(post, react = react) }
    }

    /** "going" or "no" to a group ride; "joined" to a challenge. */
    suspend fun rsvp(note: CircleNote, answer: String): Unit = withContext(confined) {
        val fits = if (note.type == "ride") answer == "going" || answer == "no" else note.type == "challenge" && answer == "joined"
        if (!fits) throw ShareException(if (note.type == "challenge") "Not an answer to a challenge" else "Not a group ride")
        replaceMine(note, "Answer changed", { it.rsvp != null }) { publishComment(note, rsvp = answer) }
    }

    /** Comments on a ride or post, for everyone in its circle. */
    suspend fun addComment(post: CircleItem, text: String, mentions: List<String> = emptyList()): Unit = withContext(confined) {
        val body = text.trim().take(Circles.CIRCLE_COMMENT_MAX)
        if (body.isEmpty()) throw ShareException("Nothing to send")
        val made = publishComment(post, body, mentions = namedIn(post.circle, mentions))
        saveComments(allComments().filter { it.id != made.id } + made)
        changed()
    }

    /** Deletes one of the rider's own comments. */
    suspend fun removeComment(id: String): Unit = withContext(confined) {
        val c = allComments().firstOrNull { it.id == id }?.takeIf { isMine(it) } ?: return@withContext
        saveComments(allComments().filter { it.id != c.id })
        changed()
        deleteComment(id, "Deleted by the rider")
    }

    // --- profiles --------------------------------------------------------------------------------

    /** Each member's newest profile, from any circle. */
    private fun keepProfiles(fresh: List<CircleProfile>) {
        val by = profilesList.get().associateBy { it.author }.toMutableMap()
        for (p in fresh) {
            val was = by[p.author]
            if ((was?.createdAt ?: -1L) <= p.createdAt) by[p.author] = p.copy(by = p.by?.takeIf { it.isNotEmpty() } ?: was?.by.orEmpty())
        }
        profilesList.set(by.values.toList())
    }

    /** A member's profile photo, as a circle file. */
    fun avatarOf(author: String): ParsedCircleFile? = profilesList.get().firstOrNull { it.author == author }?.avatar

    /** The name a rider last used here, "" when none is known. */
    fun nameOf(author: String): String =
        (allRides().filter { it.author == author }.map { it.by to it.createdAt } + allNotes().filter { it.author == author }.map { it.by to it.createdAt })
            .filter { it.first.isNotEmpty() }.maxByOrNull { it.second }?.first
            ?: profilesList.get().firstOrNull { it.author == author }?.by.orEmpty()

    /**
     * Puts the rider's profile photo (small already) and name in each circle they are in, or takes the
     * photo away. Only circles where one of them changed hear of it.
     */
    suspend fun setProfile(photo: ByteArray?): Int = withContext(confined) {
        val hash = photo?.takeIf { it.isNotEmpty() }?.let { ByteEncoding.bytesToHex(CryptoPrimitives.sha256(it)) }.orEmpty()
        val by = myName()
        val sent = if (by.isNotEmpty()) "$hash|$by" else hash
        val due = all().filter { it.isActive && it.epoch != null && myProfileCell.get()[it.id].orEmpty() != sent }
        if (due.isEmpty()) return@withContext 0
        val avatar = if (hash.isNotEmpty() && photo != null) {
            val sealed = Circles.encryptFile(photo)
            if (sealed.data.size > Circles.CIRCLE_AVATAR_MAX_BYTES) throw ShareException("The photo is too large")
            upload(sealed.data, sealed.keyB64)
        } else {
            null
        }
        val payload = buildJsonObject {
            put("v", Circles.CIRCLE_POST_VERSION)
            put("profile", buildJsonObject { put("avatar", avatar?.let(::fileJson) ?: JsonNull) })
            if (by.isNotEmpty()) put("by", by)
        }
        for (c in due) {
            val epoch = c.epoch ?: continue
            val key = keyFor(c.id, epoch) ?: continue
            sharing.publish(Circles.buildCirclePost(c.id, Circles.CIRCLE_PROFILE_POST, epoch, key, payload.toString(), nowS()))
            myProfileCell.set(myProfileCell.get() + (c.id to sent))
        }
        if (avatar != null) keepProfiles(listOf(CircleProfile(me(), nowS(), ParsedCircleFile(avatar.sha256, avatar.key))))
        due.size
    }

    // --- names, mentions and changed posts ---------------------------------------------------------

    /** The members of a circle among these keys: no one else can be named there. */
    private fun namedIn(circle: String, keys: List<String>): List<String> =
        Circles.readMentions(strings(keys)).filter { it in get(circle)?.memberKeys.orEmpty() }

    /**
     * A circle's members, each with the name they last used in it, else the one on their profile, else
     * their short key; the rider too with [all].
     */
    fun memberNames(circle: String, all: Boolean = false): List<MemberName> {
        val c = get(circle) ?: return emptyList()
        val items = (allRides() + allNotes()).filter { it.circle == circle }
        val on = items.map { it.coordinate }.toSet()
        val said = items.map { Triple(it.author, it.by, it.createdAt) } + allComments().filter { it.on in on }.map { Triple(it.author, it.by, it.createdAt) }
        val last = said.filter { it.second.isNotEmpty() }.sortedBy { it.third }.associate { it.first to it.second }
        val profiles = profilesList.get().associate { it.author to it.by.orEmpty() }
        return c.memberKeys.filter { all || it != me() }.map { pk ->
            val own = myName().takeIf { pk == me() && it.isNotEmpty() }
            MemberName(pk, own ?: last[pk] ?: profiles[pk]?.takeIf { it.isNotEmpty() } ?: shortKey(pk))
        }
    }

    private fun noteUpdates(before: List<CircleNote>, after: List<CircleNote>) {
        val was = before.associateBy { it.coordinate }
        val edited = after.filter { n ->
            val b = was[n.coordinate]
            b != null && !isMine(n) && n.postedAt != null && b.eventId != n.eventId && n.createdAt >= b.createdAt
        }
        if (edited.isEmpty()) return
        updatedList.set((updatedList.get() + edited.map { it.coordinate }).distinct().takeLast(MARKS_MAX))
        untold = untold.filter { u -> edited.none { it.coordinate == u.coordinate } } + edited
    }

    private fun noteMentions(found: List<CircleMention>) {
        if (found.isEmpty()) return
        mentionedList.set((mentionedList.get() + found.map { it.post.coordinate }).distinct().takeLast(MARKS_MAX))
        untoldMentions = untoldMentions + found
    }

    /** Whether someone named the rider on this post since they opened it. */
    fun isMentioned(x: CircleItem): Boolean = x.coordinate in mentionedList.get()

    /** Whether others changed this post since the rider opened it. */
    fun isUpdated(x: CircleItem): Boolean = x.coordinate in updatedList.get()

    /** The mentions not told yet, each once. */
    suspend fun takeMentions(): List<CircleMention> = withContext(confined) { untoldMentions.also { untoldMentions = emptyList() } }

    /** The changed posts not told yet, each once. */
    suspend fun takeUpdates(): List<CircleNote> = withContext(confined) { untold.also { untold = emptyList() } }

    /** The rider opened it: no longer marked changed or naming them. */
    suspend fun markSeen(x: CircleItem): Unit = withContext(confined) {
        if (!isUpdated(x) && !isMentioned(x)) return@withContext
        updatedList.set(updatedList.get() - x.coordinate)
        mentionedList.set(mentionedList.get() - x.coordinate)
        changed()
    }

    // --- refreshing ------------------------------------------------------------------------------

    /**
     * Reads the inbox, the circles' posts and the comments on them, and keeps them. What the relays
     * don't return stays (offline looks the same as nothing new); a post or comment goes when its
     * writer took it back. Returns whether anything changed.
     */
    suspend fun refresh(): Boolean {
        val fresh = quietly(0) { sync() }
        return withContext(confined) {
            val posts = refreshPosts()
            val comments = refreshComments()
            if (posts || comments) changed()
            posts || comments || fresh > 0
        }
    }

    private suspend fun <T> quietly(otherwise: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        otherwise
    }

    private suspend fun refreshPosts(): Boolean {
        val rides = ArrayList<CircleRide>()
        val notes = ArrayList<CircleNote>()
        val profiles = ArrayList<CircleProfile>()
        for (c in all().filter { it.isActive }) {
            for ((id, p) in quietly(emptyList()) { feed(c) }) {
                val by = (p.payload["by"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty().trim().take(NAME_MAX)
                if (p.post == Circles.CIRCLE_PROFILE_POST) {
                    Circles.readCircleProfile(p.payload["profile"])?.let { profiles += CircleProfile(p.author, p.createdAt, it.second, by) }
                    continue
                }
                val summary = SharePrivacy.readSharedSummary(p.payload["summary"])
                if (summary != null) {
                    rides += CircleRide(
                        p.circle, p.post, p.author, by, id, p.createdAt, summary,
                        Circles.readCirclePostFile(p.payload["file"]), Circles.readCirclePhotos(p.payload["photos"]), readClaim(p.payload["claim"]),
                    )
                } else {
                    Circles.readCircleNote(p.payload["note"])?.let { notes += CircleNote.of(p.circle, p.post, p.author, by, id, p.createdAt, it) }
                }
            }
        }
        if (profiles.isNotEmpty()) keepProfiles(profiles)
        val known: List<CircleItem> = allRides() + allNotes()
        val authors = strings(known.map { it.author }.distinct())
        val gone = if (known.isEmpty()) {
            emptyList()
        } else {
            quietly(emptyList()) {
                listOf("#e" to known.map { it.eventId }, "#a" to known.map { it.coordinate }).flatMap { (tag, values) ->
                    sharing.query(
                        buildJsonObject {
                            put("kinds", kinds(DELETE_KIND))
                            put("authors", authors)
                            put(tag, strings(values))
                        },
                    )
                }.filter { it.kind == DELETE_KIND }
            }
        }

        // Newer replaces older; what its writer took back goes.
        fun <T : CircleItem> merged(before: List<T>, fresh: List<T>): List<T> {
            val all = LinkedHashMap(before.associateBy { it.coordinate })
            for (r in fresh) if (r.eventId !in withdrawn && (all[r.coordinate]?.createdAt ?: 0L) <= r.createdAt) all[r.coordinate] = r
            return all.values.filterNot { r ->
                gone.any { d ->
                    d.pubkey == r.author && d.tags.any { t ->
                        t.size >= 2 && ((t[0] == "e" && t[1] == r.eventId) || (t[0] == "a" && t[1] == r.coordinate && d.createdAt >= r.createdAt))
                    }
                }
            }
        }
        val ridesBefore = allRides()
        val notesBefore = allNotes()
        saveRides(merged(ridesBefore, rides))
        saveNotes(merged(notesBefore, notes))
        val after = allNotes()
        noteUpdates(notesBefore, after)
        val knew = notesBefore.map { it.eventId }.toSet()
        noteMentions(after.filter { it.eventId !in knew && !isMine(it) && me() in it.mentions }.map { CircleMention(it, it.by, comment = false) })
        return allRides() != ridesBefore || after != notesBefore
    }

    private fun readClaim(raw: JsonElement?): CircleClaim? =
        (raw as? JsonObject)?.let { runCatching { socialJson.decodeFromJsonElement(CircleClaim.serializer(), it) }.getOrNull() }
            ?.takeIf { Challenges.readCoordinate(it.coordinate) != null && Challenges.parseProof(it.proof) != null }

    private suspend fun refreshComments(): Boolean {
        val on: Map<String, CircleItem> = (allRides() + allNotes()).associateBy { it.coordinate }
        if (on.isEmpty()) {
            if (allComments().isEmpty()) return false
            saveComments(emptyList())
            return true
        }
        val events = quietly(emptyList()) {
            on.values.map { it.circle }.distinct().flatMap { circle ->
                sharing.query(
                    buildJsonObject {
                        put("kinds", kinds(Circles.CIRCLE_COMMENT_KIND))
                        put("#a", strings(on.filterValues { it.circle == circle }.keys.toList()))
                        put("limit", COMMENTS_MAX)
                    },
                )
            }
        }
        val have = allComments().map { it.id }.toSet()
        val where = on.mapValues { (_, x) -> Triple(x.circle, x.post, x.author) }
        val found = events.distinctBy { it.id }.filter { it.id !in have }.mapNotNull { ev ->
            val c = Circles.openCircleComment(ev, where, ::keyFor) ?: return@mapNotNull null
            // Only from who is in that circle now.
            if (c.author !in get(on.getValue(c.on).circle)?.memberKeys.orEmpty()) return@mapNotNull null
            CircleComment(ev.id, c.on, c.author, c.by.trim().take(NAME_MAX), c.createdAt, c.text, c.rsvp, c.react, c.mentions)
        }
        val asked = (allComments() + found).distinctBy { it.id }
        val gone = if (asked.isEmpty()) {
            emptyList()
        } else {
            quietly(emptyList()) {
                sharing.query(
                    buildJsonObject {
                        put("kinds", kinds(DELETE_KIND))
                        put("authors", strings(asked.map { it.author }.distinct()))
                        put("#e", strings(asked.map { it.id }))
                    },
                ).filter { it.kind == DELETE_KIND }
            }
        }
        val before = allComments()
        val still = (allRides() + allNotes()).map { it.coordinate }.toSet()
        val next = (before + found).distinctBy { it.id }.filter { c ->
            c.on in still && c.id !in withdrawn && gone.none { d -> d.pubkey == c.author && d.tags.any { it.size >= 2 && it[0] == "e" && it[1] == c.id } }
        }
        noteMentions(found.filter { !isMine(it) && me() in it.mentions }.map { CircleMention(on.getValue(it.on), it.by, comment = true) })
        if (next.size == before.size && next.all { it.id in have }) return false
        saveComments(next)
        return true
    }

    /** Fetches and decrypts a file of a circle post from the rider's servers. */
    suspend fun fetchFile(sha256: String, key: String): ByteArray = Circles.decryptFile(sharing.getBlob(sha256), key)

    /** Sends a witness mark to a circle partner: only inside a circle both are active members of. */
    suspend fun sendWitness(id: String, athlete: String, coordinate: String, proof: String, sig: String): Unit = withContext(confined) {
        val c = get(id)
        if (c == null || !c.isActive || athlete !in c.memberKeys) throw ShareException("Not in this circle with you")
        send(CircleMessage.WitnessMsg(id, coordinate, proof, sig), athlete)
    }

    /** Everyone the rider shares an active circle with. */
    fun peers(): Set<String> = list().filter { it.isActive }.flatMap { it.memberKeys + it.owner }.filter { it != me() }.toSet()

    private fun kinds(kind: Int) = buildJsonArray { add(JsonPrimitive(kind)) }
    private fun strings(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }

    companion object {
        const val CIRCLES_KEY: String = "daftfit:share:circles.v1"
        const val INVITES_KEY: String = "daftfit:share:circle-invites.v1"
        const val POSTS_KEY: String = "daftfit:share:circle-posts.v1"
        const val INBOX_KEY: String = "daftfit:share:circle-inbox.v1"
        const val KEYS_PREFIX: String = "daftfit:share:circle-keys.v1:"
        const val RIDES_KEY: String = "daftfit:share:circle-rides.v1"
        const val COMMENTS_KEY: String = "daftfit:share:circle-comments.v1"
        const val NOTES_KEY: String = "daftfit:share:circle-notes.v1"
        const val UPDATED_KEY: String = "daftfit:share:circle-updated.v1"
        const val MENTIONED_KEY: String = "daftfit:share:circle-mentioned.v1"
        const val PROFILES_KEY: String = "daftfit:share:circle-profiles.v1"
        const val FOLLOWERS_KEY: String = "daftfit:share:followers.v1"
        const val MUTUAL_KEY: String = "daftfit:share:mutual-circle.v1"
        const val MY_PROFILE_KEY: String = "daftfit:share:circle-profile-mine.v1"

        /** Per circle: a busy one doesn't push out a quiet one. */
        const val RIDES_MAX: Int = 50
        const val NOTES_MAX: Int = 50
        const val COMMENTS_MAX: Int = 300
        const val NAME_MAX: Int = 40
        private const val MARKS_MAX = 200
        private const val MAX_EPOCHS = 300
        private const val SEEN_MAX = 1000
        private const val MAX_INVITES = 100
        private const val MUTUALS_MAX = 1000
        private const val DELETE_KIND = 5

        /** Gift wraps carry a time up to two days in the past (NIP-59). */
        private const val WRAP_SKEW_S = 2 * 86_400L + 600
    }
}
