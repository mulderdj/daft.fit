package fit.daft.sync

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.ChallengeV2Input
import fit.daft.protocol.Challenges
import fit.daft.protocol.Circles
import fit.daft.protocol.LatLon
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.protocol.grading.SegmentMatcher
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.AcceptedInvite
import fit.daft.sync.social.CircleClaim
import fit.daft.sync.social.ChallengeRide
import fit.daft.sync.social.ChallengesManager
import fit.daft.sync.social.ClaimResult
import fit.daft.sync.social.ClubTrust
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.ReceivedInvite
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.sync.social.ShareException
import fit.daft.sync.social.SharePosts
import fit.daft.sync.social.SignAsk
import fit.daft.sync.social.SignOutcome
import fit.daft.sync.social.SignRequests
import fit.daft.sync.social.StudioBundle
import fit.daft.sync.social.WitnessCheck
import fit.daft.sync.social.Witnessing
import fit.daft.training.fit.FitRecords
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Challenges from making one to a witnessed medal, between riders who only share a relay and a file server. */
class ChallengesTest {
    private val start = 1_700_000_000_000L
    private var now = start
    private val net = FakeNetwork()

    private inner class Rider(val name: String, val vault: InMemoryVaultKeyValue = InMemoryVaultKeyValue()) {
        val id = Nip01.generateIdentity()
        val pk get() = id.pubkey
        val env = createTempSyncEnv("ch-$name")
        val clock = { now }
        val key = { id.secretKey.copyOf() }
        val sharing = SharingController(
            storage = vault, outbox = ShareOutbox(RiderDatabaseManager(env.context, env.driver).open("default").syncOutboxDao(), clockMs = clock, delayFn = {}),
            getSecretKey = key, socketFactory = net.sockets, httpClient = net.http(), nowS = { now / 1000 },
        )
        val posts = SharePosts(sharing, vault, { emptyList() }, clock)
        val circles: ShareCirclesManager = ShareCirclesManager(
            sharing, vault, key, { pk }, { posts.getSettings() }, { name }, { emptyList() }, clock, onWitness = { challenges.takeWitness(it) },
        )
        var leaders: Map<String, String> = emptyMap()
        val clubs = ClubsManager(vault, sharing, key, { pk }, { leaders }, clock)
        val challenges: ChallengesManager = again()
        fun again() = ChallengesManager(vault, sharing, clubs, { pk }, { circles.peers() }, null, clock)
        val rides = HashMap<String, ChallengeRide>()
        val witnessing = Witnessing(circles, challenges, { pk }, key) { id, bytes ->
            val r = FitRecords.readRide(bytes)
            ChallengeRide(
                id,
                GradeRideInput(startMs = r.start ?: 0L, sport = r.sport, ftp = r.ftp, samples = r.samples.mapIndexed { t, s -> GradeSample(t.toDouble(), s.power, s.heartRate, s.cadence, s.speed, s.distance, s.altitude, s.lat, s.lon) }),
                bytes, workout = r.workout, laps = r.laps,
            )
        }
        val signing = SignRequests(challenges, circles, witnessing) { rides[it] }

        init {
            sharing.setEndpoints(ShareEndpoints(relays = listOf("wss://relay.example"), blossom = listOf("https://files.example")))
        }
    }

    private fun ride(id: String, seconds: Int, watts: Double = 200.0, at: Long = now) = ChallengeRide(
        id, GradeRideInput(startMs = at, sport = "cycling", ftp = 250.0, samples = (0 until seconds).map { GradeSample(it.toDouble(), power = watts, heartRate = 140.0, speed = 10.0, distance = it * 10.0) }),
        id.encodeToByteArray(), GradeAthlete(ftp = 250.0),
    )

    private val hour = ChallengeRules(id = "0123456789abcdef", title = "One hour", tier = "silver", sport = "cycling", minDurationS = 3600)

    private fun effort(id: String = "00000000000000aa", bronze: Double = 180.0, silver: Double = 220.0) = ChallengeV2Input(
        id = id, title = "Five minutes", sport = "cycling",
        spec = ChallengeSpecV2(block = BlockSpec.BestEffort("absolute", "power_w", 300, MedalThresholds(bronze = bronze, silver = silver))),
    )

    @Test
    fun aMedalIsEarnedKeptUpgradedAndPublished() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val c = anna.challenges.createV2(effort())
        assertTrue(anna.challenges.isJoined(c.coordinate))
        now += 1000

