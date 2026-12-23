package fit.daft.sync.beacon

import fit.daft.protocol.CategorySwitches
import fit.daft.protocol.LiveBeacon
import fit.daft.protocol.LiveCircleInfo
import fit.daft.protocol.LivePoint
import fit.daft.protocol.LivePos
import fit.daft.protocol.LiveStep
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.NostrIdentity
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.ShareException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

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

/** The phone's state, for how often to send. */
data class LiveConditions(val background: Boolean = false, val battery: Double? = null)

/** What the rider is sharing now. [hidden]: near home, so without place. */
data class LiveSending(val beacon: String, val circle: String, val hidden: Boolean = false)

data class LiveHistoryPoint(val t: Double, val power: Int?, val hr: Int?)

/** Someone riding live in one of the rider's circles, with the track since this app started following. */
data class LiveRider(
    val beacon: String,
    val circle: String,
    val rider: String,
    val point: LivePoint,
    val trail: List<LivePos> = emptyList(),
    val history: List<LiveHistoryPoint> = emptyList(),
)

/**
 * Sending the rider's own live beacon, and following those of the circles they are in.
 *
 * Mandatory invariants:
 * - Off by default for every ride (`isActive == false` until explicitly started).
 * - Always redacts via [LiveBeacon.redactLivePoint], with the circle's own switches and the rider's
 *   private areas and trim.
 * - Always publishes via [SharingController.publishNow] (never enters the outbox).
 * - Stops and zeros the ephemeral session secret when the ride ends.
 *
 * Ported from `src/daft-backend/live-beacon.js`.
 */
