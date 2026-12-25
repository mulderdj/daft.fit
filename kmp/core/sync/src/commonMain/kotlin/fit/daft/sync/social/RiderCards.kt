package fit.daft.sync.social

import fit.daft.protocol.CircleMessage
import fit.daft.protocol.Circles
import fit.daft.protocol.FollowLists
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.relay.SharingController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

// --- what a rider can show of themselves ---------------------------------------------------------

/** Activities, metres, seconds and metres climbed. */
@Serializable
data class CardSum(val n: Int = 0, val m: Long = 0, val s: Long = 0, val up: Long = 0)

@Serializable
data class CardTotals(val year: Int, val thisYear: CardSum, val overall: CardSum, val since: String? = null)

/** Hours per week, the oldest first; the first week starts on [from]. */
@Serializable
data class CardWeeks(val from: String, val hours: List<Double>)

@Serializable
data class CardFormPoint(val day: String, val ctl: Double, val atl: Double)

@Serializable
data class CardForm(val ctl: Double, val atl: Double, val tsb: Double, val trend: List<CardFormPoint> = emptyList())

/** A planned workout of this week; [status] is `done`, `missed` or `planned`. */
@Serializable
data class CardPlanDay(val day: String, val name: String, val status: String, val tss: Int? = null, val doneTss: Int? = null)

/** Best power over [sec] in the last 90 days, and in the 90 days until six weeks ago. */
@Serializable
data class CardBest(val sec: Int, val w: Int, val before: Int? = null)

@Serializable
data class CardPower(val ftp: Int? = null, val pace: Int? = null, val best: List<CardBest> = emptyList())

@Serializable
data class CardHealth(val day: String, val hrv: Int? = null, val rhr: Int? = null, val sleepS: Int? = null)

/** A rider's figures as others get them. A part that is not shared is not there. */
@Serializable
data class RiderCard(
    val day: String = "",
    val totals: CardTotals? = null,
    val weeks: CardWeeks? = null,
    val form: CardForm? = null,
    val plan: List<CardPlanDay>? = null,
    val power: CardPower? = null,
    val health: CardHealth? = null,
) {
    val isEmpty: Boolean get() = totals == null && weeks == null && form == null && plan == null && power == null && health == null
}

/** Which parts of the figures one audience gets. */
@Serializable
data class CardParts(
    val totals: Boolean = false,
    val weeks: Boolean = false,
    val form: Boolean = false,
    val plan: Boolean = false,
    val power: Boolean = false,
    val health: Boolean = false,
) {
    val any: Boolean get() = totals || weeks || form || plan || power || health

    /** Only the parts that are on; the only way figures leave this device. */
    fun cut(c: RiderCard): RiderCard = RiderCard(
        day = c.day,
        totals = c.totals.takeIf { totals },
        weeks = c.weeks.takeIf { weeks },
        form = c.form.takeIf { form },
        plan = c.plan.takeIf { plan },
        power = c.power.takeIf { power },
        health = c.health.takeIf { health },
    )
}

/** The rider's coach, and the place and key only the two of them know. */
@Serializable
data class CoachLink(val pubkey: String, val name: String = "", val id: String, val epoch: String, val key: String, val at: Long)

/** The device that wrote the figures last, and how many activities it knew. */
@Serializable
data class CardWriter(val device: String, val n: Int, val at: Long)

/** Who gets which figures. Totals and weekly hours go to mutual followers unless turned off; nothing is public. */
@Serializable
data class ProfileShares(
    val at: Long = 0,
    val public: CardParts = CardParts(),
    val mutual: CardParts = CardParts(totals = true, weeks = true),
    val coachParts: CardParts = CardParts(totals = true, weeks = true, form = true, plan = true, power = true),
    val coach: CoachLink? = null,
    val by: CardWriter? = null,
)

enum class CardAudience { PUBLIC, MUTUAL, COACH }

/** Someone's figures, as they were at [at] (seconds). */
@Serializable
data class SharedCard(val author: String, val audience: CardAudience, val at: Long, val card: RiderCard)

/** A rider who made this one their coach. */
@Serializable
data class CoachedRider(val pubkey: String, val id: String, val epoch: String, val key: String, val at: Long, val on: Boolean = true)