        val first = anna.challenges.autoGrade(flowOf(ride("r1", 900, 190.0), ride("early", 900, 400.0, at = start - 5_000_000)))
        assertEquals("bronze", first.newlyEarned.single().medal, "a ride from before joining doesn't count")
        assertEquals("silver", first.progress.getValue(c.coordinate).next!!.medal)
        assertEquals(listOf("r1", "early"), anna.challenges.efforts(c.coordinate)!!.list.map { it.rideId }, "but it is one of the rider's own tries")
        assertEquals("early", anna.challenges.efforts(c.coordinate)!!.best!!.rideId)
        assertTrue(anna.challenges.awards().isEmpty(), "nothing is published by itself")
        assertTrue(anna.challenges.autoGrade(flowOf(ride("r1", 900, 190.0))).newlyEarned.isEmpty())

        val bronze = anna.challenges.publishAward(c.coordinate)
        now += 1000
        val better = anna.challenges.autoGrade(flowOf(ride("r2", 900, 230.0))).newlyEarned.single()
        assertEquals("silver", better.medal)
        assertEquals("bronze", better.upgradedFrom)
        assertEquals(bronze.id, better.supersededEventId)
        val silver = anna.challenges.publishAward(c.coordinate)
        assertEquals(silver.id, anna.challenges.publishAward(c.coordinate).id, "published once")

