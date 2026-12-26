package fit.daft.sync

import fit.daft.protocol.Circles
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.beacon.LiveBeaconController
import fit.daft.sync.beacon.LiveBeaconSample
import fit.daft.sync.relay.BlossomException
import fit.daft.sync.relay.PeerRelays
import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.CardAudience
import fit.daft.sync.social.CardForm
import fit.daft.sync.social.CardHealth
import fit.daft.sync.social.CardParts
import fit.daft.sync.social.CardSum
import fit.daft.sync.social.CardTotals
import fit.daft.sync.social.CardWeeks
import fit.daft.sync.social.FollowsManager
import fit.daft.sync.social.GroupRideDraft
import fit.daft.sync.social.PhotoUpload
import fit.daft.sync.social.ReceivedInvite
import fit.daft.sync.social.RiderCard
import fit.daft.sync.social.RiderCards
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.sync.social.ShareException
import fit.daft.sync.social.SharePosts
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Circles, following and live rides between riders who only share a relay and a file server. */
class TwoRidersTest {
    private var now = 1_700_000_000_000L
    private val net = FakeNetwork()

    private inner class Rider(val name: String, val vault: InMemoryVaultKeyValue = InMemoryVaultKeyValue(), val id: fit.daft.protocol.crypto.NostrIdentity = Nip01.generateIdentity()) {
        val pk get() = id.pubkey
        val env = createTempSyncEnv("two-$name")
        val db = RiderDatabaseManager(env.context, env.driver)
        val clock = { now }
        val key = { id.secretKey.copyOf() }
        val sharing = SharingController(
            storage = vault, outbox = ShareOutbox(db.open("default").syncOutboxDao(), clockMs = clock, delayFn = {}),
            getSecretKey = key, socketFactory = net.sockets, httpClient = net.http(), nowS = { now / 1000 },
        )
        val posts = SharePosts(sharing, vault, { FollowsManager.readFollows(vault).map { it.pubkey } }, clock)
        val circles: ShareCirclesManager = ShareCirclesManager(
            sharing, vault, key, { id.pubkey }, { posts.getSettings() }, { name },
            { FollowsManager.readFollows(vault).map { it.pubkey } }, clock,
            onCoach = { from, msg -> cards.takeCoachNotice(from, msg) },
        )
        var figures: RiderCard? = null
        val cards: RiderCards = RiderCards(sharing, vault, circles, key, { id.pubkey }, { FollowsManager.readFollows(vault).map { it.pubkey } }, { figures }, clock)
        val relays = PeerRelays(vault, sharing, clock, { circles.peers().toList() })
        val follows = FollowsManager(vault, sharing, key, { id.pubkey }, circles, relays, clock)
        val live = LiveBeaconController(
            sharing, key, { posts.getSettings() }, circles::liveKeyOf, circles::categoriesOf, circles::liveKeys, { id.pubkey }, nowMs = clock,
        )

        init {
            sharing.setEndpoints(ShareEndpoints(relays = listOf("wss://relay.example"), blossom = listOf("https://files.example")))
        }

        /** The same rider after a restart. */
        fun again() = Rider(name, vault, id)
    }

    private fun invite(from: Rider, id: String): ReceivedInvite {
        val p = assertNotNull(Circles.parseCircleInviteUrl(from.circles.inviteUrl(id)))
        return ReceivedInvite(p.circle, p.owner, p.name, p.code, p.mutual)
    }

    private suspend fun together(owner: Rider, member: Rider): String {
        val c = owner.circles.create("Sunday club")
        member.circles.accept(invite(owner, c.id))
        owner.circles.refresh()
        assertEquals(listOf(member.pk), owner.circles.get(c.id)!!.pendingKeys, "waits for the owner")
        owner.circles.approve(c.id, member.pk)
        now += 1000
        member.circles.refresh()
        assertTrue(member.circles.get(c.id)!!.isActive)
        return c.id
    }