class LiveBeaconController(
    private val sharing: SharingController,
    private val getSecretKey: () -> ByteArray,
    private val getSettings: () -> ShareSettings,
    /** An active circle's current key; null when the rider can't share with it. */
    private val keyOf: (String) -> LiveCircleInfo?,
    private val categoriesOf: (String) -> CategorySwitches,
    private val keys: () -> List<LiveCircleInfo> = { emptyList() },
    private val getPubkey: () -> String = { "" },
    private val conditions: () -> LiveConditions = { LiveConditions() },
    private val nowMs: () -> Long = { CryptoPrimitives.currentEpochSeconds() * 1000L },
) {
    private class Beacon(val id: String, val circle: String, val session: NostrIdentity, var stillSince: Long) {
        lateinit var binding: NostrEvent
        var epoch: String = ""
        var seq: Int = 0
        var refused: Boolean = false
        var coach: Boolean = false
        var lastPos: LivePos? = null
        var pending: LiveBeaconSample? = null
        var nextAtMs: Long = 0L
    }

    /** One update at a time: a stop waits for the one going out. */
    private val sendLock = Mutex()
    private var live: Beacon? = null
    private val _sending = MutableStateFlow<LiveSending?>(null)
    val sending: StateFlow<LiveSending?> = _sending.asStateFlow()

    val isActive: Boolean get() = _sending.value != null
    val currentBeaconId: String? get() = _sending.value?.beacon

    /** Signs the binding with the rider's key, for the circle's current epoch. */
    private fun bind(b: Beacon, k: LiveCircleInfo) {
        val sk = getSecretKey()
        try {
            b.binding = Nip01.finalizeEvent(
                LiveBeacon.liveBindingTemplate(beacon = b.id, session = b.session.pubkey, circle = k.circle, epoch = k.epoch, nowS = nowMs() / 1000L),
                sk,
            )
        } finally {
            sk.fill(0)
        }
        b.epoch = k.epoch
    }

    /** Starts a beacon for one circle; throws when the circle has no current key. */
    suspend fun start(circle: String): String {
        val k = keyOf(circle) ?: throw ShareException("Not a circle you can share with")
        stop()
        return sendLock.withLock {
            val b = Beacon(LiveBeacon.newBeaconId(), circle, LiveBeacon.newSessionKey(), nowMs())
            b.coach = k.coach
            bind(b, k)
            live = b
            _sending.value = LiveSending(b.id, circle)
            b.id
        }
    }

    /** A new live sample: it waits for the next tick, replacing any older one. */
    fun push(sample: LiveBeaconSample) {
        live?.pending = sample
    }

    /** Moved less than [STILL_M] since the last point: how long standing, in seconds. */
    private fun stillS(b: Beacon, s: LiveBeaconSample, now: Long): Double {
        val lat = s.lat
        val lon = s.lon
        if (lat != null && lon != null) {
            val was = b.lastPos
            val moved = was == null ||
                hypot((lat - was.lat) * 111_320, (lon - was.lon) * 111_320 * cos(lat * PI / 180)) > STILL_M
            if (moved) {
                b.stillSince = now
                b.lastPos = LivePos(lat, lon)
            }
        } else if ((s.speed ?: 0.0) > 0.5) {
            b.stillSince = now
        }
        return (now - b.stillSince) / 1000.0
    }

    /** Sends the waiting sample when its interval has passed and it is fresh; never queues to the outbox. */
    suspend fun tick(now: Long = nowMs(), force: Boolean = false): Boolean = sendLock.withLock {
        val b = live ?: return@withLock false
        if (!force && now < b.nextAtMs) return@withLock false
        val s = b.pending ?: return@withLock false
        b.pending = null
        if (now - s.tMs > LiveBeacon.LIVE_STALE_MS) return@withLock false
        val still = stillS(b, s, now)
        val k = keyOf(b.circle)
        if (k == null) {
            end(b)
            return@withLock false
        }
        // A new epoch: the next update goes under its key, vouched for again.
        if (k.epoch != b.epoch) bind(b, k)
        b.coach = k.coach
        val settings = getSettings()
        val cats = categoriesOf(b.circle)
        val point = LiveBeacon.redactLivePoint(
            t = s.tMs,
            lat = s.lat,
            lon = s.lon,
            speed = s.speed,
            power = s.power,
            hr = s.hr,
            cadence = s.cadence,
            dist = s.dist,
            elapsed = s.elapsed,
            sport = s.sport,
            climb = s.climb,
            hrZone = s.hrZone,
            powerZone = s.powerZone,
            step = s.step,
            zones = settings.zones,
            trimM = settings.trimM,
            gps = cats.gps,
            powerHr = cats.power && cats.hr,
            cadenceOn = cats.cadence,
            elevation = cats.elevation,
            thresholds = cats.thresholds,
            plan = cats.plan,
            seq = ++b.seq,
        )
        _sending.value = LiveSending(b.id, b.circle, hidden = point.status == "hidden")
        val sent = send(b, k, point, now)
        b.refused = !sent
        val c = conditions()
        b.nextAtMs = now + LiveBeacon.liveIntervalS(
            background = c.background, battery = c.battery, refused = b.refused, stillS = still, coach = b.coach,
        ) * 1000L
        sent
    }

    private suspend fun send(b: Beacon, k: LiveCircleInfo, point: LivePoint, now: Long): Boolean = try {
        val event = LiveBeacon.signLiveEvent(
            LiveBeacon.buildLiveEvent(beacon = b.id, epochKeyB64 = k.key, binding = b.binding, point = point, nowS = now / 1000L),
            b.session.secretKey,
        )
        sharing.publishNow(event).any { it.ok }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private fun end(b: Beacon) {
        b.session.secretKey.fill(0)
        live = null
        _sending.value = null
    }

    /**
     * Ends the beacon: a last update without place or numbers replaces the live one on the relays,
     * and the session secret is wiped.
     */
    suspend fun stop(now: Long = nowMs()): Unit = sendLock.withLock {
        val b = live ?: return@withLock
        // Off for the screens at once; the last update may take a moment.
        _sending.value = null
        try {
            keyOf(b.circle)?.let { k ->
                if (k.epoch != b.epoch) bind(b, k)
                send(b, k, LiveBeacon.endedLivePoint(seq = b.seq + 1, t = now.toDouble()), now)
            }
        } finally {
            end(b)
        }
    }

    /** Automatically stops the beacon when a ride finishes. */
    suspend fun onRideEnd(now: Long = nowMs()) {
        if (isActive) stop(now)
    }

    // --- following the circles' beacons ----------------------------------------------------------

    private val _riders = MutableStateFlow<List<LiveRider>>(emptyList())
    /** Who rides live in the rider's circles, newest first. */
    val riders: StateFlow<List<LiveRider>> = _riders.asStateFlow()

    /** Asks the relays for the circles' updates once. Returns who went live since the last time. */
    suspend fun poll(): List<LiveRider> {
        val byTag = keys().associateBy { LiveBeacon.liveCircleTag(it.key) }
        if (byTag.isEmpty()) {
            _riders.value = emptyList()
            return emptyList()
        }
        val events = sharing.query(
            buildJsonObject {
                put("kinds", buildJsonArray { add(JsonPrimitive(LiveBeacon.LIVE_KIND)) })
                put("#h", buildJsonArray { byTag.keys.forEach { add(JsonPrimitive(it)) } })
                put("since", nowMs() / 1000L - 600L)
            },
        )
        val me = getPubkey()
        val known = _riders.value.associateBy { it.beacon }.toMutableMap()
        val news = ArrayList<LiveRider>()
        for (ev in events.sortedBy { it.createdAt }) {
            val opened = LiveBeacon.openLiveEvent(
                event = ev,
                circleFor = { byTag[it] },
                lastSeq = { known[it]?.point?.seq ?: -1 },
                nowS = nowMs() / 1000L,
            ) ?: continue
            if (opened.rider == me) continue
            val was = known[opened.beacon]
            val p = opened.point
            val ended = p.status == "ended"
            val rider = LiveRider(
                beacon = opened.beacon, circle = opened.circle, rider = opened.rider, point = p,
                trail = p.pos?.let { (was?.trail.orEmpty() + it).takeLast(TRAIL_MAX) } ?: was?.trail.orEmpty(),
                history = was?.history.orEmpty().filter { p.t - it.t <= HISTORY_MS } +
                    if (ended) emptyList() else listOf(LiveHistoryPoint(p.t, p.power, p.hr)),
            )
            known[opened.beacon] = rider
            if (was == null && !ended) news += rider
        }
        // A beacon with nothing new for 10 min goes.
        _riders.value = known.values.filter { LiveBeacon.isLiveShown(it.point, nowMs()) }.sortedByDescending { it.point.t }
        return news.map { known.getValue(it.beacon) }.filter { it.point.status != "ended" }.distinctBy { it.beacon }
    }

    /** Follows the circles' beacons until cancelled: every 15 s, or 5 s with a coached circle. */
    suspend fun follow(onWentLive: (LiveRider) -> Unit = {}) {
        while (true) {
            try {
                poll().forEach(onWentLive)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            delay(if (keys().any { it.coach }) COACH_FOLLOW_MS else FOLLOW_EVERY_MS)
        }
    }

    private companion object {
        const val FOLLOW_EVERY_MS = 15_000L
        const val COACH_FOLLOW_MS = 5_000L
        const val TRAIL_MAX = 2000

        /** What a coach's small chart shows. */
        const val HISTORY_MS = 10 * 60_000.0

        /** A rider who moved less than this in a tick is standing still. */
        const val STILL_M = 10.0
    }
}