        // Kept over a restart, checked again from its signature.
        val later = anna.again()
        assertEquals(listOf(silver.id), later.awards(anna.pk).map { it.award.id })
        assertEquals("r2", later.awards().single().rideId)
        assertEquals("silver", later.earned().single().award!!.award.proof.medal)
        assertEquals(ClubTrust.PERSONAL, later.awards().single().trust)
    }

    @Test
    fun aTryInAnotherSportIsSaidAndCountsOnceTheSportIsChanged() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val track = (0..100).map { LatLon(45.0 + it * 10 / 111_195.0, 5.7) }
        val seg = SegmentMatcher.segmentFromTrack(track)
        fun segment(sport: String) = ChallengeV2Input(
            id = "00000000000000bb", title = "The fort", sport = sport,
            spec = ChallengeSpecV2(
                block = BlockSpec.Segment(
                    polyline = seg.polyline, lengthM = seg.lengthM, startBearingDeg = seg.startBearingDeg, finishBearingDeg = seg.finishBearingDeg,
                    gateM = seg.gateM, corridorM = seg.corridorM, minCoveragePct = seg.minCoveragePct, medals = MedalThresholds(bronze = 900.0),
                ),
            ),
        )
        val run = ChallengeRide(
            "run", GradeRideInput(startMs = start - 5_000_000, sport = "running", samples = track.mapIndexed { t, p -> GradeSample(t * 4.0, lat = p.lat, lon = p.lon) }),
            "run".encodeToByteArray(), GradeAthlete(),
        )
        val c = anna.challenges.createV2(segment("cycling"))
        val before = anna.challenges.autoGrade(flowOf(run)).progress.getValue(c.coordinate)
        assertNull(before.value, "a run is no best on a cycling challenge")
        assertEquals(1, before.otherSport)
        assertTrue(anna.challenges.efforts(c.coordinate)!!.list.isEmpty())

        now += 1000
        anna.challenges.createV2(segment("running"))
        val after = anna.challenges.autoGrade(flowOf(run)).progress.getValue(c.coordinate)
        assertEquals(400.0, after.value!!, 5.0)
        assertEquals(0, after.otherSport)
        assertEquals(listOf("run"), anna.challenges.efforts(c.coordinate)!!.list.map { it.rideId })
    }

    @Test
    fun anEditedChallengeKeepsItsIdAndMarksOldMedals() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val c = anna.challenges.createV2(effort())
        assertIs<AcceptedInvite.Joined>(bram.challenges.acceptInvite(Challenges.inviteLink(c.event)))
        now += 1000
        bram.challenges.autoGrade(flowOf(ride("b1", 900, 190.0)))
        val since = bram.challenges.joinedAt(c.coordinate)
        val edited = anna.challenges.createV2(effort(bronze = 200.0, silver = 240.0))
        assertEquals(c.coordinate, edited.coordinate)
        bram.challenges.keepDefinition(edited.event)
        assertEquals(since, bram.challenges.joinedAt(c.coordinate))
        assertTrue(bram.challenges.earned().single().earlierRules)
        assertTrue(bram.challenges.efforts(c.coordinate)!!.list.isEmpty())
        bram.challenges.keepDefinition(c.event)
        assertEquals(edited.event.id, bram.challenges.definition(c.coordinate)!!.event.id, "an older version never replaces a newer one")

        assertFailsWith<ShareException> { bram.challenges.withdraw(c.coordinate) }
        anna.challenges.withdraw(c.coordinate)
        assertNull(anna.challenges.definition(c.coordinate))
        assertFailsWith<ShareException> { anna.challenges.keepDefinition(edited.event) }
    }

    @Test
    fun aSegmentIsRiddenAndAQuestRollsUpItsStages() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val line = (0..60).map { LatLon(52.0 + it * 0.0002, 5.0) }
        val meta = SegmentMatcher.segmentFromTrack(line)
        val seg = anna.challenges.createV2(
            ChallengeV2Input(
                id = "00000000000000bb", title = "The dyke", sport = "cycling",
                spec = ChallengeSpecV2(block = BlockSpec.Segment(null, meta.lengthM, meta.startBearingDeg, meta.finishBearingDeg, 30, 40, 90, null, MedalThresholds(bronze = 400.0))),
            ),
            asset = Challenges.encodePolyline(line),
        )
        val five = anna.challenges.createV2(effort())
        val quest = anna.challenges.createV2(
            ChallengeV2Input(id = "00000000000000cc", title = "Both", sport = "cycling", spec = ChallengeSpecV2(block = BlockSpec.Quest("all", parts = listOf(seg.coordinate, five.coordinate), medalRule = "lowest"))),
        )
        now += 1000
        val gps = (0..240).map { t -> GradeSample(t.toDouble(), power = 100.0, lat = 51.999 + t * 0.00006, lon = 5.0) }
        val done = anna.challenges.autoGrade(flowOf(ChallengeRide("gps", GradeRideInput(startMs = now, sport = "cycling", samples = gps), byteArrayOf(1), GradeAthlete(ftp = 250.0))))
        assertEquals(listOf(seg.coordinate), done.newlyEarned.map { it.coordinate })
        assertEquals(five.coordinate, anna.challenges.questStages().single().next.single().coordinate)
        val all = anna.challenges.autoGrade(flowOf(ride("r2", 900, 230.0)))
        assertEquals(setOf(five.coordinate, quest.coordinate), all.newlyEarned.map { it.coordinate }.toSet())
        assertEquals("bronze", anna.challenges.questStages().single().medal)
    }

    @Test
    fun aCircleWitnessesAMedalAndSeesTheStandings() = runBlocking<Unit> {
        val anna = Rider("Anna")
        val bram = Rider("Bram")
        val id = anna.circles.create("Sunday club").id
        val p = assertNotNull(Circles.parseCircleInviteUrl(anna.circles.inviteUrl(id)))
        bram.circles.accept(ReceivedInvite(p.circle, p.owner, p.name, p.code, p.mutual))
        anna.circles.refresh()
        anna.circles.approve(id, bram.pk)
        now += 1000
        bram.circles.refresh()

        val c = anna.challenges.create(hour)
        anna.circles.post(id, "Who joins?", challenge = c.event)
        now += 1000
        bram.circles.refresh()
        bram.challenges.keepDefinition(bram.circles.notes().single().challenge!!, join = true)
        bram.leaders = mapOf(anna.pk to "Sunday club")
        now += 1000

        // Bram rides an hour, publishes the medal and shares the ride with its file and claim.
        assertIs<ClaimResult.Failed>(bram.challenges.claimRegraded(c.coordinate, flowOf(ride("short", 600))))
        val claim = assertIs<ClaimResult.Passed>(bram.challenges.claimRegraded(c.coordinate, flowOf(ride("long", 3700)))).award
        assertEquals(ClubTrust.CURATED, bram.challenges.awards().single().trust, "an owner of a circle of his made it")
        val samples = (0 until 3700).map { SampleToShare(t = it.toDouble(), power = 200.0, heartRate = 140.0, distance = it * 10.0) }
        bram.circles.share(
            id, "long", RideToShare(sport = "cycling", name = "Hour", startMs = now.toDouble(), durationS = 3700.0), samples, withFile = true,
            claim = CircleClaim(c.coordinate, claim.proofJson), ftp = 250.0,
        )
        anna.circles.refresh()
        val post = anna.circles.rides().single()
        assertEquals(c.coordinate, post.claim!!.coordinate)
        assertEquals(WitnessCheck.OK, anna.witnessing.check(post))
        assertEquals(WitnessCheck.OWN_RIDE, bram.witnessing.check(bram.circles.rides().single()))
        now += 1000
        assertEquals(SignOutcome.Done, anna.signing.run(SignAsk.WitnessRide(id, post.post)))
        bram.circles.refresh()
        val marked = bram.challenges.awards(bram.pk).single()
        assertEquals(anna.pk, marked.award.witnesses.single().pubkey)
        assertEquals("long", marked.rideId)

        val rows = anna.challenges.standings(c.coordinate, listOf(anna.pk, bram.pk))
        assertEquals(bram.pk, rows.single().athlete)
        assertEquals("silver", rows.single().medal)
        assertEquals(1, rows.single().witnesses)
        bram.challenges.publishTrophyCase(listOf(marked.award.id))
        assertEquals(listOf(marked.award.id), bram.challenges.trophySelection())
    }

    @Test
    fun aClubIsFollowedFromItsCard() = runBlocking<Unit> {
        val club = Rider("Club")
        val bram = Rider("Bram")
        val c = club.challenges.create(hour)
        val link = club.challenges.createClub("Alpine CC")
        val got = assertIs<AcceptedInvite.Club>(bram.challenges.acceptInvite(link))
        assertEquals("Alpine CC", got.name)
        assertEquals(listOf(c.coordinate), got.challenges.map { it.coordinate })
        assertNull(bram.challenges.joinedAt(c.coordinate), "following a club joins nothing")
        assertEquals("Alpine CC", bram.clubs.nameOf(club.pk))
        bram.clubs.setSync(true)
        assertNotNull(bram.clubs.push())
        bram.clubs.unsubscribe(club.pk)
        assertEquals(listOf("Alpine CC"), bram.clubs.pull().map { it.name })
    }

    @Test
    fun aComputerAsksAndThePhoneGradesAndSigns() = runBlocking<Unit> {
        val phone = Rider("Phone")
        val line = Challenges.encodePolyline((0..60).map { LatLon(52.0 + it * 0.0002, 5.0) })
        val input = effort().copy(
            spec = ChallengeSpecV2(block = BlockSpec.Segment(null, 1335, 0, 0, 30, 40, 90, null, MedalThresholds(bronze = 400.0))),
        )
        val circle = phone.circles.create("Sunday club").id
        val bundle = StudioBundle.build(input, line.encodeToByteArray(), listOf(circle), "Try this")
        val request = JsonObject(mapOf("type" to JsonPrimitive("studio-publish"), "bundle" to bundle))
        val ask = assertIs<SignAsk.PublishStudio>(SignAsk.read(request))
        assertEquals(SignOutcome.Done, phone.signing.run(ask))
        val made: Challenge = phone.challenges.definitions().single()
        assertNotNull(phone.challenges.assetsOf(made))
        assertEquals("Try this", phone.circles.notes().single().text)

        // Changed on the way, or with more than it should have: refused.
        val asset = (bundle["assets"] as JsonArray).single().jsonObject
        fun with(k: String, v: kotlinx.serialization.json.JsonElement) = StudioBundle.check(JsonObject(bundle + (k to v)))
        assertNull(with("assets", JsonArray(listOf(JsonObject(asset + ("base64" to JsonPrimitive("dGFtcGVyZWQ=")))))))
        assertNull(with("assets", JsonArray(emptyList())))
        assertNull(with("extra", JsonPrimitive(1)))
        assertNull(SignAsk.read(JsonObject(request + ("medal" to JsonPrimitive("gold")))))

        val c = phone.challenges.create(hour)
        now += 1000
        phone.rides["short"] = ride("short", 600)
        phone.rides["long"] = ride("long", 3700)
        fun claim(id: String) = SignAsk.read(JsonObject(mapOf("type" to "claim", "coordinate" to c.coordinate, "rideId" to id).mapValues { JsonPrimitive(it.value) }))!!
        assertEquals(listOf("duration"), assertIs<SignOutcome.Failed>(phone.signing.run(claim("short"))).reasons)
        assertTrue(phone.challenges.awards().isEmpty())
        assertEquals(SignOutcome.Done, phone.signing.run(claim("long")))
        assertEquals("long", phone.challenges.awards().single().rideId)

        // The computer keeps the phone's copy, each event checked by its signature.
        val computer = Rider("Computer")
        assertEquals(3, computer.challenges.adoptReplica(phone.challenges.replicaRecords()))
        assertEquals(0, computer.challenges.adoptReplica(phone.challenges.replicaRecords()))
        assertEquals(phone.challenges.joinedAt(c.coordinate), computer.challenges.joinedAt(c.coordinate))

        phone.signing.run(SignAsk.Withdraw(made.coordinate))
        assertTrue(phone.circles.notes().isEmpty(), "its posts go too")
    }
}
