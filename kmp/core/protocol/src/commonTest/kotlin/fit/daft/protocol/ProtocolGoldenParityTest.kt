package fit.daft.protocol

import fit.daft.protocol.crypto.ActivityCrypto
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.EnvelopeDecryptionResolver
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip49
import fit.daft.protocol.crypto.VerifyActivityEventResult
import fit.daft.protocol.crypto.VerifyEncryptedEnvelopeResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolGoldenParityTest {
    private val fixture: JsonObject by lazy {
        Nip01.json.parseToJsonElement(loadProtocolFixtureText("daft-protocol.json")).jsonObject
    }

    private fun keys(): JsonObject = fixture.getValue("keys").jsonObject

    @Test
    fun constantsAndKeyDerivationMatchGoldenFixture() {
        val c = fixture.getValue("constants").jsonObject
        assertEquals(c.getValue("ACTIVITY_EVENT_KIND").jsonPrimitive.int, ProtocolKinds.ACTIVITY_EVENT_KIND)
        assertEquals(c.getValue("KEY_GRANT_EVENT_KIND").jsonPrimitive.int, ProtocolKinds.KEY_GRANT_EVENT_KIND)
        assertEquals(c.getValue("GIFT_WRAP_EVENT_KIND").jsonPrimitive.int, ProtocolKinds.GIFT_WRAP_EVENT_KIND)
        assertEquals(c.getValue("MANIFEST_TARGET_BYTES").jsonPrimitive.int, ProtocolKinds.MANIFEST_TARGET_BYTES)
        assertEquals(c.getValue("MANIFEST_MAX_BYTES").jsonPrimitive.int, ProtocolKinds.MANIFEST_MAX_BYTES)

        val k = keys()
        assertEquals(
            k.getValue("alicePubkey").jsonPrimitive.content,
            Nip01.derivePublicKey(ByteEncoding.hexToBytes(k.getValue("aliceSecretHex").jsonPrimitive.content)),
        )
        assertEquals(
            k.getValue("bobPubkey").jsonPrimitive.content,
            Nip01.derivePublicKey(ByteEncoding.hexToBytes(k.getValue("bobSecretHex").jsonPrimitive.content)),
        )
        assertEquals(
            k.getValue("devicePubkey").jsonPrimitive.content,
            Nip01.derivePublicKey(ByteEncoding.hexToBytes(k.getValue("deviceSecretHex").jsonPrimitive.content)),
        )
    }

    @Test
    fun activityEventVerifiesAndMatchesManifestFixture() {
        val sec = fixture.getValue("activityEvent").jsonObject
        val eventEl = sec.getValue("event")
        val verified = Nip01.verifyActivityEvent(eventEl)
        val ok = assertIs<VerifyActivityEventResult.Ok>(verified)
        assertEquals(sec.getValue("manifest").jsonObject.getValue("sport").jsonPrimitive.content, ok.manifest.sport)
        assertEquals(sec.getValue("manifest").jsonObject.getValue("duration_s").jsonPrimitive.long, ok.manifest.durationS)
        assertEquals(sec.getValue("manifest").jsonObject.getValue("distance_m").jsonPrimitive.double, ok.manifest.distanceM)
        assertNotNull(Nip01.verifySignedEvent(eventEl))
    }

    @Test
    fun telemetryAndEncryptedEnvelopeDecryptFromJsFixture() = runBlocking {
        val k = keys()
        val dek = ByteEncoding.hexToBytes(k.getValue("fixedDekHex").jsonPrimitive.content)
        val epochKey = ByteEncoding.hexToBytes(k.getValue("fixedEpochKeyHex").jsonPrimitive.content)
        val bobSk = ByteEncoding.hexToBytes(k.getValue("bobSecretHex").jsonPrimitive.content)
        val bobPk = k.getValue("bobPubkey").jsonPrimitive.content
        val alicePk = k.getValue("alicePubkey").jsonPrimitive.content

        val te = fixture.getValue("telemetryEncryption").jsonObject
        val wire = ByteEncoding.base64ToBytes(te.getValue("wireB64").jsonPrimitive.content)
        assertEquals(
            te.getValue("wireSha256").jsonPrimitive.content,
            ByteEncoding.bytesToHex(CryptoPrimitives.sha256(wire)),
        )
        val plainGzip = ActivityCrypto.decryptTelemetryBlob(wire, dek)
        val plainJson = CryptoPrimitives.gzipDecompress(plainGzip).decodeToString()
        assertEquals(
            te.getValue("plaintext"),
            Nip01.json.parseToJsonElement(plainJson),
        )

        val ee = fixture.getValue("encryptedActivityEnvelope").jsonObject
        val envEv = ee.getValue("event")
        val check = ActivityCrypto.verifyEncryptedActivityEnvelope(envEv)
        val okEnv = assertIs<VerifyEncryptedEnvelopeResult.Ok>(check)
        assertEquals("epoch-2026-06", okEnv.epochId)
        assertEquals(te.getValue("wireSha256").jsonPrimitive.content, okEnv.blobHash)

        val decrypted = ActivityCrypto.decryptActivityEnvelope(
            okEnv.event,
            okEnv.envelope,
            okEnv.blobHash,
            EnvelopeDecryptionResolver(
                recipientSecretKey = bobSk,
                recipientPubkey = bobPk,
                getEpochKey = { author, epochId ->
                    if (author == alicePk && epochId == "epoch-2026-06") epochKey else null
                },
            ),
        )
        assertContentEquals(dek, decrypted.dek)
        assertEquals("followers", decrypted.manifest.privacy.mode)
        assertEquals(3600L, decrypted.manifest.durationS)
        assertEquals(te.getValue("wireSha256").jsonPrimitive.content, decrypted.manifest.blob.hash)
    }

    @Test
    fun nip49NcryptsecMatchesGoldenFixture() {
        val k = keys()
        val aliceSk = ByteEncoding.hexToBytes(k.getValue("aliceSecretHex").jsonPrimitive.content)
        val alicePk = k.getValue("alicePubkey").jsonPrimitive.content
        val n49 = fixture.getValue("nip49").jsonObject
        val ncryptsec = n49.getValue("ncryptsec").jsonPrimitive.content
        val password = n49.getValue("passphrase").jsonPrimitive.content

        val header = Nip49.inspectNcryptsecHeader(ncryptsec)
        assertEquals(n49.getValue("header").jsonObject.getValue("version").jsonPrimitive.int, header.version)
        assertEquals(n49.getValue("header").jsonObject.getValue("logN").jsonPrimitive.int, header.logN)

        val dec = Nip49.decryptSecretKey(ncryptsec, password)
        assertContentEquals(aliceSk, dec.secretKey)
        assertEquals(alicePk, dec.pubkey)
    }

    @Test
    fun nip44AndNip59EpochGrantsDecryptFromJsFixture() {
        val k = keys()
        val bobSk = ByteEncoding.hexToBytes(k.getValue("bobSecretHex").jsonPrimitive.content)
        val bobPk = k.getValue("bobPubkey").jsonPrimitive.content
        val alicePk = k.getValue("alicePubkey").jsonPrimitive.content
        val expectedKey = ByteEncoding.hexToBytes(k.getValue("fixedEpochKeyHex").jsonPrimitive.content)

        val direct = fixture.getValue("nip44EpochGrant").jsonObject
        val directDec = Epochs.verifyAndUnwrapKeyGrant(direct.getValue("event"), bobSk, bobPk)
        val directEpoch = assertIs<DecryptedKeyGrant.Epoch>(directDec)
        assertEquals(alicePk, directEpoch.ownerPubkey)
        assertEquals("epoch-2026-06", directEpoch.epochId)
        assertEquals(1, directEpoch.version)
        assertEquals(1800000000L, directEpoch.createdAt)
        assertContentEquals(expectedKey, directEpoch.keyBytes)

        val wrapped = fixture.getValue("nip59GiftWrap").jsonObject
        val wrappedDec = Epochs.verifyAndUnwrapKeyGrant(wrapped.getValue("event"), bobSk, bobPk)
        val wrappedEpoch = assertIs<DecryptedKeyGrant.Epoch>(wrappedDec)
        assertEquals(alicePk, wrappedEpoch.ownerPubkey)
        assertEquals("epoch-2026-06", wrappedEpoch.epochId)
        assertEquals(1, wrappedEpoch.version)
        assertContentEquals(expectedKey, wrappedEpoch.keyBytes)
    }

    @Test
    fun redactForShareMatchesGoldenFixture() {
        val sec = fixture.getValue("redactForShare").jsonObject
        val settings = SharePrivacy.normalizeShareSettings(sec.getValue("settings"))
        val rObj = sec.getValue("ride").jsonObject
        val ride = RideToShare(
            sport = rObj.getValue("sport").jsonPrimitive.content,
            name = rObj.getValue("name").jsonPrimitive.content,
            startMs = rObj.getValue("startMs").jsonPrimitive.double,
            durationS = rObj.getValue("durationS").jsonPrimitive.double,
            distanceM = rObj.getValue("distanceM").jsonPrimitive.double,
            elevationGainM = rObj.getValue("elevationGainM").jsonPrimitive.double,
            avgPowerW = rObj.getValue("avgPowerW").jsonPrimitive.double,
            normalizedPowerW = rObj.getValue("normalizedPowerW").jsonPrimitive.double,
            avgHrBpm = rObj.getValue("avgHrBpm").jsonPrimitive.double,
            maxHrBpm = rObj.getValue("maxHrBpm").jsonPrimitive.double,
            tss = rObj.getValue("tss").jsonPrimitive.double,
        )
        // Fixture intentionally uses {t, lat, lon, alt, pwr, hr, cad}; JS ignores non-canonical keys.
        val samples = sec.getValue("samples").jsonArray.map { el ->
            val so = el.jsonObject
            SampleToShare(
                t = so.getValue("t").jsonPrimitive.double,
                lat = so.getValue("lat").jsonPrimitive.double,
                lon = so.getValue("lon").jsonPrimitive.double,
            )
        }
        val exp = sec.getValue("expected").jsonObject
        assertNull(SharePrivacy.redactForShare(ride, samples, "private", settings))

        for (aud in listOf("circle", "public")) {
            val got = assertNotNull(SharePrivacy.redactForShare(ride, samples, aud, settings))
            val want = exp.getValue(aud).jsonObject
            assertEquals(want.getValue("audience").jsonPrimitive.content, got.audience)
            assertEquals(want.getValue("hasRoute").jsonPrimitive.boolean, got.hasRoute)
            assertEquals(want.getValue("laps").jsonArray.size, got.laps.size)
            assertEquals(want.getValue("pauses").jsonArray.size, got.pauses.size)
            val ws = want.getValue("summary").jsonObject
            assertEquals(ws.getValue("sport").jsonPrimitive.content, got.summary.sport)
            assertEquals(ws.getValue("name").jsonPrimitive.content, got.summary.name)
            assertEquals(ws.getValue("startMs").jsonPrimitive.long, got.summary.startMs)
            assertEquals(ws.getValue("durationS").jsonPrimitive.long, got.summary.durationS)
            assertEquals(ws.getValue("distanceM").jsonPrimitive.long, got.summary.distanceM)
            assertEquals(ws.getValue("elevationGainM").jsonPrimitive.long, got.summary.elevationGainM)
            assertEquals(ws["avgPowerW"]?.jsonPrimitive?.long, got.summary.avgPowerW)
            assertEquals(ws["normalizedPowerW"]?.jsonPrimitive?.long, got.summary.normalizedPowerW)
            assertEquals(ws["avgHrBpm"]?.jsonPrimitive?.long, got.summary.avgHrBpm)
            assertEquals(ws["maxHrBpm"]?.jsonPrimitive?.long, got.summary.maxHrBpm)
            assertEquals(ws["tss"]?.jsonPrimitive?.long, got.summary.tss)
            val wantSamples = want.getValue("samples").jsonArray
            assertEquals(wantSamples.size, got.samples.size)
            wantSamples.forEachIndexed { idx, wEl ->
                val wObj = wEl.jsonObject
                val gObj = got.samples[idx]
                assertEquals(wObj.keys, gObj.keys)
                for ((key, v) in wObj) {
                    assertEquals(v.jsonPrimitive.double, gObj[key])
                }
            }
        }
    }

    @Test
    fun pairingV2UriTranscriptKeysAndFramesMatchGoldenFixture() {
        val pv = fixture.getValue("pairingV2").jsonObject
        val now = pv.getValue("now").jsonPrimitive.long
        val uri = pv.getValue("uri").jsonPrimitive.content
        val link = PairingV2.parsePairingLinkV2(uri, now)
        assertEquals(uri, PairingV2.encodePairingLinkV2(link))
        assertEquals(listOf("192.168.1.20", "100.64.0.10"), link.hosts)
        assertEquals(48731, link.port)
        assertEquals(
            pv.getValue("certFingerprintHex").jsonPrimitive.content,
            ByteEncoding.bytesToHex(link.fingerprint),
        )

        val hObj = pv.getValue("hello").jsonObject
        val hello = PairingHello(
            epk = hObj.getValue("epk").jsonPrimitive.content,
            device = hObj.getValue("device").jsonPrimitive.content,
            name = hObj.getValue("name").jsonPrimitive.content,
            mac = hObj.getValue("mac").jsonPrimitive.content,
            sig = hObj.getValue("sig").jsonPrimitive.content,
        )
        val transcript = PairingV2.pairingTranscriptHash(
            link = link,
            computerEphemeralPubkey = ByteEncoding.hexToBytes(hello.epk),
            devicePubkey = ByteEncoding.hexToBytes(hello.device),
            deviceName = hello.name,
        )
        assertEquals(pv.getValue("transcriptHex").jsonPrimitive.content, ByteEncoding.bytesToHex(transcript))
        assertTrue(
            CryptoPrimitives.secp256k1VerifySchnorr(
                ByteEncoding.hexToBytes(hello.sig),
                transcript,
                ByteEncoding.hexToBytes(hello.device),
            ),
        )

        val sampleKeys = pv.getValue("sampleDerivedKeysFromFill55").jsonObject
        val derived = PairingV2.derivePairingKeys(ByteArray(32) { 0x55 }, link.token, transcript)
        assertEquals(sampleKeys.getValue("computerToPhoneHex").jsonPrimitive.content, ByteEncoding.bytesToHex(derived.computerToPhone))
        assertEquals(sampleKeys.getValue("phoneToComputerHex").jsonPrimitive.content, ByteEncoding.bytesToHex(derived.phoneToComputer))
        assertEquals(sampleKeys.getValue("confirmHex").jsonPrimitive.content, ByteEncoding.bytesToHex(derived.confirm))
        assertEquals(sampleKeys.getValue("code").jsonPrimitive.content, derived.code)

        // End-to-end live Kotlin handshake (phone <-> computer) verifies approval + probe framing.
        val k = keys()
        val alicePk = k.getValue("alicePubkey").jsonPrimitive.content
        val deviceSk = ByteEncoding.hexToBytes(k.getValue("deviceSecretHex").jsonPrimitive.content)
        val certFp = ByteEncoding.hexToBytes(pv.getValue("certFingerprintHex").jsonPrimitive.content)
        val phone = PairingV2.createPhonePairing(certFp, link.hosts, link.port, alicePk, now = now)
        val computer = PairingV2.createComputerPairing(phone.uri, deviceSk, "Linux Workstation", now = now)
        val acceptedHello = phone.receiveHello(computer.hello, now = now + 1)
        assertEquals(computer.code, acceptedHello.code)
        val approved = phone.approve(now = now + 2)
        val compAccepted = computer.acceptApproval(approved.frame)
        assertEquals(approved.grant.id, compAccepted.grant.id)
        val pingFrame = compAccepted.channel.sealJson("""{"type":"ping","seq":1}""")
        assertEquals("""{"type":"ping","seq":1}""", approved.channel.openJson(pingFrame))
    }
}
