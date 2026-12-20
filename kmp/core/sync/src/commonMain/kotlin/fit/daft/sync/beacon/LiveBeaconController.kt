package fit.daft.sync.beacon

import fit.daft.protocol.LiveBeacon
import fit.daft.protocol.LiveCircleInfo
import fit.daft.protocol.LiveStep
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.OpenedLive
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.NostrIdentity
import fit.daft.sync.relay.SharingController
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class LiveBeaconSample(
    val tMs: Double,
    val lat: Double? = null,
    val lon: Double? = null,
    val speed: Double? = null,
    val power: Double? = null,
    val hr: Double? = null,
    val cadence: Double? = null,
    val dist: Double? = null,
    val elapsed: Double? = null,
    val sport: String? = null,
    val climb: Double? = null,
    val hrZone: Double? = null,
    val powerZone: Double? = null,
    val step: LiveStep? = null,
)

data class LiveConditions(
    val background: Boolean = false,
    val battery: Double? = null,
    val refused: Boolean = false,
    val stillS: Double = 0.0,
    val coach: Boolean = false,
)

/**
 * Live ride beacon controller.
 *
 * Mandatory invariants:
 * - Off by default for every ride (`isActive == false` until explicitly started).
 * - Always redacts via [LiveBeacon.redactLivePoint] using rider privacy zones/trim.
 * - Always publishes via [SharingController.publishNow] (never enters the outbox).
 * - Automatically stops and zeros the ephemeral session secret when the ride ends.
 *
 * Ported from `src/daft-backend/live-beacon.js`.
 */
class LiveBeaconController(
    private val sharing: SharingController,
    private val getSecretKey: () -> ByteArray,
    private val getSettings: () -> ShareSettings,
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
    private val onChange: () -> Unit = {},
) {
    private var beaconId: String? = null
    private var circle: LiveCircleInfo? = null
    private var sessionKey: NostrIdentity? = null
    private var binding: NostrEvent? = null
    private var seq: Int = 0
    private var lastSample: LiveBeaconSample? = null
    private var lastSentAtMs: Long = 0L
    private val lastSeqByBeacon = LinkedHashMap<String, Int>()

    val isActive: Boolean
        get() = beaconId != null && sessionKey != null && binding != null

    val currentBeaconId: String?
        get() = beaconId

    fun start(targetCircle: LiveCircleInfo): String {
        stopInternal()
        val id = LiveBeacon.newBeaconId()
        val session = LiveBeacon.newSessionKey()
        val sk = getSecretKey()
        val bound = try {
            val tmpl = LiveBeacon.liveBindingTemplate(
                beacon = id,
                session = session.pubkey,
                circle = targetCircle.circle,
                epoch = targetCircle.epoch,
                nowS = nowMs() / 1000L,
            )
            fit.daft.protocol.crypto.Nip01.finalizeEvent(tmpl, sk)
        } finally {
            sk.fill(0)
        }
        beaconId = id
        circle = targetCircle
        sessionKey = session
        binding = bound
        seq = 0
        lastSample = null
        lastSentAtMs = 0L
        onChange()
        return id
    }

    fun push(sample: LiveBeaconSample) {
        if (!isActive) return
        lastSample = sample
    }

    /** Sends the latest sendable sample if its interval has elapsed; never queues to outbox. */
    suspend fun tick(
        now: Long = nowMs(),
        settings: ShareSettings = getSettings(),
        conditions: LiveConditions = LiveConditions(),
        force: Boolean = false,
    ): Boolean {
        val id = beaconId ?: return false
        val c = circle ?: return false
        val session = sessionKey ?: return false
        val bind = binding ?: return false
        val sample = lastSample ?: return false

        val intervalMs = LiveBeacon.liveIntervalS(
            background = conditions.background,
            battery = conditions.battery,
            refused = conditions.refused,
            stillS = conditions.stillS,
            coach = conditions.coach,
        ) * 1000L
        if (!force && lastSentAtMs > 0L && now - lastSentAtMs < intervalMs) {
            return false
        }

        val cats = settings.categories["circle"]
        val point = LiveBeacon.redactLivePoint(
            t = sample.tMs,
            lat = sample.lat,
            lon = sample.lon,
            speed = sample.speed,
            power = sample.power,
            hr = sample.hr,
            cadence = sample.cadence,
            dist = sample.dist,
            elapsed = sample.elapsed,
            sport = sample.sport,
            climb = sample.climb,
            hrZone = sample.hrZone,
            powerZone = sample.powerZone,
            step = sample.step,
            zones = settings.zones,
            trimM = settings.trimM,
            gps = cats.gps,
            powerHr = cats.power || cats.hr,
            cadenceOn = cats.cadence,
            elevation = cats.elevation,
            thresholds = cats.thresholds,
            plan = cats.plan,
            seq = ++seq,
        )

        if (!LiveBeacon.isLiveSendable(point, now)) {
            return false
        }

        val template = LiveBeacon.buildLiveEvent(
            beacon = id,
            epochKeyB64 = c.key,
            binding = bind,
            point = point,
            nowS = now / 1000L,
        )
        val signed = LiveBeacon.signLiveEvent(template, session.secretKey)
        sharing.publishNow(signed)
        lastSentAtMs = now
        return true
    }

    /** Stops the beacon, sends an `ended` point directly, and zeros the ephemeral session secret. */
    suspend fun stop(now: Long = nowMs()) {
        val id = beaconId
        val c = circle
        val session = sessionKey
        val bind = binding
        if (id != null && c != null && session != null && bind != null) {
            val ended = LiveBeacon.endedLivePoint(seq = ++seq, t = now.toDouble())
            runCatching {
                val tmpl = LiveBeacon.buildLiveEvent(
                    beacon = id,
                    epochKeyB64 = c.key,
                    binding = bind,
                    point = ended,
                    nowS = now / 1000L,
                )
                val signed = LiveBeacon.signLiveEvent(tmpl, session.secretKey)
                sharing.publishNow(signed)
            }
        }
        stopInternal()
        onChange()
    }

    /** Automatically stops the beacon when a ride finishes. */
    suspend fun onRideEnd(now: Long = nowMs()) {
        if (isActive) stop(now)
    }

    private fun stopInternal() {
        sessionKey?.secretKey?.fill(0)
        beaconId = null
        circle = null
        sessionKey = null
        binding = null
        lastSample = null
        lastSentAtMs = 0L
    }

    /** Polls active circles for recent live beacon updates. */
    suspend fun poll(
        circles: List<LiveCircleInfo>,
        nowS: Long = nowMs() / 1000L,
    ): List<OpenedLive> {
        if (circles.isEmpty()) return emptyList()
        val byTag = circles.associateBy { LiveBeacon.liveCircleTag(it.key) }
        val filter = buildJsonObject {
            put("kinds", buildJsonArray { add(JsonPrimitive(LiveBeacon.LIVE_KIND)) })
            put("#h", buildJsonArray { byTag.keys.forEach { add(JsonPrimitive(it)) } })
            put("since", nowS - 600L)
        }
        val events = sharing.query(filter)
        val out = ArrayList<OpenedLive>()
        for (ev in events) {
            val opened = LiveBeacon.openLiveEvent(
                event = ev,
                circleFor = { tag -> byTag[tag] },
                lastSeq = { b -> lastSeqByBeacon[b] ?: -1 },
                nowS = nowS,
            ) ?: continue
            lastSeqByBeacon[opened.beacon] = opened.point.seq
            if (LiveBeacon.isLiveShown(opened.point, nowS * 1000L)) {
                out.add(opened)
            }
        }
        return out
    }
}
