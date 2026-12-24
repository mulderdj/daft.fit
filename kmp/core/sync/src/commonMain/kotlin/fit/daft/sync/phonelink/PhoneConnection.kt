package fit.daft.sync.phonelink

import fit.daft.protocol.AuthResult
import fit.daft.protocol.BlobErrorCode
import fit.daft.protocol.BlobException
import fit.daft.protocol.CertificatePin
import fit.daft.protocol.DeviceGrant
import fit.daft.protocol.DeviceRelay
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.WriteCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The computer's link to the rider's phone.
 *
 * [state]: none (no phone), syncing, synced, offline (not reachable now), busy (it is talking to another computer),
 * other-rider, pair-again (the phone doesn't know this computer any more), cert-mismatch, revoked, failed.
 */
data class PhoneStatus(
    val state: String = "none",
    val rider: String? = null,
    /** Changes the phone doesn't have yet, and how many of them it doesn't allow. */
    val waiting: Int = 0,
    val restricted: Int = 0,
    val lastSyncAt: Long? = null,
    val scopes: List<String> = emptyList(),
    val features: List<String> = emptyList(),
    val notices: List<ConflictNotice> = emptyList(),
)

/** What a first copy brought, for the last screen of pairing. */
data class PhoneCopy(
    val rides: Int = 0,
    val workouts: Int = 0,
    val plan: Int = 0,
    val files: SyncFilesResult? = null,
)

/**
 * Keeps this computer and the paired phone in step: at start, every five minutes and a few seconds after a change
 * here. Signs in, reads what is new, sends what changed here, and copies ride files.
 *
 * Ported from `src/daft-backend/phone-connection.js`; the web app's overlay is [PhoneMirror] here.
 */
class PhoneConnection(
    private val scope: CoroutineScope,
    private val phones: PairedPhoneStore,
    private val replica: PhoneReplicaStore,
    private val queue: PhoneQueue,
    private val mirror: PhoneMirror,
    private val deviceKeys: DeviceKeyStore,
    private val connect: suspend (CertificatePin) -> PhoneTransport,
    /** A counter that moves with every write to the rider's stores. */
    private val writes: () -> Long = { 0L },
    /** Not now: a ride is being recorded. */
    private val resting: () -> Boolean = { false },
    private val onData: suspend () -> Unit = {},
    private val nowMs: () -> Long,
    private val everyMs: Long = 300_000L,
    private val afterChangeMs: Long = 3_000L,
    private val filesPerRun: Int = 50,
) {
    private val turn = Mutex()
    private var timer: Job? = null
    private var watcher: Job? = null
    private var open: DeviceSyncSession? = null
    private var state = "none"
    private var writesSeen = 0L

    /** Rides the phone has no file for. */
    private val noFile = HashSet<String>()

    private val _status = MutableStateFlow(PhoneStatus())
    val status: StateFlow<PhoneStatus> = _status.asStateFlow()

    fun linked(): PairedPhoneRecord? = phones.list().maxByOrNull { it.pairedAt }

    private fun usable(): PairedPhoneRecord? = linked()?.takeIf { it.revokedAt == null }

    private suspend fun report(next: String = state) {
        state = next
        val p = linked()
        if (p == null) {
            _status.value = PhoneStatus()
            return
        }
        val pending = if (p.revokedAt != null || p.lastSyncAt == null) emptyList() else {
            runCatching { mirror.pending(p.rider).map { it.collection to it.op } + mirror.pendingRides(p.rider).map { "rides" to "put" } }.getOrDefault(emptyList()) +
                queue.items(p.rider).filter { it.state != "accepted" }.map { it.collection to it.op }
        }
        _status.value = PhoneStatus(
            state = if (p.revokedAt != null) "revoked" else state,
            rider = p.rider,
            waiting = pending.size,
            restricted = pending.count { (c, op) -> !may(p, c, op) },
            lastSyncAt = p.lastSyncAt,
            scopes = p.scopes,
            features = p.features,
            notices = queue.notices(p.rider),
        )
    }

    /** Whether the phone allows this kind of change, going by what it last told. */
    private fun may(p: PairedPhoneRecord, collection: String, op: String = "put"): Boolean {
        val grant = DeviceGrant(id = p.grantId.orEmpty(), device = p.device, name = p.name, scopes = p.scopes, rider = p.rider, issuedAt = p.pairedAt)
        // what a computer may never delete is still put back by the phone, so it is no missing permission
        return PairingV2.authorizeDevice(mapOf(p.device to grant), p.device, "EVENT", collection, op) is AuthResult.Ok ||
            (op == "delete" && PairingV2.authorizeDevice(mapOf(p.device to grant), p.device, "EVENT", collection, "put") is AuthResult.Ok)
    }

    private fun knows(p: PairedPhoneRecord, collection: String): Boolean = when (collection) {
        "shoes", "bikes" -> collection in p.features
        "share-requests" -> "share" in p.features
        "sign-requests" -> "sign" in p.features
        else -> true
    }

    private suspend fun <T> withKey(block: suspend (ByteArray) -> T): T {
        val keys = deviceKeys.ensureAsync()
        try {
            return block(keys.secretKey)
        } finally {
            keys.wipe()
        }
    }

    /** Sends what changed here. Returns whether the phone answered anything that makes another look worth it. */
    private suspend fun push(sync: DeviceSyncSession, rider: String): Boolean {
        var answered = false
        suspend fun phone() = phones.get(rider) ?: throw PairingException(PairingErrorCode.CLOSED, "The phone was forgotten")

        for (change in mirror.pending(rider) + if (may(phone(), "wellness")) mirror.pendingHealth(rider) else emptyList()) {
            val p = phone()
            if (!may(p, change.collection, change.op) || !knows(p, change.collection)) continue
            val event = withKey { key ->
                DeviceRelay.createWriteEvent(
                    collection = change.collection, id = change.id, op = change.op, base = change.base, sha256 = null,
                    data = if (change.op == "put") change.data else null, grantId = p.grantId.orEmpty(), deviceSecretKey = key,
                    nowS = nowMs() / 1000L,
                )
            }
            val (_, code) = sync.sendChange(event)
            mirror.answered(change, code)
            if (code != WriteCode.ERROR && code != WriteCode.RESTRICTED) answered = true
        }
        for (id in mirror.pendingRides(rider)) {
            val p = phone()
            if (!may(p, "rides")) break
            val (bytes, sha) = mirror.file(id) ?: continue
            val code = sendRide(sync, p, id, bytes, sha)
            mirror.rideAnswered(id, code)
            if (code == null) answered = true
        }
        for (ask in queue.items(rider).filter { it.state != "accepted" && it.collection in PhoneRecords.ASKS }) {
            val p = phone()
            if (!may(p, ask.collection) || !knows(p, ask.collection)) continue
            val event = withKey { key -> queue.sign(rider, ask, p.grantId.orEmpty(), key) }
            val (_, code) = sync.sendChange(event)
            queue.answered(rider, ask, event.id, code)
            if (code == null) queue.drop(rider, ask.collection, ask.id)
        }
        return answered
    }

    private suspend fun sendRide(sync: DeviceSyncSession, p: PairedPhoneRecord, id: String, bytes: ByteArray, sha: String): WriteCode? {
        try {
            sync.sendFile(withKey { DeviceRelay.createBlobPut(id, sha, bytes.size.toLong(), p.grantId.orEmpty(), it, nowMs() / 1000L) }, bytes)
        } catch (e: BlobException) {
            if (sync.stopped) throw e
            return when (e.code) {
                BlobErrorCode.RESTRICTED -> WriteCode.RESTRICTED
                BlobErrorCode.NOT_FOUND -> WriteCode.DELETED
                BlobErrorCode.TOO_LARGE, BlobErrorCode.HASH_MISMATCH -> WriteCode.INVALID
                else -> WriteCode.ERROR
            }
        }
        val note = mirror.rideNote(id)
        val event = withKey { key ->
            DeviceRelay.createWriteEvent(
                collection = "rides", id = id, op = "put", base = PhoneRecords.NONE, sha256 = sha, data = note,
                grantId = p.grantId.orEmpty(), deviceSecretKey = key, nowS = nowMs() / 1000L,
            )
        }
        return sync.sendChange(event).second
    }

    private suspend fun files(sync: DeviceSyncSession, rider: String, limit: Int, onProgress: (Int, Int) -> Unit = { _, _ -> }): SyncFilesResult {
        val got = sync.fetchMissingFiles(
            limit = limit,
            skip = { it in noFile || mirror.hasFile(it) },
            onFile = { mirror.keepFile(rider, it) },
            onProgress = onProgress,
        )
        for ((ride, code) in got.failed) if (code == BlobErrorCode.NOT_FOUND || code == BlobErrorCode.TOO_LARGE) noFile += ride
        return got
    }

    private suspend fun exchange(sync: DeviceSyncSession, rider: String) {
        sync.pull()
        var changed = mirror.take(rider)
        if (push(sync, rider)) {
            sync.pull()
            changed = mirror.take(rider) || changed
        }
        if (changed) onData()
    }

    private suspend fun run() {
        val p = usable()
        if (p == null) {
            report("none")
            return
        }
        if (p.grantId == null) {
            report("pair-again")
            return
        }
        report("syncing")
        var sync: DeviceSyncSession? = null
        val end = try {
            val s = signInToPhone(p.rider, deviceKeys, connect(p.pin.toCertificatePin()), phones, replica)
            sync = s
            open = s
            exchange(s, p.rider)
            if (files(s, p.rider, filesPerRun).fetched.isNotEmpty()) onData()
            "synced"
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            when ((t as? PairingException)?.code) {
                PairingErrorCode.REVOKED -> {
                    // first: nothing more is asked or sent; the copy goes, so does its position
                    phones.update(p.rider) { it.copy(revokedAt = nowMs(), cursor = 0L, epoch = null) }
                    wipe(p.rider)
                    "revoked"
                }
                PairingErrorCode.BUSY -> "busy"
                PairingErrorCode.OTHER_RIDER -> "other-rider"
                PairingErrorCode.NOT_ALLOWED -> "pair-again"
                PairingErrorCode.PIN_MISMATCH -> "cert-mismatch"
                PairingErrorCode.UNREACHABLE, PairingErrorCode.CLOSED -> "offline"
                else -> "failed"
            }
        } finally {
            open = null
            sync?.stop()
        }
        writesSeen = writes()
        report(end)
    }

    private suspend fun wipe(rider: String) {
        queue.clear(rider)
        mirror.forget()
        replica.forget(rider)
        noFile.clear()
        onData()
    }

    /** Now, or right after what is going on. */
    suspend fun sync() = turn.withLock { run() }

    /**
     * Pairs with the phone in [uri] over [transport], copies everything and then the rides' files. [onCode] shows the
     * number to compare; [onStep]: "copying" once the rider allowed it, "files" with how far it is.
     */
    suspend fun pair(
        uri: String,
        deviceName: String,
        transport: PhoneTransport,
        profile: String?,
        onCode: (String) -> Unit,
        onStep: (step: String, done: Int, total: Int) -> Unit,
    ): PhoneCopy = turn.withLock {
        val counted = HashMap<String, Int>()
        val before = linked()?.rider
        val paired = pairWithPhone(
            uri = uri,
            deviceKeys = deviceKeys,
            deviceName = deviceName,
            transport = transport,
            phones = phones,
            replica = replica,
            profile = profile,
            onCode = onCode,
            onChanged = { m -> for ((k, v) in m) counted[k] = (counted[k] ?: 0) + v.upserted.size },
            nowS = nowMs() / 1000L,
        )
        val rider = paired.grant.rider
        val sync = paired.sync
        open = sync
        try {
            // another phone's rides don't belong in this one's copy
            if (before != null && before != rider) {
                mirror.forget()
                replica.forget(before)
                phones.forget(before)
            }
            onStep("copying", 0, 0)
            exchange(sync, rider)
            var files: SyncFilesResult? = null
            if (!sync.stopped) {
                files = files(sync, rider, Int.MAX_VALUE) { done, total -> onStep("files", done, total) }
                if (files.fetched.isNotEmpty()) onData()
            }
            writesSeen = writes()
            report("synced")
            PhoneCopy(counted["rides"] ?: 0, counted["workouts"] ?: 0, counted["plan"] ?: 0, files)
        } finally {
            open = null
            sync.stop()
        }
    }

    /** Ends the connection that is open now; what arrived stays. */
    fun hangUp() {
        open?.stop()
    }

    /** The phone, its copy and what waits for it, gone from this computer. */
    suspend fun forget(rider: String) {
        val mine = linked()?.rider == rider
        phones.forget(rider)
        if (mine) hangUp()
        turn.withLock {
            if (mine) wipe(rider) else replica.forget(rider)
            report("none")
        }
    }

    /** Whether the paired phone takes this kind of request from this computer. */
    fun canAsk(collection: String): Boolean = usable()?.let { knows(it, collection) && may(it, collection) } == true

    suspend fun isPhoneRide(rideId: String): Boolean = linked() != null && mirror.isFromPhone(rideId)

    /** Asks the phone to share or sign something; it goes out with the next sync, now if possible. */
    suspend fun ask(collection: String, id: String, data: JsonObject): Boolean {
        val p = usable() ?: return false
        queue.put(p.rider, collection, id, data = data)
        scope.launch { sync() }
        return true
    }

    fun clearNotices() {
        val p = linked() ?: return
        queue.clearNotices(p.rider)
        _status.value = _status.value.copy(notices = emptyList())
    }

    fun start() {
        if (timer?.isActive == true) return
        timer = scope.launch {
            report("none")
            while (isActive) {
                if (usable() != null && state != "cert-mismatch") sync()
                delay(everyMs)
            }
        }
        watcher = scope.launch {
            var last = writes()
            while (isActive) {
                delay(afterChangeMs)
                val now = writes()
                // wait until the rider stopped changing things
                if (now != last || now == writesSeen || resting()) {
                    last = now
                    continue
                }
                val p = usable()
                writesSeen = now
                if (p == null || p.lastSyncAt == null || turn.isLocked) continue
                val changes = runCatching { mirror.pending(p.rider).any { may(p, it.collection, it.op) } || mirror.pendingRides(p.rider).isNotEmpty() }.getOrDefault(false)
                if (changes && state != "cert-mismatch") sync() else report()
            }
        }
    }

    companion object {
        fun noticeOf(collection: String, id: String, reason: String, data: JsonObject?, at: Long): ConflictNotice {
            fun text(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = text(data, "name") ?: text(data?.get("workout")?.let { it as? JsonObject }?.get("meta") as? JsonObject, "name")
                ?: text(data?.get("meta") as? JsonObject, "name") ?: text(data?.get("event") as? JsonObject, "name")
            return ConflictNotice(collection, id, reason, at, name, text(data, "day") ?: id.takeIf { collection == "wellness" })
        }
    }
}
