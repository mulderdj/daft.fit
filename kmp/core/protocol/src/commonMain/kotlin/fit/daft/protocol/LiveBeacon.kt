package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip44
import fit.daft.protocol.crypto.NostrIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.pow

/**
 * Circle Live Beacon (`kind 30078` with throwaway session key & NIP-44 under epoch HKDF key).
 * Ported from `src/daft-protocol/live-beacon.ts`.
 */
@Serializable
data class LivePos(val lat: Double, val lon: Double)

@Serializable
data class LiveZones(val hr: Int? = null, val power: Int? = null)

@Serializable
data class LiveStepTarget(
    val power: Int? = null,
    val speed: Double? = null,
    val cadence: Int? = null,
    val hr: Int? = null,
)

@Serializable
data class LiveStep(
    val i: Int,
    val n: Int,
    val left: Int? = null,
    val target: LiveStepTarget,
)

@Serializable
data class LivePoint(
    val status: String, // "live" | "hidden" | "ended"
    val seq: Int,
    val t: Double,
    val pos: LivePos? = null,
    val speed: Double? = null,
    val power: Int? = null,
    val hr: Int? = null,
    val cadence: Int? = null,
    val dist: Int? = null,
    val elapsed: Int? = null,
    val sport: String? = null,
    val climb: Int? = null,
    val zones: LiveZones? = null,
    val step: LiveStep? = null,
)

@Serializable
data class LiveBinding(
    val beacon: String,
    val session: String,
    val circle: String,
    val epoch: String,
    val until: Long,
)

data class LiveBindingWithRider(
    val beacon: String,
    val session: String,
    val circle: String,
    val epoch: String,
    val until: Long,
    val rider: String,
)

data class LiveCircleInfo(
    val circle: String,
    val epoch: String,
    val key: String,
    val members: List<String>,
    /** The circle follows live rides closely: every 5 s. */
    val coach: Boolean = false,
)

data class OpenedLive(
    val beacon: String,
    val circle: String,
    val rider: String,
    val point: LivePoint,
)

@Serializable
private data class LivePayload(
    val v: Int = LiveBeacon.LIVE_VERSION,
    val status: String,
    val seq: Int,
    val t: Double,
    val pos: LivePos? = null,
    val speed: Double? = null,
    val power: Int? = null,
    val hr: Int? = null,
    val cadence: Int? = null,
    val dist: Int? = null,
    val elapsed: Int? = null,
    val sport: String? = null,
    val climb: Int? = null,
    val zones: LiveZones? = null,
    val step: LiveStep? = null,
    val binding: NostrEvent,
)

object LiveBeacon {
    const val LIVE_KIND = 30078
    const val LIVE_D_PREFIX = "daft.fit:live:"
    const val LIVE_BINDING_D_PREFIX = "daft.fit:live-binding:"
    const val LIVE_VERSION = 1

    const val LIVE_STALE_MS = 60_000L
    const val LIVE_HIDE_AFTER_MS = 10L * 60_000L
    const val LIVE_EXPIRE_S = 180L
    const val LIVE_ENDED_EXPIRE_S = 600L
    const val LIVE_BINDING_TTL_S = 12L * 3600L

    private val TAG_INFO = "daft.fit live tag v1".encodeToByteArray()
    private val CONV_SALT = "daft.fit live".encodeToByteArray()

