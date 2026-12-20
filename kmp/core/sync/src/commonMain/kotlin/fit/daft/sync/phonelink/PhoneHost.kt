package fit.daft.sync.phonelink

import fit.daft.protocol.DeviceGrant
import fit.daft.protocol.DeviceRelay
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.GateDecision
import fit.daft.protocol.PairingErrorCode
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.PhoneDataSource
import fit.daft.protocol.PhonePairing
import fit.daft.protocol.PhoneSignIn
import fit.daft.protocol.PhoneSyncResponder
import fit.daft.protocol.SealedFrame
import fit.daft.protocol.SecureChannel
import fit.daft.protocol.WriteGate
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class PhoneHostStatus(
    val state: String,
    val code: String? = null,
    val uri: String? = null,
    val deviceName: String? = null,
    val grantId: String? = null,
)

/**
 * Phone-side host coordinating pairing-v2 approval, returning computer sign-in,
 * encrypted collection sync, and chunked ride `.fit` transfer over a [NativePhoneLink].
 *
 * Uses only the rider's public key — never touches the rider's secret key.
 * Ported from `src/daft-backend/phone-host.js`.
 */
class PhoneHost(
    private val link: NativePhoneLink,
    private val riderPubkey: () -> String?,
    private val source: PhoneDataSource,
    private val grants: PhoneGrantStore? = null,
    private val writeGateFactory: ((DeviceGrant) -> WriteGate)? = null,
    private val features: List<String> = PairingV2.PHONE_FEATURES,
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val onStatus: (PhoneHostStatus) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()

    private var running = false
    private var served: StartedPhoneLink? = null
    private var pairing: PhonePairing? = null
    private var pendingPeerId: String? = null
    private var askingCode: String? = null
    private var askingDeviceName: String? = null
    private var signingInId: String? = null
    private var signingIn: PhoneSignIn? = null
    private var session: ActiveSession? = null
    private val unsubscribers = ArrayList<() -> Unit>()

    private class ActiveSession(
        val id: String,
        val grantId: String,
        val name: String,
        val byCode: Boolean,
        val channel: SecureChannel,
        val responder: PhoneSyncResponder,
    )

    val isRunning: Boolean get() = running
    val currentCode: String? get() = askingCode
    val connectedGrantId: String? get() = session?.grantId

    private fun keepServing(): Boolean =
        grants != null && (grants.hasActive(riderPubkey()) || grants.hasUntold(riderPubkey()))

    private sealed interface HostEvent {
        data class Message(val id: String, val data: String) : HostEvent
        data class Close(val id: String) : HostEvent
    }

    private var eventChannel: kotlinx.coroutines.channels.Channel<HostEvent>? = null
    private var eventJob: kotlinx.coroutines.Job? = null

    private fun attachListeners() {
        detachListeners()
        val ch = kotlinx.coroutines.channels.Channel<HostEvent>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        eventChannel = ch
        eventJob = scope.launch {
            for (ev in ch) {
                mutex.withLock {
                    when (ev) {
                        is HostEvent.Message -> handleMessage(ev.id, ev.data)
                        is HostEvent.Close -> handleClose(ev.id)
                    }
                }
            }
        }
        unsubscribers += link.onOpen { _, _ -> }
        unsubscribers += link.onMessage { id, data ->
            ch.trySend(HostEvent.Message(id, data))
        }
        unsubscribers += link.onClose { id, _, _ ->
            ch.trySend(HostEvent.Close(id))
        }
    }

    private fun detachListeners() {
        unsubscribers.forEach { runCatching { it() } }
        unsubscribers.clear()
        eventChannel?.close()
        eventChannel = null
        eventJob?.cancel()
        eventJob = null
    }

    suspend fun start(port: Int = 0, ttlSeconds: Long = PairingV2.PAIRING_V2_TTL_SECONDS): String? = mutex.withLock {
        val rider = riderPubkey() ?: run {
            onStatus(PhoneHostStatus("failed", code = "unavailable"))
            return@withLock null
        }
        stopInternal()
        val info = try {
            link.start(port = port, awake = true, ask = true)
        } catch (t: Throwable) {
            onStatus(PhoneHostStatus("failed", code = "unavailable"))
            return@withLock null
        }
        served = info
        running = true
        attachListeners()
        val p = PairingV2.createPhonePairing(
            certificateFingerprint = ByteEncoding.fromBase64Url(info.fingerprintBase64Url, 32),
            hosts = info.hosts,
            port = info.port,
            riderPubkey = rider,
            now = nowS(),
            ttlSeconds = ttlSeconds,
        )
        pairing = p
        onStatus(PhoneHostStatus("showing", uri = p.uri))
        p.uri
    }

    suspend fun allow(): Boolean = mutex.withLock {
        val p = pairing ?: return@withLock false
        val peerId = pendingPeerId ?: return@withLock false
        if (!running || p.state != "awaiting-approval") return@withLock false
        val bundle = p.approve(now = nowS(), features = features)
        grants?.add(bundle.grant)
        openSession(peerId, bundle.grant, bundle.channel, byCode = true)
        val deviceName = askingDeviceName
        askingCode = null
        askingDeviceName = null
        onStatus(PhoneHostStatus("allowed", deviceName = deviceName, grantId = bundle.grant.id))
        link.send(peerId, Nip01.json.encodeToString(SealedFrame.serializer(), bundle.frame))
        true
    }

    suspend fun deny() = mutex.withLock {
        val peerId = pendingPeerId
        pairing?.deny()
        pairing = null
        pendingPeerId = null
        askingCode = null
        askingDeviceName = null
        if (peerId != null) {
            refuse(peerId, PairingErrorCode.NOT_ALLOWED.wire)
        }
        onStatus(PhoneHostStatus("denied"))
        if (!keepServing()) stopInternal()
    }

    suspend fun stop() = mutex.withLock {
        stopInternal()
        onStatus(PhoneHostStatus("stopped"))
    }

    private suspend fun stopInternal() {
        if (!running && served == null) return
        running = false
        detachListeners()
        pairing?.deny()
        pairing = null
        pendingPeerId = null
        askingCode = null
        askingDeviceName = null
        signingInId = null
        signingIn = null
        session?.channel?.close()
        session = null
        served = null
        runCatching { link.stop() }
    }

    private fun openSession(id: String, grant: DeviceGrant, channel: SecureChannel, byCode: Boolean) {
        val gate = writeGateFactory?.invoke(grant) ?: grants?.let { store ->
            object : WriteGate {
                override fun grant(): DeviceGrant? = store.active(grant.id)?.toDeviceGrant()
                override fun log(decision: GateDecision) {
                    store.log(grant.id, grant.name, decision.action, decision.collection, decision.op, decision.code)
                }
            }
        }
        val responder = DeviceSync.createPhoneSyncResponder(
            channel = channel,
            rider = grant.rider,
            source = source,
            gate = gate,
        )
        session = ActiveSession(id, grant.id, grant.name, byCode, channel, responder)
    }

    private suspend fun refuse(id: String, code: String) {
        val errJson = Nip01.json.encodeToString(buildJsonObject {
            put("type", "error")
            put("code", code)
        })
        runCatching { link.send(id, errJson) }
        runCatching { link.disconnect(id) }
    }

    private suspend fun handleMessage(id: String, data: String) {
        if (!running) return
        val busy = session?.let { it.id != id } ?: (pendingPeerId != null && pendingPeerId != id)
        val el = runCatching { Nip01.json.parseToJsonElement(data) }.getOrNull() ?: run {
            refuse(id, if (busy) "used" else "bad-message")
            return
        }
        if (busy) {
            if (el is JsonArray) {
                runCatching { link.send(id, Nip01.json.encodeToString(DeviceRelay.closedMessage(PairingException(PairingErrorCode.BUSY, "Busy")))) }
                runCatching { link.disconnect(id) }
            } else {
                refuse(id, "used")
            }
            return
        }

        val active = session
        if (active != null && active.id == id) {
            val frame = runCatching { Nip01.json.decodeFromJsonElement(SealedFrame.serializer(), el) }.getOrNull() ?: return
            val res = active.responder.handle(frame)
            for (out in res.frames) {
                if (!link.send(id, Nip01.json.encodeToString(SealedFrame.serializer(), out))) break
            }
            if (res.summary != null) {
                onStatus(PhoneHostStatus("synced", grantId = active.grantId, deviceName = active.name))
            }
            if (res.close) {
                active.channel.close()
                session = null
                runCatching { link.disconnect(id) }
                onStatus(PhoneHostStatus("done", grantId = active.grantId))
                if (active.byCode && !keepServing()) stopInternal()
            }
            return
        }

        if (el is JsonArray && pendingPeerId == null) {
            handleSignIn(id, el)
            return
        }

        val p = pairing
        if (p == null || p.state != "open") {
            refuse(id, "used")
            return
        }
        try {
            val hello = Nip01.json.decodeFromJsonElement(fit.daft.protocol.PairingHello.serializer(), el)
            val shown = p.receiveHello(hello, nowS())
            pendingPeerId = id
            askingCode = shown.code
            askingDeviceName = shown.deviceName
            onStatus(PhoneHostStatus("confirm", code = shown.code, deviceName = shown.deviceName))
        } catch (e: PairingException) {
            refuse(id, e.code.wire)
        } catch (_: Throwable) {
            refuse(id, "bad-message")
        }
    }

    private suspend fun handleSignIn(id: String, arr: JsonArray) {
        val store = grants ?: run { link.disconnect(id); return }
        val info = served ?: run { link.disconnect(id); return }
        if (arr.size == 1 && (arr[0] as? JsonPrimitive)?.content == "AUTH") {
            val si = DeviceRelay.createPhoneSignIn(ByteEncoding.fromBase64Url(info.fingerprintBase64Url, 32))
            signingInId = id
            signingIn = si
            link.send(id, Nip01.json.encodeToString(buildJsonArray { si.message.forEach { add(JsonPrimitive(it)) } }))
            return
        }
        val pending = if (signingInId == id) signingIn else null
        signingInId = null
        signingIn = null
        try {
            if (pending == null) throw PairingException(PairingErrorCode.PROOF_REJECTED, "No sign-in started")
            val authEv = arr.getOrNull(1) ?: throw PairingException(PairingErrorCode.BAD_MESSAGE, "Missing AUTH event")
            val result = pending.accept(
                authEvent = authEv,
                findGrant = { gid -> store.get(gid)?.toDeviceGrant() },
                rider = riderPubkey(),
            )
            openSession(id, result.grant, result.channel, byCode = false)
            val welcome = DeviceRelay.welcomeMessage(result.grant, info.hosts, info.port, features)
            val sealed = result.channel.sealJson(Nip01.json.encodeToString(fit.daft.protocol.Welcome.serializer(), welcome))
            link.send(id, Nip01.json.encodeToString(SealedFrame.serializer(), sealed))
            onStatus(PhoneHostStatus("connected", grantId = result.grant.id, deviceName = result.grant.name))
        } catch (t: Throwable) {
            runCatching { link.send(id, Nip01.json.encodeToString(DeviceRelay.closedMessage(t))) }
            runCatching { link.disconnect(id) }
        }
    }

    private suspend fun handleClose(id: String) {
        if (signingInId == id) {
            signingInId = null
            signingIn = null
        }
        if (session?.id == id) {
            session?.channel?.close()
            session = null
        }
        if (pendingPeerId == id) {
            pendingPeerId = null
        }
    }
}
