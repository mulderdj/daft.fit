package fit.daft.sync.phonelink

import fit.daft.protocol.DeviceGrant
import fit.daft.protocol.DeviceRelay
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.DeviceWrite
import fit.daft.protocol.GateApplyResult
import fit.daft.protocol.GateDecision
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingHello
import fit.daft.protocol.PairingV2
import fit.daft.protocol.PhoneDataSource
import fit.daft.protocol.PhoneErrorMessage
import fit.daft.protocol.PhonePairing
import fit.daft.protocol.PhoneSignIn
import fit.daft.protocol.PhoneSyncResponder
import fit.daft.protocol.SealedFrame
import fit.daft.protocol.SecureChannel
import fit.daft.protocol.WantsFileResult
import fit.daft.protocol.Welcome
import fit.daft.protocol.WriteGate
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

/**
 * What the phone's side of the link is doing: starting, showing (the code), confirm, allowed, sent, done, denied,
 * cancelled, failed, serving, offline, connected, synced, disconnected, revoked.
 */
data class PhoneHostStatus(
    val state: String,
    val code: String? = null,
    val uri: String? = null,
    val expiresAt: Long? = null,
    val deviceName: String? = null,
    val grantId: String? = null,
    /** Records sent per collection in this answer ("sent"). */
    val summary: Map<String, Int> = emptyMap(),
)

/** The port the phone served on last, so computers find it again. */
interface PhonePort {
    fun get(): Int
    fun set(port: Int)
}