/**
 * The figures riders show each other: totals and weekly hours to mutual followers, more to one coach,
 * and to everyone only what the rider makes public.
 *
 * To mutual followers they travel like a circle post, encrypted with the key of the rider's hidden
 * mutual circle. A coach gets a key of their own, gift-wrapped, so nobody else can read or even
 * recognise them. Each is one replaceable event: a newer one takes its place, and an empty one
 * takes everything back.
 *
 * What goes to whom is kept per account, sealed to the rider ([STATE_D]), so a second device
 * follows the same choices.
 */
class RiderCards(
    private val sharing: SharingController,
    private val storage: VaultKeyValue,
    private val circles: ShareCirclesManager,
    private val getSecretKey: () -> ByteArray,
    private val getPubkey: () -> String,
    private val getFollows: () -> List<String>,
    /** All of the rider's figures as this device knows them; null while there are none. */
    private val figures: suspend () -> RiderCard?,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
) {
    @Serializable
    private data class Sent(val to: String, val hash: String, val at: Long, val empty: Boolean = false)

    private val turn = Mutex()
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()
    private fun changed() = _changes.update { it + 1 }

    // The coach's key is in here: sealed, like the circles' keys.
    private val sharesCell = SealedList(storage, SHARES_KEY, ProfileShares.serializer(), getPubkey, getSecretKey)
    private val coachedCell = SealedList(storage, COACHED_KEY, CoachedRider.serializer(), getPubkey, getSecretKey)
    private val cardsCell = SealedList(storage, CARDS_KEY, SharedCard.serializer(), getPubkey, getSecretKey)
    private val sentCell = RiderCell(storage, SENT_KEY, MapSerializer(String.serializer(), Sent.serializer()), emptyMap())
    private var triedAt = 0L

    private fun nowS() = nowMs() / 1000L

    // --- the rider's choices ---------------------------------------------------------------------

    fun shares(): ProfileShares = sharesCell.get().firstOrNull() ?: ProfileShares()

    private fun save(s: ProfileShares) {
        sharesCell.set(listOf(s))
        changed()
    }

    private fun touch(s: ProfileShares): ProfileShares = s.copy(at = maxOf(nowMs(), shares().at + 1))

    suspend fun setParts(audience: CardAudience, parts: CardParts): Unit = turn.withLock {
        val s = shares()
        save(
            touch(
                when (audience) {
                    CardAudience.PUBLIC -> s.copy(public = parts)
                    CardAudience.MUTUAL -> s.copy(mutual = parts)
                    CardAudience.COACH -> s.copy(coachParts = parts)
                },
            ),
        )
        pushState()
        publish(force = true)
    }

    /** Makes [pubkey] the rider's coach, in place of the one before. Only someone the rider follows. */
    suspend fun setCoach(pubkey: String, name: String): Unit = turn.withLock {
        if (!ProtocolValidation.isPubkeyHex(pubkey) || pubkey == getPubkey() || pubkey !in getFollows()) throw ShareException("Not a rider you follow")
        dropCoach()
        val s = touch(shares())
        val link = CoachLink(pubkey, name.trim().take(40), Circles.newCircleId(), Circles.newEpochId(), Circles.newEpochKey(), s.at)
        save(s.copy(coach = link))
        pushState()
        circles.send(CircleMessage.Coach(link.id, link.epoch, link.key, link.at), pubkey)
        publish(force = true)
    }

    suspend fun endCoach(): Unit = turn.withLock {
        dropCoach()
        pushState()
    }

    /** Takes the figures back from the coach and tells them it ended. */
    private suspend fun dropCoach() {
        val link = shares().coach ?: return
        save(touch(shares()).copy(coach = null))
        send(CardAudience.COACH, link.id, RiderCard(), link.id) { Circles.buildCirclePost(link.id, Circles.CIRCLE_CARD_POST, link.epoch, link.key, it, eventTime("COACH")) }
        sentCell.set(sentCell.get() - CardAudience.COACH.name)
        circles.send(CircleMessage.CoachEnd(link.id, shares().at), link.pubkey)
    }

    // --- being a coach ---------------------------------------------------------------------------

    /** Riders who made this rider their coach and whom they follow. */
    fun coached(): List<CoachedRider> = getFollows().toSet().let { f -> coachedCell.get().filter { it.on && it.pubkey in f } }

    /** [ShareCirclesManager] passes on the notices it finds in the inbox. */
    suspend fun takeCoachNotice(from: String, msg: CircleMessage) {
        val all = coachedCell.get()
        val before = all.firstOrNull { it.pubkey == from }
        val next = when (msg) {
            is CircleMessage.Coach -> CoachedRider(from, msg.circle, msg.epoch, msg.key, msg.at)
            is CircleMessage.CoachEnd -> before?.takeIf { it.id == msg.circle }?.copy(at = msg.at, on = false) ?: CoachedRider(from, msg.circle, "", "", msg.at, on = false)
            else -> return
        }
        if (before != null && before.at >= next.at) return
        coachedCell.set((all.filter { it.pubkey != from } + next).sortedByDescending { it.at }.take(COACHED_MAX))
        if (!next.on || before?.id != next.id) cardsCell.set(cardsCell.get().filterNot { it.author == from && it.audience == CardAudience.COACH })
        changed()
    }

    // --- reading ---------------------------------------------------------------------------------

    /** What a rider shows this one: as a coach, as a mutual follower, or publicly. */
    fun cardOf(pubkey: String, audience: CardAudience): SharedCard? {
        val here = when (audience) {
            CardAudience.PUBLIC -> pubkey in getFollows()
            CardAudience.MUTUAL -> circles.mutualCircleOf(pubkey) != null
            CardAudience.COACH -> coached().any { it.pubkey == pubkey }
        }
        return if (here) cardsCell.get().firstOrNull { it.author == pubkey && it.audience == audience && !it.card.isEmpty } else null
    }

    /** What a preview shows: the rider's own figures, cut the way [audience] gets them. */
    suspend fun preview(audience: CardAudience): RiderCard? = figures()?.let { partsFor(audience).cut(it) }

    private fun partsFor(a: CardAudience): CardParts = shares().let {
        when (a) {
            CardAudience.PUBLIC -> it.public
            CardAudience.MUTUAL -> it.mutual
            CardAudience.COACH -> it.coachParts
        }
    }

    private class Place(val author: String, val audience: CardAudience, val d: String, val keyFor: (String, String) -> String?)

    private suspend fun fetch() {
        val follows = getFollows().filter { ProtocolValidation.isPubkeyHex(it) }.distinct()
        if (follows.isEmpty()) return
        val places = follows.map { Place(it, CardAudience.PUBLIC, PUBLIC_D) { _, _ -> null } } +
            follows.mapNotNull { pk ->
                circles.mutualCircleOf(pk)?.let { id -> Place(pk, CardAudience.MUTUAL, Circles.circlePostDTag(id, Circles.CIRCLE_CARD_POST), circles::keyFor) }
            } +
            coached().map { c ->
                Place(c.pubkey, CardAudience.COACH, Circles.circlePostDTag(c.id, Circles.CIRCLE_CARD_POST)) { id, epoch -> c.key.takeIf { id == c.id && epoch == c.epoch } }
            }
        val found = sharing.query(filter(follows, places.map { it.d }.distinct()))
        val fresh = places.mapNotNull { p ->
            found.filter { it.pubkey == p.author && dOf(it) == p.d }.sortedByDescending { it.createdAt }.firstNotNullOfOrNull { e -> open(e, p) }
        }
        val was = cardsCell.get().filter { c -> places.any { it.author == c.author && it.audience == c.audience } }
        val now = was.associateBy { it.author to it.audience } + fresh.filter { f -> was.none { it.author == f.author && it.audience == f.audience && it.at >= f.at } }.associateBy { it.author to it.audience }
        if (now.values.toSet() != cardsCell.get().toSet()) {
            cardsCell.set(now.values.toList())
            changed()
        }
    }

    private fun open(e: NostrEvent, p: Place): SharedCard? = runCatching {
        val card = if (p.audience == CardAudience.PUBLIC) {
            Nip01.verifySignedEvent(e) ?: return null
            socialJson.parseToJsonElement(e.content).jsonObject["card"]
        } else {
            Circles.openCirclePost(e, p.keyFor)?.payload?.get("card")
        }
        card?.let { SharedCard(p.author, p.audience, e.createdAt, readCard(it)) }
    }.getOrNull()

    /** Someone else wrote it: keep only what fits on the page. */
    private fun readCard(el: JsonElement): RiderCard = socialJson.decodeFromJsonElement(RiderCard.serializer(), el).let { c ->
        c.copy(
            day = c.day.take(10),
            weeks = c.weeks?.takeIf { it.hours.isNotEmpty() }?.let { w -> w.copy(hours = w.hours.take(WEEKS_MAX).map { if (it.isFinite()) it.coerceIn(0.0, 168.0) else 0.0 }) },
            form = c.form?.let { it.copy(trend = it.trend.take(WEEKS_MAX)) },
            plan = c.plan?.take(PLAN_MAX)?.map { it.copy(name = it.name.take(NAME_MAX)) },
            power = c.power?.let { it.copy(best = it.best.take(BEST_MAX)) },
        )
    }

    private fun filter(authors: List<String>, d: List<String>) = buildJsonObject {
        put("kinds", JsonArray(listOf(JsonPrimitive(ShareEndpointRules.CIRCLE_POST_KIND))))
        put("authors", JsonArray(authors.map { JsonPrimitive(it) }))
        put("#d", JsonArray(d.map { JsonPrimitive(it) }))
    }

    private fun own(me: String) = buildJsonObject {
        put("kinds", JsonArray(listOf(FollowLists.FOLLOW_LIST_KIND, ShareEndpointRules.CIRCLE_POST_KIND).map { JsonPrimitive(it) }))
        put("authors", JsonArray(listOf(JsonPrimitive(me))))
        put("limit", 1)
    }

    private fun dOf(e: NostrEvent) = e.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1)

    // --- publishing ------------------------------------------------------------------------------

    /** Brings the choices in step, sends the figures that changed and reads those of others. */
    suspend fun sync(): Unit = turn.withLock {
        if (getPubkey().isEmpty()) return@withLock
        val known = pullState()
        shares().coach?.let { c ->
            if (known && c.pubkey !in getFollows()) {
                dropCoach()
                pushState()
            }
        }
        if (known) publish(force = false)
        fetch()
    }

    private suspend fun publish(force: Boolean) {
        val s = shares()
        val mutual = circles.liveKeyOf(circles.mutualId())?.takeIf { it.members.size > 1 }
        val places = listOfNotNull(
            CardAudience.PUBLIC to PUBLIC_D,
            mutual?.let { CardAudience.MUTUAL to "${it.circle}:${it.epoch}" },
            s.coach?.let { CardAudience.COACH to it.id },
        )
        fun sent(a: CardAudience) = sentCell.get()[a.name]
        fun parts(a: CardAudience) = partsFor(a)
        // Nothing goes to an audience that never had anything.
        val due = places.filter { (a, to) -> parts(a).any || sent(a).let { it != null && !it.empty && it.to.substringBefore(':') == to.substringBefore(':') } }
        if (due.isEmpty()) return
        val waits = nowMs() - triedAt < EVERY_MS
        if (!force && waits && due.all { (a, to) -> sent(a)?.to == to }) return
        triedAt = nowMs()
        val full = if (due.any { (a, _) -> parts(a).any }) figures() else null
        val n = full?.totals?.overall?.n ?: 0
        val other = s.by?.takeIf { it.device != device() && nowMs() - it.at < OTHER_MS && it.n > n }
        var wrote = false
        for ((a, to) in due) {
            val on = parts(a).any
            // Another of the rider's devices knows more activities: its figures stay.
            if (on && (full == null || other != null)) continue
            val card = if (on && full != null) parts(a).cut(full) else RiderCard()
            wrote = send(a, to, card, to) { payload ->
                when (a) {
                    CardAudience.PUBLIC -> NostrEventTemplate(
                        kind = ShareEndpointRules.CIRCLE_POST_KIND, createdAt = eventTime(a.name),
                        tags = listOf(listOf("d", PUBLIC_D), listOf("alt", "DAFT.fit rider figures")), content = payload,
                    )
                    CardAudience.MUTUAL -> Circles.buildCirclePost(mutual!!.circle, Circles.CIRCLE_CARD_POST, mutual.epoch, mutual.key, payload, eventTime(a.name))
                    CardAudience.COACH -> s.coach!!.let { Circles.buildCirclePost(it.id, Circles.CIRCLE_CARD_POST, it.epoch, it.key, payload, eventTime(a.name)) }
                }
            } || wrote
        }
        val by = shares().by
        if (wrote && full != null && (by == null || by.device != device() || by.n != n || nowMs() - by.at > OTHER_MS / 2)) {
            save(shares().copy(by = CardWriter(device(), n, nowMs())))
            pushState()
        }
    }

    /** A replaceable event only takes the place of an older one. */
    private fun eventTime(audience: String): Long = maxOf(nowS(), (sentCell.get()[audience]?.at ?: 0L) + 1)

    private suspend fun send(a: CardAudience, to: String, card: RiderCard, place: String, event: (String) -> NostrEventTemplate): Boolean {
        val json = socialJson.encodeToString(RiderCard.serializer(), card)
        val hash = ByteEncoding.bytesToHex(CryptoPrimitives.sha256("$place|$json".encodeToByteArray())).take(32)
        val before = sentCell.get()[a.name]
        if (before?.hash == hash) return false
        val payload = buildJsonObject {
            put("v", Circles.CIRCLE_POST_VERSION)
            put("card", socialJson.parseToJsonElement(json))
        }.toString()
        val made = sharing.publish(event(payload))
        sentCell.set(sentCell.get() + (a.name to Sent(to, hash, made.event.createdAt, card.isEmpty)))
        return true
    }

    // --- the rider's other devices ---------------------------------------------------------------

    private fun device(): String =
        storage.getItem(DEVICE_KEY) ?: Circles.newEpochId().also { storage.setItem(DEVICE_KEY, it) }

    private suspend fun pushState() {
        val s = shares()
        val sk = getSecretKey()
        val content = try {
            Circles.sealForSelf(socialJson.encodeToString(ProfileShares.serializer(), s), sk)
        } finally {
            sk.fill(0)
        }
        val at = maxOf(nowS(), (storage.getItem(STATE_AT_KEY)?.toLongOrNull() ?: 0L) + 1)
        sharing.publish(NostrEventTemplate(kind = ShareEndpointRules.CIRCLE_POST_KIND, createdAt = at, tags = listOf(listOf("d", STATE_D)), content = content))
        storage.setItem(STATE_AT_KEY, at.toString())
    }

    /**
     * Takes on newer choices of another device. False when they exist but can't be read now: then
     * nothing may go out, since the other device may have turned it off.
     */
    private suspend fun pullState(): Boolean {
        val me = getPubkey()
        val events = sharing.query(filter(listOf(me), listOf(STATE_D)))
            .filter { it.pubkey == me && dOf(it) == STATE_D && Nip01.verifySignedEvent(it) != null }
        val newest = events.maxByOrNull { it.createdAt }
        // Never seen any choices here: true only when the server answers with something else of the rider's
        // (their follows are there), since no answer at all looks the same as none made.
        if (newest == null) return storage.getItem(STATE_AT_KEY) == null && sharing.query(own(me)).any { it.pubkey == me }
        val sk = getSecretKey()
        val theirs = try {
            runCatching { socialJson.decodeFromString(ProfileShares.serializer(), Circles.openForSelf(newest.content, sk)) }.getOrNull()
        } finally {
            sk.fill(0)
        } ?: return false
        val mine = shares()
        val by = listOfNotNull(mine.by, theirs.by).maxByOrNull { it.at }
        val next = (if (theirs.at > mine.at) theirs else mine).copy(by = by)
        if (next != mine) save(next)
        storage.setItem(STATE_AT_KEY, maxOf(newest.createdAt, storage.getItem(STATE_AT_KEY)?.toLongOrNull() ?: 0L).toString())
        if (mine.at > theirs.at) pushState()
        return true
    }

    companion object {
        const val PUBLIC_D: String = "daft.fit:card"
        const val STATE_D: String = "daft.fit:profile-shares"
        const val SHARES_KEY: String = "daftfit:profile:shares.v1"
        const val COACHED_KEY: String = "daftfit:profile:coached.v1"
        const val CARDS_KEY: String = "daftfit:profile:cards.v1"
        const val SENT_KEY: String = "daftfit:profile:sent.v1"
        const val STATE_AT_KEY: String = "daftfit:profile:state-at.v1"
        const val DEVICE_KEY: String = "daftfit:profile:device.v1"

        private const val EVERY_MS = 15 * 60_000L
        private const val OTHER_MS = 48 * 3_600_000L
        private const val COACHED_MAX = 50
        private const val WEEKS_MAX = 26
        private const val PLAN_MAX = 28
        private const val BEST_MAX = 8
        private const val NAME_MAX = 80
    }
}