    private val ride = RideToShare(sport = "cycling", name = "Loop", startMs = 1_699_999_000_000.0, durationS = 120.0, avgPowerW = 210.0, avgHrBpm = 140.0)
    private val samples = (0..20).map { SampleToShare(t = it.toDouble(), power = 200.0 + it, heartRate = 140.0, distance = it * 300.0) }

    /** What the servers suggested before answer to an encrypted file. */
    private fun oldServersRefuse() {
        net.refusing["blossom.primal.net"] = 415 to "unsupported media type"
        net.refusing["cdn.satellite.earth"] = 401 to ""
    }

    @Test
    fun aRiderWithTheServersSuggestedBeforeCanShareAFile() = runBlocking<Unit> {
        oldServersRefuse()
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val id = together(anna, bram)
        val old = ShareEndpoints(relays = listOf("wss://relay.example"), blossom = listOf("https://blossom.primal.net", "https://cdn.satellite.earth"))
        listOf(anna, bram).forEach { it.sharing.setEndpoints(old) }

        anna.circles.share(id, "r1", ride, samples, withFile = true)
        bram.circles.refresh()
        assertTrue(bram.circles.rides().single().file!!.let { bram.circles.fetchFile(it.sha256, it.key) }.isNotEmpty())
    }

    @Test
    fun aRefusedFileNamesEachServerAndItsReason() = runBlocking<Unit> {
        oldServersRefuse()
        net.refusing["files.example"] = 413 to "too large"
        val anna = Rider("Anna")
        // One of the old pair was the rider's own choice, so it stays.
        anna.sharing.setEndpoints(ShareEndpoints(blossom = listOf("https://files.example", "https://cdn.satellite.earth")))
        val e = assertFailsWith<BlossomException> { anna.sharing.uploadBlob(byteArrayOf(1)) }
        assertEquals("files.example refused the file (413 too large), cdn.satellite.earth refused the file (401)", e.message)
    }

    @Test
    fun aCircleSharesRidesPostsCommentsAndAnswers() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val id = together(anna, bram)

        anna.circles.share(id, "r1", ride, samples, withFile = true, photos = listOf(PhotoUpload(byteArrayOf(1, 2, 3), 4, 3)))
        val note = anna.circles.post(id, "Coffee?", ride = GroupRideDraft("Coffee ride", now + 86_400_000, "Station"), mentions = listOf(bram.pk))
        assertTrue(bram.circles.refresh())
        val got = bram.circles.rides().single()
        assertEquals("Loop", got.summary.name)
        assertEquals("Anna", got.by)
        assertContentEquals(byteArrayOf(1, 2, 3), got.photos.single().let { bram.circles.fetchFile(it.sha256, it.key) })
        assertTrue(got.file!!.let { bram.circles.fetchFile(it.sha256, it.key) }.isNotEmpty())
        val plan = bram.circles.notes().single()
        assertEquals("Coffee ride", plan.ride!!.title)
        assertTrue(bram.circles.isMentioned(plan))
        assertEquals("Anna", bram.circles.takeMentions().single().by)

        now += 1000
        bram.circles.addComment(got, "Nice one")
        bram.circles.react(got, Circles.CIRCLE_REACTIONS.first())
        bram.circles.rsvp(plan, "going")
        now += 1000
        bram.circles.rsvp(plan, "no")
        anna.circles.refresh()
        assertEquals("Nice one", anna.circles.comments()[got.coordinate]!!.single().text)
        assertEquals("Bram", anna.circles.reactions()[got.coordinate]!!.single().by)
        assertEquals("no", anna.circles.rsvps()[note.coordinate]!!.single().answer)
        assertEquals("Bram", anna.circles.memberNames(id).single().name)

        // An edit replaces the post and keeps its answers; Bram sees it marked.
        now += 1000
        anna.circles.edit(note, text = "Coffee and cake?")
        bram.circles.refresh()
        assertEquals("Coffee and cake?", bram.circles.notes().single().text)
        assertTrue(bram.circles.isUpdated(plan))
        assertEquals(1, bram.circles.rsvps()[plan.coordinate]!!.size)
        assertEquals("Station", bram.circles.notes().single().ride!!.place)