/**
 * The phone's side of "Connect a computer" (pairing v2), and of the computers that come back on their own.
 * Ported from `src/daft-backend/phone-host.js`.
 *
 * Only the rider's public key is ever used here, never the secret key. One computer at a time. Without
 * [grants] it is one copy per code and the server stops after it; with them it keeps serving, on the same
 * port, as long as a computer has access, or has yet to hear that it lost it.
 *
 * Everything here runs on one thread at a time ([loop]), so a revoke can cut in between two frames of an answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneHost(
    private val link: NativePhoneLink,
    private val riderPubkey: () -> String?,
    private val source: PhoneDataSource,
    private val grants: PhoneGrantStore? = null,
    /** Where a computer's changes go once they passed the gate; null: this phone takes none. */
    private val writes: WriteGate? = null,
    private val port: PhonePort? = null,
    private val features: List<String> = PairingV2.PHONE_FEATURES,
    private val signInMs: Long = 10_000L,
    private val idleMs: Long = 120_000L,
    private val nowMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    private val nowS: () -> Long = { nowMs() / 1000L },
    private val onStatus: (PhoneHostStatus) -> Unit = {},
) {
    private val loop = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + loop)

    /** Starting and stopping the server, one after the other. */
    private val turn = Mutex()

    private class Asking(val code: String, val deviceName: String)
    private class SigningIn(val id: String, val signIn: PhoneSignIn)
    private class Session(
        val id: String,
        val grantId: String,
        val name: String,
        val byCode: Boolean,
        val channel: SecureChannel,
        val responder: PhoneSyncResponder,
    )
    private class Event(val id: String, val data: String?) // data null: closed

    @Volatile private var running = false
    @Volatile private var pairing: PhonePairing? = null

    /** The computer waiting for Allow. */
    @Volatile private var peer: String? = null
    @Volatile private var asking: Asking? = null

    /** The computer with access that is connected now. */
    @Volatile private var session: Session? = null
    @Volatile private var served: StartedPhoneLink? = null
    private var signingIn: SigningIn? = null
    private var expiry: Job? = null
    private var events: Job? = null
    private val offs = ArrayList<() -> Unit>()

    /** A connection that does nothing makes way: a timer for each. */
    private val quiet = HashMap<String, Job>()

    val isRunning: Boolean get() = running
    val currentCode: String? get() = asking?.code
    val connectedGrantId: String? get() = session?.grantId

    /** Why computers can't reach this phone now: a start failure's code. */
    @Volatile
    var offline: String? = null
        private set

    private fun status(s: PhoneHostStatus) {
        runCatching { onStatus(s) }
    }

    private fun startFailure(err: Throwable): String =
        (err as? PhoneLinkStartException)?.code?.takeIf { it in START_CODES } ?: "unknown"

    private fun encode(frame: SealedFrame): String = Nip01.json.encodeToString(SealedFrame.serializer(), frame)

    private suspend fun trySend(id: String, text: String): Boolean = runCatching { link.send(id, text) }.getOrDefault(false)

    private suspend fun hangUp(id: String) {
        runCatching { link.disconnect(id) }
    }

    private fun stopQuiet(id: String?) {
        quiet.remove(id)?.cancel()
    }

    private fun hangUpAfter(id: String, ms: Long) {
        stopQuiet(id)
        quiet[id] = scope.launch {
            delay(ms)
            quiet.remove(id)
            hangUp(id)
        }
    }

    private fun keepServing(): Boolean =
        grants != null && (grants.hasActive(riderPubkey()) || grants.hasUntold(riderPubkey()))

    private fun endSession() {
        val s = session
        stopQuiet(s?.id)
        session = null
        s?.channel?.close()
    }

    private fun endPairing() {
        expiry?.cancel()
        expiry = null
        pairing?.let { if (it.state == "open" || it.state == "awaiting-approval") it.deny() }
        pairing = null
        peer = null
        asking = null
    }

    private suspend fun stopNow(final: PhoneHostStatus? = null) {
        if (!running) return
        running = false
        offs.forEach { runCatching { it() } }
        offs.clear()
        events?.cancel()
        events = null
        quiet.values.forEach { it.cancel() }
        quiet.clear()
        endPairing()
        endSession()
        signingIn = null
        served = null
        runCatching { link.stop() }
        if (final != null) status(final)
    }

    private suspend fun sleep() {
        if (pairing == null && session == null) runCatching { link.awake(false) }
    }

    /** A code, or the copy it led to, is over: keep serving if a computer may come back. */
    private suspend fun over(final: PhoneHostStatus) {
        if (!running) return
        if (!keepServing()) {
            stopNow(final)
            return
        }
        val waiting = peer
        endPairing()
        if (session?.byCode == true) endSession()
        if (waiting != null) hangUp(waiting)
        sleep()
        status(final)
    }

    /** A computer's connection ended; a code on the screen stays if it wasn't for this one. */
    private suspend fun left(s: Session, final: PhoneHostStatus) {
        if (s.byCode) {
            over(final)
            return
        }
        endSession()
        sleep()
        status(PhoneHostStatus("disconnected", code = final.code, grantId = s.grantId, deviceName = s.name))
    }

    /** Before Allow, failures go back in plain text. */
    private suspend fun refuse(id: String, code: String) {
        trySend(id, Nip01.json.encodeToString(buildJsonObject {
            put("type", "error")
            put("code", code)
        }))
        hangUp(id)
    }

    private fun openSession(id: String, grant: DeviceGrant, channel: SecureChannel, byCode: Boolean) {
        val gate = grants?.let { store -> GrantGate(store, grant, writes) }
        session = Session(
            id, grant.id, grant.name, byCode, channel,
            DeviceSync.createPhoneSyncResponder(channel = channel, rider = grant.rider, source = source, gate = gate),
        )
        if (grants != null) hangUpAfter(id, idleMs)
    }

    /** What a computer may do now, and the log of what it asked; the changes themselves go to [writes]. */
    private class GrantGate(private val store: PhoneGrantStore, private val grant: DeviceGrant, private val writes: WriteGate?) : WriteGate {
        override fun grant(): DeviceGrant? = store.active(grant.id)?.toDeviceGrant()

        override suspend fun apply(write: DeviceWrite, allowed: () -> Boolean): GateApplyResult =
            writes?.apply(write, allowed) ?: super.apply(write, allowed)

        override suspend fun wantsFile(ride: String, sha256: String, size: Long): WantsFileResult =
            writes?.wantsFile(ride, sha256, size) ?: super.wantsFile(ride, sha256, size)

        override suspend fun storeFile(ride: String, sha256: String, bytes: ByteArray, allowed: () -> Boolean) {
            writes?.storeFile(ride, sha256, bytes, allowed)
        }

        override fun log(decision: GateDecision) {
            store.log(grant.id, grant.name, decision.action, decision.collection, decision.op, decision.code)
        }
    }

    private fun welcome(grant: DeviceGrant, on: StartedPhoneLink, channel: SecureChannel): String {
        val w = DeviceRelay.welcomeMessage(grant, on.hosts, on.port, features)
        return encode(channel.sealJson(Nip01.json.encodeToString(Welcome.serializer(), w)))
    }

    /** A computer the rider allowed before. */
    private suspend fun onSignIn(id: String, msg: JsonArray) {
        val store = grants
        val info = served
        if (store == null || info == null) {
            hangUp(id)
            return
        }
        if (msg.size == 1 && (msg[0] as? JsonPrimitive)?.content == "AUTH") {
            val signIn = DeviceRelay.createPhoneSignIn(ByteEncoding.fromBase64Url(info.fingerprintBase64Url, 32))
            signingIn = SigningIn(id, signIn)
            trySend(id, Nip01.json.encodeToString(buildJsonArray { signIn.message.forEach { add(JsonPrimitive(it)) } }))
            return
        }
        val pending = signingIn?.takeIf { it.id == id }?.signIn
        signingIn = null
        var asked = ""
        try {
            if (pending == null) throw PairingException(PairingErrorCode.PROOF_REJECTED, "No sign-in was started")
            val result = pending.accept(
                authEvent = msg.getOrNull(1) ?: throw PairingException(PairingErrorCode.BAD_MESSAGE, "Missing sign-in"),
                findGrant = { gid ->
                    asked = gid
                    store.get(gid)?.toDeviceGrant()
                },
                rider = riderPubkey(),
            )
            val grant = result.grant
            openSession(id, grant, result.channel, byCode = false)
            store.touch(grant.id, lastSeenAt = nowMs())
            store.log(grant.id, grant.name, "access", "", "", "ok")
            runCatching { link.awake(true) }
            if (result.channel.closed) return // revoked in that moment
            trySend(id, welcome(grant, info, result.channel))
            status(PhoneHostStatus("connected", grantId = grant.id, deviceName = grant.name))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val code = (t as? PairingException)?.code ?: PairingErrorCode.BAD_MESSAGE
            store.log("", "", "access", "", "", code.wire)
            val sent = trySend(id, Nip01.json.encodeToString(DeviceRelay.closedMessage(t)))
            hangUp(id)
            if (code == PairingErrorCode.REVOKED && sent) {
                runCatching { store.told(asked) }
                if (pairing == null && session == null && !keepServing()) stopNow() // that was the last one
            }
        }
    }

    /** A message over the secure channel. */
    private suspend fun onRequest(s: Session, msg: JsonElement) {
        if (grants != null) hangUpAfter(s.id, idleMs)
        val r = try {
            s.responder.handle(Nip01.json.decodeFromJsonElement(SealedFrame.serializer(), msg))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (session !== s) return // revoked or stopped while it was answering
            // the rider's data couldn't be read: end it, the computer sees the phone leave
            hangUp(s.id)
            left(s, PhoneHostStatus("failed", code = "unknown"))
            return
        }
        // one frame at a time; stop if the computer is gone, or lost its access meanwhile
        for (f in r.frames) {
            if (session !== s || !trySend(s.id, encode(f))) break
            if (grants != null && session === s) hangUpAfter(s.id, idleMs)
        }
        if (session !== s) return
        r.summary?.let {
            runCatching { grants?.touch(s.grantId, lastSyncAt = nowMs()) }
            status(
                if (s.byCode) PhoneHostStatus("sent", summary = it, grantId = s.grantId, deviceName = s.name)
                else PhoneHostStatus("synced", grantId = s.grantId, deviceName = s.name),
            )
        }
        if (r.close) {
            if (grants != null) hangUp(s.id)
            left(s, PhoneHostStatus("done", grantId = s.grantId, deviceName = s.name))
        }
    }

    private suspend fun onMessage(id: String, data: String) {
        if (!running) return
        val s = session
        val busy = if (s != null) s.id != id else peer != null && peer != id
        val msg = runCatching { Nip01.json.parseToJsonElement(data) }.getOrNull()
        if (msg == null) {
            refuse(id, if (busy) "used" else "bad-message")
            return
        }
        if (busy) {
            if (msg !is JsonArray) {
                refuse(id, "used")
                return
            }
            trySend(id, Nip01.json.encodeToString(DeviceRelay.closedMessage(PairingException(PairingErrorCode.BUSY, "Busy"))))
            hangUp(id)
            return
        }
        if (s != null) {
            onRequest(s, msg)
            return
        }
        if (msg is JsonArray && peer == null) {
            onSignIn(id, msg)
            return
        }

        // the computer's hello
        val p = pairing
        if (p == null || p.state != "open") {
            refuse(id, "used")
            return
        }
        try {
            val shown = p.receiveHello(Nip01.json.decodeFromJsonElement(PairingHello.serializer(), msg), nowS())
            stopQuiet(id) // the rider takes the time they need
            peer = id
            asking = Asking(shown.code, shown.deviceName)
            status(PhoneHostStatus("confirm", code = shown.code, deviceName = shown.deviceName))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val code = (t as? PairingException)?.code?.wire ?: "bad-message"
            refuse(id, code)
            // too many bad tries, or the code ran out: this code is finished
            if (pairing?.state == "closed") over(PhoneHostStatus("failed", code = code))
        }
    }

    private suspend fun onClose(id: String) {
        if (signingIn?.id == id) signingIn = null
        stopQuiet(id)
        if (!running) return
        // the computer left: before Allow, this code is over; after, the copy is
        val s = session
        if (s?.id == id) {
            left(s, PhoneHostStatus("done", grantId = s.grantId, deviceName = s.name))
        } else if (peer == id && pairing?.state == "awaiting-approval") {
            over(PhoneHostStatus("failed", code = "closed"))
        }
    }

    /** (Re)starts the server; throws what the native side threw. */
    private suspend fun listen(awake: Boolean, ask: Boolean): StartedPhoneLink {
        stopNow()
        offline = null
        val wanted = port?.get() ?: 0
        val info = try {
            try {
                link.start(port = wanted, awake = awake, ask = ask)
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                if (wanted == 0 || startFailure(err) != "unknown") throw err
                link.start(port = 0, awake = awake, ask = ask) // something else has the port now
            }
        } catch (e: CancellationException) {
            throw e
        } catch (err: Throwable) {
            offline = startFailure(err)
            throw err
        }
        served = info
        if (grants != null) port?.set(info.port)
        running = true
        val queue = Channel<Event>(Channel.UNLIMITED)
        events = scope.launch {
            for (e in queue) {
                try {
                    if (e.data == null) onClose(e.id) else onMessage(e.id, e.data)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    // one bad message never stops the server
                }
            }
        }
        // every new connection must sign in (or say hello) in time
        offs += link.onOpen { id, _ -> scope.launch { if (grants != null && running) hangUpAfter(id, signInMs) } }
        offs += link.onMessage { id, data -> queue.trySend(Event(id, data)) }
        offs += link.onClose { id, _, _ -> queue.trySend(Event(id, null)) }
        return info
    }

    /**
     * Serves the computers the rider allowed before, without a code. Call it again when the network may have
     * changed: it listens on the new address, unless a computer is connected or a code is showing.
     * [ask]: the rider tapped Allow, so Android may ask them. True when it serves.
     */
    suspend fun serve(ask: Boolean = false): Boolean = withContext(loop) {
        turn.withLock {
            if (pairing != null || session != null) return@withLock running
            if (!keepServing()) {
                offline = null
                stopNow()
                return@withLock false
            }
            try {
                listen(awake = false, ask = ask)
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                status(PhoneHostStatus("offline", code = startFailure(err)))
                return@withLock false
            }
            status(PhoneHostStatus("serving"))
            true
        }
    }

    /** Serves, and makes the link to show (as a QR code and to copy). */
    suspend fun start(ttlSeconds: Long = PairingV2.PAIRING_V2_TTL_SECONDS): String? = withContext(loop) {
        turn.withLock {
            val rider = riderPubkey()
            if (rider == null) {
                stopNow()
                status(PhoneHostStatus("failed", code = "unavailable"))
                return@withLock null
            }
            status(PhoneHostStatus("starting"))
            val info = try {
                listen(awake = true, ask = true)
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                status(PhoneHostStatus("failed", code = startFailure(err)))
                return@withLock null
            }
            val shown = try {
                PairingV2.createPhonePairing(
                    certificateFingerprint = ByteEncoding.fromBase64Url(info.fingerprintBase64Url, 32),
                    hosts = info.hosts,
                    port = info.port,
                    riderPubkey = rider,
                    now = nowS(),
                    ttlSeconds = ttlSeconds,
                )
            } catch (err: Throwable) {
                over(PhoneHostStatus("failed", code = (err as? PairingException)?.code?.wire ?: "unknown"))
                return@withLock null
            }
            pairing = shown
            expiry = scope.launch {
                delay((shown.link.expiresAt - nowS()).coerceAtLeast(0L) * 1000L)
                if (pairing === shown && shown.state != "enrolled") over(PhoneHostStatus("failed", code = "expired"))
            }
            status(PhoneHostStatus("showing", uri = shown.uri, expiresAt = shown.link.expiresAt))
            shown.uri
        }
    }

    /** The rider tapped Allow. */
    suspend fun allow(): Boolean = withContext(loop) {
        val p = pairing
        val id = peer
        if (!running || p == null || id == null || p.state != "awaiting-approval") return@withContext false
        val bundle = p.approve(now = nowS(), features = features)
        expiry?.cancel()
        try {
            grants?.add(bundle.grant) // first: a computer the phone can't remember gets nothing
        } catch (_: Throwable) {
            bundle.channel.close()
            hangUp(id)
            over(PhoneHostStatus("failed", code = "unknown"))
            return@withContext false
        }
        openSession(id, bundle.grant, bundle.channel, byCode = true)
        status(PhoneHostStatus("allowed", deviceName = asking?.deviceName, grantId = bundle.grant.id))
        trySend(id, encode(bundle.frame))
        true
    }

    /** The rider tapped Don't allow. */
    suspend fun deny() = withContext(loop) {
        val p = pairing
        if (!running || p == null) return@withContext
        val id = peer
        p.deny()
        peer = null
        if (id != null) refuse(id, PairingErrorCode.NOT_ALLOWED.wire)
        over(PhoneHostStatus("denied"))
    }

    /** What a computer may do, from now on; it hears so if it is connected. */
    suspend fun setScopes(id: String, scopes: List<String>): StoredGrant? = withContext(loop) {
        val grant = grants?.setScopes(id, scopes) ?: return@withContext null
        val s = session
        val info = served
        if (info != null && s != null && s.grantId == id && !s.byCode && !s.channel.closed) {
            trySend(s.id, welcome(grant.toDeviceGrant(), info, s.channel))
        }
        grant
    }

    /**
     * Takes a computer's access away, now: stored first, then its connection is cut. Nothing waits for what the
     * phone was still sending. Throws when it couldn't be stored; the computer is refused until a restart then.
     */
    suspend fun revoke(id: String) = withContext(loop) {
        val store = grants ?: return@withContext
        val name = store.get(id)?.name.orEmpty()
        val failure = runCatching { store.revoke(id) }.exceptionOrNull()
        val s = session
        if (s != null && s.grantId == id) {
            val bye = if (s.channel.closed) null else encode(s.channel.seal(PhoneErrorMessage(code = PairingErrorCode.REVOKED.wire)))
            endSession()
            if (s.byCode) endPairing()
            if (bye != null) trySend(s.id, bye)
            hangUp(s.id)
            sleep()
        }
        runCatching { store.log(id, name, "access", "", "revoke", "ok") }
        status(PhoneHostStatus("revoked", grantId = id, deviceName = name))
        if (pairing == null && session == null && !keepServing()) stopNow()
        if (failure != null) throw failure
    }

    /** The rider left the screen, or tapped Cancel: a computer that signed in stays. */
    suspend fun cancel() = withContext(loop) {
        session?.takeIf { it.byCode }?.let { hangUp(it.id) }
        if (pairing != null || grants == null) over(PhoneHostStatus("cancelled"))
    }

    /** Stops serving altogether. */
    suspend fun stop() = withContext(loop) {
        turn.withLock { stopNow() }
    }

    companion object {
        private val START_CODES = setOf("no-network", "local-network-denied", "local-network-undeclared", "unavailable")
    }
}
