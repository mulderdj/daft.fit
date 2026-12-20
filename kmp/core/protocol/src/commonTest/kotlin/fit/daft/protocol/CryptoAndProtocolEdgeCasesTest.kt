package fit.daft.protocol

import fit.daft.protocol.crypto.ActivityCrypto
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.crypto.Nip19Entity
import fit.daft.protocol.crypto.Nip44
import fit.daft.protocol.crypto.Nip49
import fit.daft.protocol.crypto.Nip49ErrorCode
import fit.daft.protocol.crypto.Nip49Exception
import fit.daft.protocol.crypto.Nip59
import fit.daft.protocol.crypto.VerifyActivityEventResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CryptoAndProtocolEdgeCasesTest {
    private val aliceSk = ByteEncoding.hexToBytes("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")
    private val bobSk = ByteEncoding.hexToBytes("2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40")
    private val devSk = ByteEncoding.hexToBytes("4142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f60")
    private val alicePk by lazy { Nip01.derivePublicKey(aliceSk) }
    private val bobPk by lazy { Nip01.derivePublicKey(bobSk) }
    private val devPk by lazy { Nip01.derivePublicKey(devSk) }

    @Test
    fun tamperedSchnorrSignatureAndFreshCopyCheck() {
        val ev = Nip01.finalizeEvent(
            NostrEventTemplate(1, 1800000000L, listOf(listOf("t", "test")), "hello"),
            aliceSk,
        )
        assertTrue(Nip01.verifyEvent(ev))
        val badSig = ev.copy(sig = ev.sig.dropLast(1) + if (ev.sig.last() == '0') '1' else '0')
        assertFalse(Nip01.verifyEvent(badSig))
        val badContent = ev.copy(content = "tampered")
        assertFalse(Nip01.verifyEvent(badContent))
    }

    @Test
    fun nip19AllSixEntitiesRoundTrip() {
        val eventId = "a".repeat(64)
        val relays = listOf("wss://relay.damus.io", "wss://nos.lol")

        val npub = Nip19.npubEncode(alicePk)
        assertEquals(Nip19Entity.NPub(alicePk), Nip19.decode(npub))

        val nsec = Nip19.nsecEncode(aliceSk)
        val decNsec = assertIs<Nip19Entity.NSec>(Nip19.decode(nsec))
        assertContentEquals(aliceSk, decNsec.secretKey)

        val note = Nip19.noteEncode(eventId)
        assertEquals(Nip19Entity.Note(eventId), Nip19.decode(note))

        val nprofile = Nip19.nprofileEncode(alicePk, relays)
        assertEquals(Nip19Entity.NProfile(alicePk, relays), Nip19.decode(nprofile))

        val nevent = Nip19.neventEncode(eventId, relays, alicePk, 1301)
        assertEquals(Nip19Entity.NEvent(eventId, relays, alicePk, 1301), Nip19.decode(nevent))

        val naddr = Nip19.naddrEncode("daft.fit:challenge:0123456789abcdef", alicePk, 30009, relays)
        assertEquals(Nip19Entity.NAddr("daft.fit:challenge:0123456789abcdef", alicePk, 30009, relays), Nip19.decode(naddr))
    }

    @Test
    fun nip44RejectsBadMacPaddingVersionAndHashPrefix() {
        val ckAB = Nip44.getConversationKey(aliceSk, bobPk)
        val ckBA = Nip44.getConversationKey(bobSk, alicePk)
        assertContentEquals(ckAB, ckBA)

        val ct = Nip44.encrypt("Secret ride telemetry", ckAB)
        assertEquals("Secret ride telemetry", Nip44.decrypt(ct, ckBA))

        val raw = ByteEncoding.base64ToBytes(ct)
        // Tamper MAC
        val badMac = raw.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        assertFailsWith<IllegalArgumentException> { Nip44.decrypt(ByteEncoding.bytesToBase64(badMac), ckBA) }
        // Wrong version
        val badVer = raw.copyOf().apply { this[0] = 0x01 }
        assertFailsWith<IllegalArgumentException> { Nip44.decrypt(ByteEncoding.bytesToBase64(badVer), ckBA) }
        // Reject '#' prefix
        assertFailsWith<IllegalArgumentException> { Nip44.decrypt("#$ct", ckBA) }
        // Wrong padding
        assertFailsWith<IllegalArgumentException> {
            val bad = ByteArray(34)
            bad[0] = 0; bad[1] = 1; bad[2] = 'x'.code.toByte(); bad[5] = 1
            Nip44.unpad(bad)
        }
        assertEquals(32, Nip44.calcPaddedLen(1))
        assertEquals(64, Nip44.calcPaddedLen(33))
        assertEquals(384, Nip44.calcPaddedLen(350))
    }

    @Test
    fun nip49NonAsciiNfkcAndMaxLogN() {
        val composed = "caf\u00e9-passphrase-2026"
        val decomposed = "cafe\u0301-passphrase-2026"
        val ncryptsec = Nip49.encryptSecretKey(aliceSk, decomposed, logN = 16)
        val dec = Nip49.decryptSecretKey(ncryptsec, composed)
        assertContentEquals(aliceSk, dec.secretKey)
        assertEquals(alicePk, dec.pubkey)
        val err = assertFailsWith<Nip49Exception> { Nip49.decryptSecretKey(ncryptsec, decomposed, maxLogN = 15) }
        assertEquals(Nip49ErrorCode.UNSUPPORTED_LOG_N, err.code)
        assertFailsWith<Nip49Exception> { Nip49.decryptSecretKey(ncryptsec, "wrong-password") }
    }

    @Test
    fun manifestUtf8ByteLimit8192Vs8193MultiByte() {
        fun makeManifest(note: String): ActivityManifestV1 = ActivityManifestV1(
            sport = "cycling",
            startTime = 1800000000L,
            endTime = 1800003600L,
            durationS = 3600L,
            distanceM = 30000.0,
            elevationGainM = 200.0,
            preview = ActivityPreviewV1(segments = emptyList(), bbox = null),
            extensions = mapOf("note" to JsonPrimitive(note)),
            blob = BlobReferenceV1(hash = "0".repeat(64), sizeBytes = 100L),
            privacy = ActivityPrivacyV1(mode = "public", redacted = true),
        )
        val baseLen = Nip01.utf8ByteLength(Nip01.json.encodeToString(ActivityManifestV1.serializer(), makeManifest("")))
        val remaining = ProtocolKinds.MANIFEST_MAX_BYTES - baseLen
        // Multi-byte 'é' (2 UTF-8 bytes each)
        val evenFill = remaining / 2
        val padAscii = if (remaining % 2 == 1) "a" else ""
        val exactNote = "é".repeat(evenFill) + padAscii
        val exactEvent = Nip01.createActivityEvent(makeManifest(exactNote), aliceSk, 1800000000L)
        assertEquals(8192, Nip01.utf8ByteLength(exactEvent.content))
        assertIs<VerifyActivityEventResult.Ok>(Nip01.verifyActivityEvent(exactEvent))

        val overNote = exactNote + "x"
        assertFailsWith<ManifestSizeException> {
            Nip01.createActivityEvent(makeManifest(overNote), aliceSk, 1800000000L)
        }
    }

    @Test
    fun redactForShareTrimsZonesAndDropsUnderTwoFixes() {
        val base = SharePrivacy.defaultShareSettings()
        val withGps = base.copy(
            categories = base.categories.copy(circle = base.categories.circle.copy(gps = true, elevation = true)),
            zones = listOf(PrivacyZone(48.8566, 2.3522, 300.0)),
            trimM = 200,
        )
        val ride = RideToShare(sport = "virtual_ride", name = "Test", startMs = 1800000000000.0, durationS = 600.0)
        // 10 points spaced ~111 m north-south (0.001 deg lat ≈ 111 m)
        val samples = List(10) { i ->
            SampleToShare(t = i.toDouble(), lat = 48.8566 + i * 0.001, lon = 2.3522, altitude = 30.0 + i, power = 200.0)
        }
        val redacted = assertNotNull(SharePrivacy.redactForShare(ride, samples, "circle", withGps))
        assertEquals("cycling", redacted.summary.sport)
        assertTrue(redacted.hasRoute)
        // Start points inside zone/trim must omit lat, lon, AND altitude.
        assertFalse("lat" in redacted.samples[0])
        assertFalse("altitude" in redacted.samples[0])
        // Last point trimmed
        assertFalse("lat" in redacted.samples.last())
        // Middle points keep lat/lon/altitude
        assertTrue("lat" in redacted.samples[5])
        assertTrue("altitude" in redacted.samples[5])

        // Fewer than 2 surviving fixes drops the entire route
        val shortRide = SharePrivacy.redactForShare(ride, samples.take(3), "circle", withGps)!!
        assertFalse(shortRide.hasRoute)
        assertTrue(shortRide.samples.all { "lat" !in it })
    }

    @Test
    fun pairingV2ReplayTamperAndMaxBadAttempts() {
        val fp = ByteArray(32) { 0x11 }
        val phone = PairingV2.createPhonePairing(fp, listOf("192.168.1.5"), 48731, alicePk, now = 1800000000L)
        val comp = PairingV2.createComputerPairing(phone.uri, devSk, "Workstation", now = 1800000000L)

        // Wrong hello closes after 5 bad attempts
        val badHello = comp.hello.copy(mac = "00".repeat(32))
        repeat(PairingV2.PAIRING_V2_MAX_BAD_ATTEMPTS) {
            assertFailsWith<PairingException> { phone.receiveHello(badHello, now = 1800000001L) }
        }
        assertEquals("closed", phone.state)

        // Channel replay & tamper close immediately
        val p2 = PairingV2.createPhonePairing(fp, listOf("192.168.1.5"), 48731, alicePk, now = 1800000000L)
        val c2 = PairingV2.createComputerPairing(p2.uri, devSk, "Workstation", now = 1800000000L)
        p2.receiveHello(c2.hello, now = 1800000001L)
        val app = p2.approve(now = 1800000002L)
        val ca = c2.acceptApproval(app.frame)
        val f0 = ca.channel.sealJson("""{"type":"ping"}""")
        assertEquals("""{"type":"ping"}""", app.channel.openJson(f0))
        val replay = assertFailsWith<PairingException> { app.channel.openJson(f0) }
        assertEquals(PairingErrorCode.OUT_OF_ORDER, replay.code)
        assertTrue(app.channel.closed)
    }

    @Test
    fun deviceSyncWriteGateSecretsAndBlobSyncRoundTrip() = runBlocking {
        // assertNoSecrets rejects secret field names and nsec/bearer values
        assertFailsWith<PairingException> { DeviceSync.assertNoSecrets(buildJsonObject { put("api_key", "abc") }) }
        assertFailsWith<PairingException> { DeviceSync.assertNoSecrets("leaked bearer abcdefghijklmnopqrstuvwx") }
        assertFailsWith<PairingException> { DeviceSync.assertNoSecrets(Nip19.nsecEncode(aliceSk)) }

        // Merge respects tombstones as final
        val state = CollectionState()
        val rule = DeviceSync.SYNC_COLLECTIONS.getValue("plan")
        DeviceSync.mergeCollection(
            state,
            CollectionBatch(records = listOf(SyncRecord("p1", 10L, buildJsonObject { put("n", "a") }))),
            rule,
        )
        DeviceSync.mergeCollection(state, CollectionBatch(tombstones = listOf(SyncTombstone("p1", 20L))), rule)
        DeviceSync.mergeCollection(
            state,
            CollectionBatch(records = listOf(SyncRecord("p1", 99L, buildJsonObject { put("n", "b") }))),
            rule,
        )
        assertTrue("p1" !in state.records)
        assertEquals(20L, state.tombstones["p1"])

        // WriteGate + DeviceRelay sign-in + write event + blob transfer
        val fp = ByteArray(32) { 0x22 }
        val grantId = "ab".repeat(16)
        val grant = DeviceGrant(grantId, devPk, "Desk", "read", listOf("read", "write:plan"), alicePk, 1800000000L)
        val pSignIn = DeviceRelay.createPhoneSignIn(fp)
        val cSignIn = DeviceRelay.createComputerSignIn(pSignIn.challengeHex, pSignIn.phoneKeyHex, fp, grantId, alicePk, devSk)
        val phoneRes = pSignIn.accept(Nip01.json.parseToJsonElement(Nip01.json.encodeToString(NostrEvent.serializer(), cSignIn.replyEvent)), { if (it == grantId) grant else null }, alicePk)
        val welcomeFrame = phoneRes.channel.seal(DeviceRelay.welcomeMessage(grant, listOf("192.168.1.5"), 48731))
        val compRes = cSignIn.open(welcomeFrame)
        assertEquals(grantId, compRes.welcome.grant.id)

        var applied = 0
        val responder = DeviceSync.createPhoneSyncResponder(
            channel = phoneRes.channel,
            rider = alicePk,
            source = object : PhoneDataSource {
                override suspend fun collect(collections: List<String>) = CollectedPhoneData(emptyMap(), 1L)
                override suspend fun rideFile(ride: String) = if (ride == "r1") ByteArray(1000) { (it % 251).toByte() } else null
            },
            fileChunkBytes = 400,
            gate = object : WriteGate {
                override fun grant() = grant
                override suspend fun apply(write: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
                    if (!allowed()) return GateApplyResult.Rejected(WriteCode.REVOKED)
                    applied++
                    return GateApplyResult.Ok
                }
            },
        )
        val writeEv = DeviceRelay.createWriteEvent("plan", "s1", data = buildJsonObject { put("title", "VO2") }, grantId = grantId, deviceSecretKey = devSk)
        val writeJson = """["EVENT",${Nip01.json.encodeToString(NostrEvent.serializer(), writeEv)}]"""
        val wOut = responder.handle(compRes.channel.sealJson(writeJson))
        assertEquals(1, applied)
        val parsedOk = assertNotNull(DeviceRelay.readOk(compRes.channel.openElement(wOut.frames.single())))
        assertTrue(parsedOk.ok)

        // Chunked blob-req round-trip
        val bOut = responder.handle(compRes.channel.sealJson("""{"type":"blob-req","ride":"r1"}"""))
        val asm = BlobAssembler("r1")
        var step: AssemblerStep = AssemblerStep.Pending
        for (f in bOut.frames) {
            step = asm.accept(compRes.channel.openElement(f))
        }
        val done = assertIs<AssemblerStep.Complete>(step)
        assertContentEquals(ByteArray(1000) { (it % 251).toByte() }, done.bytes)
    }

    @Test
    fun remainingProtocolModulesRoundTrip() {
        // WorkoutRecord + RelayLists + FollowList + Circles + LiveBeacon + Challenges binary/pointer QR
        val ride = RideToShare("running", "Track 5k", 1800000000000.0, 1200.0, 5000.0, 20.0, null, null, 160.0, 180.0, 40.0)
        val s = SharePrivacy.defaultShareSettings().let { it.copy(categories = it.categories.copy(public = it.categories.public.copy(hr = true))) }
        val red = assertNotNull(SharePrivacy.redactForShare(ride, emptyList(), "public", s))
        val wrEv = Nip01.finalizeEvent(WorkoutRecord.buildWorkoutRecord(red, "dtag1", nowS = 1800000100L), aliceSk)
        val post = assertNotNull(WorkoutRecord.parseWorkoutRecord(wrEv))
        assertEquals("running", post.exercise)
        assertEquals(5000L, post.distanceM)
        assertEquals(1200L, post.durationS)

        val rlEv = Nip01.finalizeEvent(RelayLists.relayListTemplate(listOf("wss://relay.damus.io", "ws://192.168.1.1"), 1800000000L), aliceSk)
        val rl = assertNotNull(RelayLists.readRelayList(rlEv))
        assertEquals(listOf("wss://relay.damus.io"), rl.relays)
        val rLink = RelayLists.riderLink(alicePk, "Alice", listOf("wss://nos.lol"))
        assertEquals(alicePk, RelayLists.parseRider(rLink)?.pubkey)
        assertEquals(alicePk, RelayLists.parseRider(Nip19.npubEncode(alicePk))?.pubkey)

        val flEv = FollowLists.signFollowList(FollowList(1800000000000L, "aa".repeat(16), listOf(Follow(bobPk, "Bob", 1800000000000L))), aliceSk, 1800000000L)
        assertEquals(listOf(bobPk), FollowLists.openFollowList(flEv, aliceSk, alicePk)?.follows?.map { it.pubkey })
        assertNull(FollowLists.openFollowList(flEv, bobSk, alicePk))

        val circleId = "11".repeat(16)
        val epoch = "22".repeat(8)
        val epochKey = Circles.newEpochKey()
        val inviteWrap = Circles.wrapCircleMessage(CircleMessage.Invite(circleId, "Club", "33".repeat(16), false), aliceSk, bobPk, 1800000000L)
        val unwrapped = assertNotNull(Circles.unwrapCircleMessage(inviteWrap, bobSk))
        assertEquals(alicePk, unwrapped.from)
        assertIs<CircleMessage.Invite>(unwrapped.msg)
        val postEv = Nip01.finalizeEvent(Circles.buildCirclePost(circleId, "44".repeat(16), epoch, epochKey, """{"v":1,"note":{"type":"post","text":"Hi!"}}""", 1800000000L), aliceSk)
        assertNotNull(Circles.openCirclePost(postEv) { c, e -> if (c == circleId && e == epoch) epochKey else null })
        val cUrl = Circles.circleInviteUrl(circleId, alicePk, "Club", "33".repeat(16), true, listOf("wss://nos.lol"))
        assertEquals(circleId, Circles.parseCircleInviteUrl(cUrl)?.circle)

        val beacon = "55".repeat(16)
        val sess = LiveBeacon.newSessionKey()
        val binding = Nip01.finalizeEvent(LiveBeacon.liveBindingTemplate(beacon, sess.pubkey, circleId, epoch, 1800000000L), aliceSk)
        val pt = LiveBeacon.redactLivePoint(t = 1800000000000.0, lat = 48.86, lon = 2.35, power = 240.0, zones = emptyList(), trimM = 0, gps = true, powerHr = true, seq = 1)
        val liveEv = LiveBeacon.signLiveEvent(LiveBeacon.buildLiveEvent(beacon, epochKey, binding, pt, 1800000000L), sess.secretKey)
        val tag = LiveBeacon.liveCircleTag(epochKey)
        val opened = assertNotNull(LiveBeacon.openLiveEvent(liveEv, { if (it == tag) LiveCircleInfo(circleId, epoch, epochKey, listOf(alicePk)) else null }, nowS = 1800000005L))
        assertEquals(alicePk, opened.rider)
        assertEquals(240, opened.point.power)

        // Challenges v1 + v2 + compact QR + pointer link + club card + witness + award
        val chV1 = Nip01.finalizeEvent(
            Challenges.buildChallengeTemplate(
                ChallengeRules(id = "0123456789abcdef", title = "Century", description = "Ride 100k", tier = "gold", sport = "cycling", minDistanceM = 100_000, maxDriftTenths = 45, emblem = ChallengeEmblem("shield", "#ff5500")),
                1800000000L,
            ),
            aliceSk,
        )
        val decodedV1 = assertNotNull(Challenges.decodeChallenge(Challenges.encodeChallenge(chV1)))
        assertEquals("Century", decodedV1.rules.title)
        assertEquals(45, decodedV1.rules.maxDriftTenths)
        val linkV1 = Challenges.inviteLink(chV1)
        assertIs<Invite.ChallengeInvite>(Challenges.readInviteLink(linkV1))

        val chV2 = Nip01.finalizeEvent(
            Challenges.buildChallengeV2Template(
                ChallengeV2Input(
                    id = "fedcba9876543210",
                    title = "Climb Month",
                    sport = "cycling",
                    spec = ChallengeSpecV2(
                        env = "outdoor",
                        window = DateWindow.Dates("2026-06-01", "2026-06-30", true),
                        limits = RideLimits(maxAvgHrBpm = 160),
                        block = BlockSpec.Totals("climb_m", MedalThresholds(bronze = 1000.0, silver = 2000.0, gold = 3000.0), minSessionS = 1800),
                    ),
                ),
                1800000000L,
            ),
            aliceSk,
        )
        val decodedV2 = assertNotNull(Challenges.decodeChallenge(Challenges.encodeChallenge(chV2)))
        assertEquals(2, decodedV2.version)
        val ptrLink = Challenges.pointerInviteLink(chV2, relayHint = "wss://relay.damus.io")
        assertEquals(chV2.id, assertIs<Invite.PointerInvite>(Challenges.readInviteLink(ptrLink)).pointer.eventId)

        val clubEv = Nip01.finalizeEvent(Challenges.buildClubCardTemplate(ClubCardFields("1234567890abcdef", "Paris CC", ChallengeEmblem("hexagon", "#00aa88")), 1800000000L), aliceSk)
        assertEquals("Paris CC", assertIs<Invite.ClubInvite>(Challenges.readInviteLink(Challenges.inviteLink(clubEv))).club.card.name)

        val proof = Proof(v = 1, fitSha256Prefix = "0123456789ab", completedAt = "2026-06-01T10:00:00Z", durationS = 3600, compliancePct = 95, cardiacDriftPct = 2.5, minWbalPct = 60, distanceM = 100_000, distancePresent = true)
        val coord = "30009:$alicePk:daft.fit:challenge:0123456789abcdef"
        val proofJson = Challenges.canonicalProof(proof)
        val wSig = Challenges.signWitness(bobSk, alicePk, coord, proofJson)
        val awardEv = Nip01.finalizeEvent(Challenges.buildAwardTemplate(alicePk, coord, proof, listOf(Witness(bobPk, wSig)), 1800000010L), aliceSk)
        val parsedAward = assertNotNull(Challenges.parseAward(awardEv))
        assertEquals(1, parsedAward.witnesses.size)
        assertEquals(bobPk, parsedAward.witnesses[0].pubkey)

        // Ensure Nip59 direct unwrap rejects wrong recipient
        val wrap = Nip59.wrapEvent(NostrEventTemplate(1303, 1800000000L, listOf(listOf("p", bobPk)), "{}"), aliceSk, bobPk, 1800000000L)
        assertEquals(alicePk, Nip59.unwrapEvent(wrap, bobSk).pubkey)
        assertFailsWith<Throwable> { Nip59.unwrapEvent(wrap, devSk) }

        // Ensure ShareEndpointRules blocks credentials and plain HTTP/WS on public hosts
        val norm = ShareEndpointRules.normalizeShareEndpoints(
            relays = listOf("wss://relay.damus.io/", "ws://relay.damus.io", "wss://user:pass@relay.damus.io", "ws://192.168.1.10:8080"),
            blossom = listOf("https://blossom.primal.net/", "http://evil.example.com"),
        )
        assertEquals(listOf("wss://relay.damus.io", "ws://192.168.1.10:8080"), norm.endpoints.relays)
        assertEquals(listOf("https://blossom.primal.net"), norm.endpoints.blossom)
        assertEquals(3, norm.problems.size)
    }
}