        // Kept over a restart, also offline.
        net.online = false
        val later = bram.again()
        assertEquals(1, later.circles.rides().size)
        assertEquals(1, later.circles.notes().size)
        later.circles.refresh()
        assertEquals(1, later.circles.rides().size, "offline looks the same as nothing new")
        net.online = true

        now += 1000
        anna.circles.unshare(id, "r1")
        bram.circles.refresh()
        assertTrue(bram.circles.rides().isEmpty(), "taken back")
    }

    @Test
    fun rulesAndRemovalAreTheOwners() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val id = together(anna, bram)
        anna.circles.setRules(id) { it.copy(announce = "admins") }
        now += 1000
        bram.circles.refresh()
        assertFailsWith<ShareException> { bram.circles.post(id, "Me first", announce = true) }
        anna.circles.setAdmin(id, bram.pk, true)
        now += 1000
        bram.circles.refresh()
        bram.circles.post(id, "Me first", announce = true)
        anna.circles.refresh()
        assertEquals("announce", anna.circles.notes().single().type)

        val before = anna.circles.get(id)!!.epoch
        now += 1000
        anna.circles.remove(id, bram.pk)
        assertNotEquals(before, anna.circles.get(id)!!.epoch, "a new key without them")
        now += 1000
        bram.circles.refresh()
        assertEquals("removed", bram.circles.get(id)!!.status)
        assertNull(bram.circles.liveKeyOf(id))
        // The invite link doesn't let a removed rider back in.
        bram.circles.accept(invite(anna, id))
        anna.circles.refresh()
        assertTrue(anna.circles.get(id)!!.pendingKeys.isEmpty())
    }

    @Test
    fun followingBothWaysMakesMutualsWhoSeeEachOthersRides() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        anna.follows.follow(bram.pk, "Bram")
        assertFalse(anna.circles.isMutual(bram.pk))
        now += 1000
        bram.circles.refresh()
        bram.follows.follow(anna.pk, "Anna")
        now += 1000
        anna.circles.refresh()
        assertTrue(anna.circles.isMutual(bram.pk))
        now += 1000
        bram.circles.refresh()
        anna.circles.share(anna.circles.mutualId(), "r1", ride, samples)
        now += 1000
        bram.circles.refresh()
        assertEquals("Loop", bram.circles.mutualRides().single().summary.name)
        assertTrue(bram.circles.rides().isEmpty() && bram.circles.list().isEmpty(), "the hidden circle stays hidden")

        // A fresh install with the same key gets its follows and its circle id back.
        val fresh = Rider("Anna", id = anna.id)
        assertEquals("pulled", fresh.follows.pull())
        assertEquals("Bram", fresh.follows.list().single().label)
        assertEquals(anna.circles.mutualId(), fresh.circles.mutualId())

        now += 1000
        anna.follows.unfollow(bram.pk)
        now += 1000
        bram.circles.refresh()
        assertFalse(bram.circles.isMutual(anna.pk))
        assertTrue(bram.circles.mutualRides().isEmpty())
    }

    @Test
    fun aLiveRideShowsInTheCircleAndEnds() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val id = together(anna, bram)
        anna.circles.setCategories(id, mapOf("power" to true, "hr" to false, "gps" to false))
        anna.live.start(id)
        anna.live.push(LiveBeaconSample(tMs = now.toDouble(), power = 220.0, hr = 150.0, speed = 9.0, dist = 5000.0))
        assertTrue(anna.live.tick())
        assertFalse(anna.live.tick(), "nothing new to send")
        assertEquals(anna.pk, bram.live.poll().single().rider)
        val p = bram.live.riders.value.single().point
        assertNull(p.hr, "heart rate is off for this circle")
        assertNull(p.power, "power goes only together with heart rate")
        assertTrue(bram.live.poll().isEmpty(), "known already")
        assertTrue(anna.live.poll().isEmpty(), "never the rider's own")

        now += 20_000
        anna.live.stop()
        assertFalse(anna.live.isActive)
        bram.live.poll()
        assertEquals("ended", bram.live.riders.value.single().point.status)
        now += 11 * 60_000
        bram.live.poll()
        assertTrue(bram.live.riders.value.isEmpty())
    }

    // --- figures on a profile --------------------------------------------------------------------

    private fun figures(n: Int, meters: Long = 5_000_000) = RiderCard(
        day = "2023-11-14",
        totals = CardTotals(2023, CardSum(n, meters, 720_000, 40_000), CardSum(n, meters, 720_000, 40_000), "2021-03-01"),
        weeks = CardWeeks("2023-08-28", List(12) { 5.0 }),
        form = CardForm(57.0, 69.0, -12.0),
        health = CardHealth("2023-11-14", hrv = 58, rhr = 49),
    )

    private suspend fun mutual(a: Rider, b: Rider) {
        a.follows.follow(b.pk, b.name)
        now += 1000
        b.circles.refresh()
        b.follows.follow(a.pk, a.name)
        now += 1000
        a.circles.refresh()
        now += 1000
        b.circles.refresh()
    }

    @Test
    fun followingBackAlwaysBringsTheKeyAlong() = runBlocking<Unit> {
        // The wraps come in a random order, so one pair proves little.
        repeat(8) { i ->
            val anna = Rider("Anna$i")
            val bram = Rider("Bram$i")
            mutual(anna, bram)
            assertNotNull(anna.circles.liveKeyOf(bram.circles.mutualId()))
        }
    }

    @Test
    fun mutualFollowersSeeTotalsAndHoursUntilTurnedOff() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val cleo = Rider("Cleo")
        mutual(anna, bram)
        cleo.follows.follow(anna.pk, "Anna")
        anna.figures = figures(200)
        now += 1000
        anna.cards.sync()
        bram.cards.sync()
        cleo.cards.sync()

        val seen = assertNotNull(bram.cards.cardOf(anna.pk, CardAudience.MUTUAL)).card
        assertEquals(5_000_000, seen.totals!!.thisYear.m)
        assertEquals(12, seen.weeks!!.hours.size)
        assertNull(seen.form, "only for a coach")
        assertNull(seen.health)
        assertNull(bram.cards.cardOf(anna.pk, CardAudience.PUBLIC), "nothing is public unless turned on")
        assertTrue(CardAudience.entries.all { cleo.cards.cardOf(anna.pk, it) == null }, "following one way shows nothing")

        now += 1000
        anna.cards.setParts(CardAudience.PUBLIC, CardParts(totals = true))
        cleo.cards.sync()
        assertEquals(200, cleo.cards.cardOf(anna.pk, CardAudience.PUBLIC)!!.card.totals!!.overall.n)
        assertNull(cleo.cards.cardOf(anna.pk, CardAudience.PUBLIC)!!.card.weeks)

        now += 1000
        anna.cards.setParts(CardAudience.PUBLIC, CardParts())
        anna.cards.setParts(CardAudience.MUTUAL, CardParts())
        cleo.cards.sync()
        bram.cards.sync()
        assertNull(cleo.cards.cardOf(anna.pk, CardAudience.PUBLIC), "taken back")
        assertNull(bram.cards.cardOf(anna.pk, CardAudience.MUTUAL), "taken back")
    }

    @Test
    fun aRiderNoLongerMutualGetsNoNewFigures() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val cleo = Rider("Cleo")
        mutual(anna, bram)
        mutual(anna, cleo)
        anna.figures = figures(200)
        now += 1000
        anna.cards.sync()
        bram.circles.refresh()
        bram.cards.sync()
        assertNotNull(bram.cards.cardOf(anna.pk, CardAudience.MUTUAL))

        now += 1000
        anna.follows.unfollow(bram.pk)
        anna.figures = figures(201, 6_000_000)
        now += 1000
        anna.cards.sync()
        // Even before Bram's app hears of it, the new figures have a key he does not have.
        bram.cards.sync()
        assertEquals(200, bram.cards.cardOf(anna.pk, CardAudience.MUTUAL)!!.card.totals!!.overall.n)
        now += 1000
        cleo.circles.refresh()
        cleo.cards.sync()
        assertEquals(201, cleo.cards.cardOf(anna.pk, CardAudience.MUTUAL)!!.card.totals!!.overall.n)
        bram.circles.refresh()
        assertNull(bram.cards.cardOf(anna.pk, CardAudience.MUTUAL))
    }

    @Test
    fun aCoachSeesMoreAndLosesItWhenItEnds() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val cleo = Rider("Cleo")
        assertFailsWith<ShareException> { anna.cards.setCoach(bram.pk, "Bram") }
        mutual(anna, bram)
        mutual(anna, cleo)
        anna.figures = figures(200)
        now += 1000
        anna.cards.setCoach(bram.pk, "Bram")
        now += 1000
        for (r in listOf(bram, cleo)) {
            r.circles.refresh()
            r.cards.sync()
        }
        assertEquals(listOf(anna.pk), bram.cards.coached().map { it.pubkey })
        val seen = bram.cards.cardOf(anna.pk, CardAudience.COACH)!!.card
        assertEquals(-12.0, seen.form!!.tsb)
        assertNull(seen.health, "health is off until turned on")
        assertTrue(cleo.cards.coached().isEmpty())
        assertNull(cleo.cards.cardOf(anna.pk, CardAudience.COACH))

        now += 1000
        anna.cards.setParts(CardAudience.COACH, anna.cards.shares().coachParts.copy(health = true))
        bram.cards.sync()
        assertEquals(58, bram.cards.cardOf(anna.pk, CardAudience.COACH)!!.card.health!!.hrv)

        // Unfollowing the coach ends it too.
        now += 1000
        anna.follows.unfollow(bram.pk)
        now += 1000
        anna.cards.sync()
        assertNull(anna.cards.shares().coach)
        now += 1000
        bram.circles.refresh()
        bram.cards.sync()
        assertTrue(bram.cards.coached().isEmpty())
        assertNull(bram.cards.cardOf(anna.pk, CardAudience.COACH))
    }

    @Test
    fun theRidersOtherDeviceFollowsTheSameChoices() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        mutual(anna, bram)
        anna.figures = figures(200)
        now += 1000
        anna.cards.sync()

        val tablet = Rider("Anna", id = anna.id)
        tablet.follows.pull()
        tablet.figures = figures(3, 1000)
        now += 1000
        tablet.circles.refresh()
        tablet.cards.sync()
        bram.cards.sync()
        assertEquals(200, bram.cards.cardOf(anna.pk, CardAudience.MUTUAL)!!.card.totals!!.overall.n, "the device that knows less leaves the figures alone")

        now += 1000
        anna.cards.setParts(CardAudience.MUTUAL, CardParts(weeks = true))
        tablet.cards.sync()
        assertEquals(CardParts(weeks = true), tablet.cards.shares().mutual)

        // A new device that has no connection yet doesn't start with the defaults.
        net.online = false
        val phone = Rider("Anna", id = anna.id)
        phone.figures = figures(500)
        phone.follows.pull()
        phone.cards.sync()
        assertNull(phone.vault.getItem(RiderCards.SENT_KEY))
        net.online = true

        // Without the server it can't know what was chosen since, so it sends nothing.
        net.online = false
        now += 3 * 86_400_000L
        tablet.cards.sync()
        net.online = true
        anna.cards.setParts(CardAudience.MUTUAL, CardParts())
        tablet.sharing.flush()
        bram.cards.sync()
        assertNull(bram.cards.cardOf(anna.pk, CardAudience.MUTUAL))
    }
}