    fun newBeaconId(): String = ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(16))

    fun newSessionKey(): NostrIdentity = Nip01.generateIdentity()

    fun liveCircleTag(epochKeyB64: String): String {
        val key = ByteEncoding.base64ToBytes(epochKeyB64)
        return ByteEncoding.bytesToHex(CryptoPrimitives.hmacSha256(key, TAG_INFO).copyOfRange(0, 16))
    }

    fun liveConversationKey(epochKeyB64: String, beaconId: String): ByteArray {
        require(ProtocolValidation.isHex32(beaconId)) { "bad beacon id" }
        val key = ByteEncoding.base64ToBytes(epochKeyB64)
        return CryptoPrimitives.hkdfSha256(key, CONV_SALT, ByteEncoding.hexToBytes(beaconId), 32)
    }

    fun liveBindingTemplate(
        beacon: String,
        session: String,
        circle: String,
        epoch: String,
        nowS: Long,
    ): NostrEventTemplate {
        val binding = LiveBinding(beacon, session, circle, epoch, nowS + LIVE_BINDING_TTL_S)
        return NostrEventTemplate(
            kind = LIVE_KIND,
            createdAt = nowS,
            tags = listOf(listOf("d", "$LIVE_BINDING_D_PREFIX$beacon")),
            content = Nip01.json.encodeToString(binding),
        )
    }

    fun readLiveBinding(
        event: NostrEvent,
        beacon: String,
        circle: String,
        epoch: String,
        members: List<String>,
        nowS: Long,
    ): LiveBindingWithRider? {
        val verified = Nip01.verifySignedEvent(event) ?: return null
        if (verified.kind != LIVE_KIND) return null
        if (verified.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) != "$LIVE_BINDING_D_PREFIX$beacon") return null
        if (verified.pubkey !in members) return null
        val obj = try {
            Nip01.json.parseToJsonElement(verified.content) as? JsonObject ?: return null
        } catch (_: Throwable) {
            return null
        }
        if ((obj["beacon"] as? JsonPrimitive)?.contentOrNull != beacon) return null
        if ((obj["circle"] as? JsonPrimitive)?.contentOrNull != circle) return null
        if ((obj["epoch"] as? JsonPrimitive)?.contentOrNull != epoch) return null
        val session = (obj["session"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (!ProtocolValidation.isPubkeyHex(session)) return null
        val until = (obj["until"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
        if (until <= nowS || until > nowS + LIVE_BINDING_TTL_S + 60) return null
        return LiveBindingWithRider(beacon, session, circle, epoch, until.toLong(), verified.pubkey)
    }

    private fun clampRound(v: Double?, min: Double, max: Double, digits: Int = 0): Double? {
        if (v == null || !v.isFinite() || v < min || v > max) return null
        val f = 10.0.pow(digits)
        return SharePrivacy.jsRound(v * f) / f
    }

    fun redactLivePoint(
        t: Double,
        lat: Double? = null,
        lon: Double? = null,
        speed: Double? = null,
        power: Double? = null,
        hr: Double? = null,
        cadence: Double? = null,
        dist: Double? = null,
        elapsed: Double? = null,
        sport: String? = null,
        climb: Double? = null,
        hrZone: Double? = null,
        powerZone: Double? = null,
        step: LiveStep? = null,
        zones: List<PrivacyZone>,
        trimM: Int,
        gps: Boolean,
        powerHr: Boolean,
        cadenceOn: Boolean = powerHr,
        elevation: Boolean = false,
        thresholds: Boolean = false,
        plan: Boolean = false,
        seq: Int = 0,
    ): LivePoint {
        val rLat = clampRound(lat, -90.0, 90.0, 5)
        val rLon = clampRound(lon, -180.0, 180.0, 5)
        val hasFix = rLat != null && rLon != null && !(rLat == 0.0 && rLon == 0.0)
        val rDist = clampRound(dist, 0.0, 2_000_000.0, 0)?.toInt()
        val inZone = hasFix && zones.any { SharePrivacy.haversineM(it.lat, it.lon, rLat, rLon) <= it.radiusM }
        val beforeTrim = hasFix && (rDist ?: 0) < trimM
        val hidden = hasFix && gps && (inZone || beforeTrim)
        return LivePoint(
            status = if (hidden) "hidden" else "live",
            seq = seq,
            t = SharePrivacy.jsRound(t).toDouble(),
            pos = if (hasFix && gps && !hidden) LivePos(rLat, rLon) else null,
            speed = clampRound(speed, 0.0, 40.0, 2),
            power = if (powerHr) clampRound(power, 0.0, 3000.0)?.toInt() else null,
            hr = if (powerHr) clampRound(hr, 20.0, 250.0)?.toInt() else null,
            cadence = if (cadenceOn) clampRound(cadence, 0.0, 300.0)?.toInt() else null,
            dist = rDist,
            elapsed = clampRound(elapsed, 0.0, 7 * 86400.0)?.toInt(),
            sport = if (sport == "running" || sport == "cycling") sport else null,
            climb = if (elevation) clampRound(climb, 0.0, 20_000.0)?.toInt() else null,
            zones = if (thresholds && powerHr) {
                val hz = clampRound(hrZone, 1.0, 5.0)?.toInt()
                val pz = clampRound(powerZone, 1.0, 7.0)?.toInt()
                if (hz == null && pz == null) null else LiveZones(hz, pz)
            } else {
                null
            },
            step = if (plan && step != null && step.n in 1..500 && step.i in 1..step.n) step else null,
        )
    }

    fun endedLivePoint(seq: Int, t: Double): LivePoint = LivePoint(status = "ended", seq = seq, t = t)

    fun buildLiveEvent(
        beacon: String,
        epochKeyB64: String,
        binding: NostrEvent,
        point: LivePoint,
        nowS: Long,
    ): NostrEventTemplate {
        val payload = LivePayload(
            status = point.status,
            seq = point.seq,
            t = point.t,
            pos = point.pos,
            speed = point.speed,
            power = point.power,
            hr = point.hr,
            cadence = point.cadence,
            dist = point.dist,
            elapsed = point.elapsed,
            sport = point.sport,
            climb = point.climb,
            zones = point.zones,
            step = point.step,
            binding = binding,
        )
        val payloadJson = Nip01.json.encodeToString(payload)
        DeviceSync.assertNoSecrets(Nip01.json.parseToJsonElement(payloadJson))
        val convKey = liveConversationKey(epochKeyB64, beacon)
        val content = try {
            Nip44.encrypt(payloadJson, convKey)
        } finally {
            convKey.fill(0)
        }
        val expires = nowS + if (point.status == "ended") LIVE_ENDED_EXPIRE_S else LIVE_EXPIRE_S
        return NostrEventTemplate(
            kind = LIVE_KIND,
            createdAt = nowS,
            tags = listOf(
                listOf("d", "$LIVE_D_PREFIX$beacon"),
                listOf("h", liveCircleTag(epochKeyB64)),
                listOf("expiration", expires.toString()),
                listOf("alt", "Encrypted DAFT.fit live update"),
            ),
            content = content,
        )
    }

    fun signLiveEvent(template: NostrEventTemplate, sessionSecret: ByteArray): NostrEvent =
        Nip01.finalizeEvent(template, sessionSecret)

    private fun readPoint(obj: JsonObject): LivePoint? {
        if ((obj["v"] as? JsonPrimitive)?.intOrNull != LIVE_VERSION) return null
        val status = (obj["status"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (status !in setOf("live", "hidden", "ended")) return null
        val seq = (obj["seq"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it >= 0 } ?: return null
        val t = (obj["t"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        val posObj = obj["pos"] as? JsonObject
        val pos = if (posObj != null) {
            val lat = clampRound((posObj["lat"] as? JsonPrimitive)?.doubleOrNull, -90.0, 90.0, 5) ?: return null
            val lon = clampRound((posObj["lon"] as? JsonPrimitive)?.doubleOrNull, -180.0, 180.0, 5) ?: return null
            LivePos(lat, lon)
        } else {
            null
        }
        if (status != "live" && pos != null) return null
        val zObj = obj["zones"] as? JsonObject
        val zones = zObj?.let {
            val hz = clampRound((it["hr"] as? JsonPrimitive)?.doubleOrNull, 1.0, 5.0)?.toInt()
            val pz = clampRound((it["power"] as? JsonPrimitive)?.doubleOrNull, 1.0, 7.0)?.toInt()
            if (hz == null && pz == null) null else LiveZones(hz, pz)
        }
        val stObj = obj["step"] as? JsonObject
        val step = stObj?.let {
            val n = clampRound((it["n"] as? JsonPrimitive)?.doubleOrNull, 1.0, 500.0)?.toInt() ?: return@let null
            val i = clampRound((it["i"] as? JsonPrimitive)?.doubleOrNull, 1.0, 500.0)?.toInt() ?: return@let null
            if (i > n) return@let null
            val tgt = it["target"] as? JsonObject
            LiveStep(
                i = i,
                n = n,
                left = clampRound((it["left"] as? JsonPrimitive)?.doubleOrNull, 0.0, 86_400.0)?.toInt(),
                target = LiveStepTarget(
                    power = clampRound((tgt?.get("power") as? JsonPrimitive)?.doubleOrNull, 1.0, 3000.0)?.toInt(),
                    speed = clampRound((tgt?.get("speed") as? JsonPrimitive)?.doubleOrNull, 0.1, 40.0, 2),
                    cadence = clampRound((tgt?.get("cadence") as? JsonPrimitive)?.doubleOrNull, 1.0, 300.0)?.toInt(),
                    hr = clampRound((tgt?.get("hr") as? JsonPrimitive)?.doubleOrNull, 20.0, 250.0)?.toInt(),
                ),
            )
        }
        val sport = (obj["sport"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it == "running" || it == "cycling" }
        return LivePoint(
            status = status,
            seq = seq,
            t = t,
            pos = pos,
            speed = clampRound((obj["speed"] as? JsonPrimitive)?.doubleOrNull, 0.0, 40.0, 2),
            power = clampRound((obj["power"] as? JsonPrimitive)?.doubleOrNull, 0.0, 3000.0)?.toInt(),
            hr = clampRound((obj["hr"] as? JsonPrimitive)?.doubleOrNull, 20.0, 250.0)?.toInt(),
            cadence = clampRound((obj["cadence"] as? JsonPrimitive)?.doubleOrNull, 0.0, 300.0)?.toInt(),
            dist = clampRound((obj["dist"] as? JsonPrimitive)?.doubleOrNull, 0.0, 2_000_000.0)?.toInt(),
            elapsed = clampRound((obj["elapsed"] as? JsonPrimitive)?.doubleOrNull, 0.0, 7 * 86400.0)?.toInt(),
            sport = sport,
            climb = clampRound((obj["climb"] as? JsonPrimitive)?.doubleOrNull, 0.0, 20_000.0)?.toInt(),
            zones = zones,
            step = step,
        )
    }

    fun openLiveEvent(
        event: NostrEvent,
        circleFor: (String) -> LiveCircleInfo?,
        lastSeq: (String) -> Int = { -1 },
        nowS: Long,
    ): OpenedLive? {
        val verified = Nip01.verifySignedEvent(event) ?: return null
        if (verified.kind != LIVE_KIND) return null
        val d = verified.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) ?: ""
        val tag = verified.tags.firstOrNull { it.firstOrNull() == "h" }?.getOrNull(1) ?: ""
        if (!d.startsWith(LIVE_D_PREFIX) || !ProtocolValidation.isHex32(tag)) return null
        val beacon = d.removePrefix(LIVE_D_PREFIX)
        if (!ProtocolValidation.isHex32(beacon)) return null
        val c = circleFor(tag) ?: return null
        if (!ProtocolValidation.isHex16(c.epoch)) return null
        val convKey = liveConversationKey(c.key, beacon)
        val payload = try {
            val text = Nip44.decrypt(verified.content, convKey)
            Nip01.json.parseToJsonElement(text) as? JsonObject ?: return null
        } catch (_: Throwable) {
            return null
        } finally {
            convKey.fill(0)
        }
        val bindingEl = payload["binding"] ?: return null
        val bindingEv = try {
            ProtocolValidation.assertValidNostrEventShape(bindingEl)
        } catch (_: Throwable) {
            return null
        }
        val binding = readLiveBinding(bindingEv, beacon, c.circle, c.epoch, c.members, nowS) ?: return null
        if (binding.session != verified.pubkey) return null
        val point = readPoint(payload) ?: return null
        if (point.seq <= lastSeq(beacon)) return null
        return OpenedLive(beacon, c.circle, binding.rider, point)
    }

    fun isLiveStale(point: LivePoint, nowMs: Long): Boolean = nowMs - point.t > LIVE_STALE_MS
    fun isLiveShown(point: LivePoint, nowMs: Long): Boolean = nowMs - point.t <= LIVE_HIDE_AFTER_MS
    fun isLiveSendable(point: LivePoint, nowMs: Long): Boolean = nowMs - point.t <= LIVE_STALE_MS

    fun liveIntervalS(
        background: Boolean = false,
        battery: Double? = null,
        refused: Boolean = false,
        stillS: Double = 0.0,
        coach: Boolean = false,
    ): Int {
        if ((battery != null && battery < 0.15) || stillS > 120.0) return 60
        if (background || (battery != null && battery < 0.3) || refused) return 30
        return if (coach) 5 else 15
    }
}
