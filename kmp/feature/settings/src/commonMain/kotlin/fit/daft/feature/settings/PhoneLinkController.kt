package fit.daft.feature.settings

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import fit.daft.protocol.CertificatePin
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.sync.phonelink.GrantLogEntry
import fit.daft.sync.phonelink.PhoneConnection
import fit.daft.sync.phonelink.PhoneCopy
import fit.daft.sync.phonelink.PhoneGrantStore
import fit.daft.sync.phonelink.PhoneHost
import fit.daft.sync.phonelink.PhoneHostStatus
import fit.daft.sync.phonelink.PhoneStatus
import fit.daft.sync.phonelink.PhoneTransport
import fit.daft.sync.phonelink.StoredGrant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The phone's "Connect a computer" screens. */
sealed interface HostScreen {
    data class Start(val denied: Boolean = false) : HostScreen
    data object Starting : HostScreen
    data class Showing(val uri: String, val expiresAt: Long) : HostScreen
    data class Confirm(val code: String, val deviceName: String) : HostScreen
    data object Sending : HostScreen
    data class Done(val sent: Map<String, Int>, val deviceName: String) : HostScreen
    data class Failed(val code: String) : HostScreen
}

/** The computer's "Connect to your phone" screens. */
sealed interface ConnectScreen {
    data object Start : ConnectScreen
    data class Paste(val noCode: Boolean = false) : ConnectScreen
    data class Preview(val uri: String, val phoneId: String, val hosts: List<String>, val expiresAt: Long) : ConnectScreen
    data object Connecting : ConnectScreen
    data class Code(val code: String) : ConnectScreen
    data object Copying : ConnectScreen
    data class Files(val done: Int, val total: Int) : ConnectScreen
    data class Done(val copy: PhoneCopy) : ConnectScreen
    data class Failed(val code: String) : ConnectScreen
}

data class PhoneLinkState(
    /** This device can let computers in (a phone). */
    val hosts: Boolean = false,
    /** This device can connect to a phone (a computer). */
    val connects: Boolean = false,
    val host: HostScreen = HostScreen.Start(),
    val computers: List<StoredGrant> = emptyList(),
    val connectedId: String? = null,
    val log: List<GrantLogEntry> = emptyList(),
    /** Why computers can't reach this phone, and whether asking Android again didn't help. */
    val offline: String? = null,
    val stillBlocked: Boolean = false,
    val connect: ConnectScreen = ConnectScreen.Start,
    val phone: PhoneStatus = PhoneStatus(),
    /** Locale key of what to say about the last tap, and the name in it. */
    val say: Pair<String, String>? = null,
)

/**
 * Settings > Devices & sync: the phone's side ("Connect a computer", "Connected computers") and the computer's
 * ("Your phone", "Connect to your phone"). Ported from `views/computer-connect.js`, `views/connected-computers.js`,
 * `views/phone-connect.js` and `views/your-phone.js`.
 */
class PhoneLinkController(
    private val scope: CoroutineScope,
    private val host: PhoneHost? = null,
    private val grants: PhoneGrantStore? = null,
    private val riderPubkey: () -> String? = { null },
    private val connection: PhoneConnection? = null,
    private val connect: (suspend (CertificatePin) -> PhoneTransport)? = null,
    private val deviceName: String = "DAFT.fit",
    private val profile: String = "default",
    private val nowMs: () -> Long,
) {
    private val _state = MutableStateFlow(PhoneLinkState(hosts = host != null, connects = connection != null && connect != null))
    val state: StateFlow<PhoneLinkState> = _state.asStateFlow()
    private val switching = Mutex()
    private var pairing: Job? = null
    private var sent: Map<String, Int> = emptyMap()

    init {
        if (connection != null) scope.launch { connection.status.collect { s -> _state.update { it.copy(phone = s) } } }
        reload()
    }

    /** The computers and their log, as they are stored. */
    fun reload() {
        val store = grants ?: return
        val all = store.list(riderPubkey())
        // another rider's computers are not this rider's business; "" is a computer that couldn't sign in
        val mine = all.map { it.id }.toSet() + ""
        _state.update {
            it.copy(
                computers = all.filter { g -> g.revokedAt == null },
                connectedId = host?.connectedGrantId,
                log = if (all.isEmpty()) emptyList() else store.entries().filter { e -> e.grant in mine }.take(LOG_LINES),
                offline = host?.offline,
                stillBlocked = it.stillBlocked && host?.offline != null && all.any { g -> g.revokedAt == null },
            )
        }
    }

    // --- phone ---

    /** What the phone's server reports. */
    fun onHostStatus(s: PhoneHostStatus) {
        val shown = _state.value.host
        val next: HostScreen? = when (s.state) {
            "starting" -> HostScreen.Starting
            "showing" -> HostScreen.Showing(s.uri.orEmpty(), s.expiresAt ?: 0L)
            "confirm" -> HostScreen.Confirm(s.code.orEmpty(), s.deviceName.orEmpty())
            "allowed" -> HostScreen.Sending
            "sent" -> {
                sent = (sent.keys + s.summary.keys).associateWith { (sent[it] ?: 0) + (s.summary[it] ?: 0) }
                null
            }
            "done" -> HostScreen.Done(sent, s.deviceName.orEmpty()).takeIf { shown is HostScreen.Sending }
            "denied" -> HostScreen.Start(denied = true)
            "failed" -> HostScreen.Failed(s.code ?: "unknown").takeIf { shown !is HostScreen.Start }
            "cancelled" -> HostScreen.Start()
            else -> null
        }
        if (next != null) _state.update { it.copy(host = next) }
        reload()
    }

    /** Computers with access can come in while the app is open; call again when the network may have changed. */
    fun wake() {
        scope.launch {
            host?.serve()
            reload()
        }
        if (connection != null && _state.value.phone.state == "offline") syncNow()
    }

    fun showCode() {
        val h = host ?: return
        sent = emptyMap()
        _state.update { it.copy(host = HostScreen.Starting, say = null) }
        scope.launch { h.start() }
    }

    fun answer(allow: Boolean) {
        val h = host ?: return
        scope.launch { if (allow) h.allow() else h.deny() }
    }

    /** Leaving the screen, or Cancel, stops the code; a computer that signed in by itself stays. */
    fun cancelHost() {
        val at = _state.value.host
        _state.update { it.copy(host = HostScreen.Start()) }
        if (at is HostScreen.Showing || at is HostScreen.Confirm || at is HostScreen.Sending || at is HostScreen.Starting) scope.launch { host?.cancel() }
    }

    fun setScope(id: String, wire: String, on: Boolean) {
        val h = host ?: return
        scope.launch {
            // two switches tapped quickly: the second builds on what the first stored
            val done = switching.withLock {
                val now = grants?.list(riderPubkey())?.firstOrNull { it.id == id && it.revokedAt == null }?.scopes ?: return@launch
                runCatching { h.setScopes(id, if (on) now + wire else now - wire) }.isSuccess
            }
            _state.update { it.copy(say = if (done) null else "computers.failed" to "") }
            reload()
        }
    }

    fun revoke(grant: StoredGrant) {
        val h = host ?: return
        scope.launch {
            val done = runCatching { h.revoke(grant.id) }.isSuccess
            _state.update { it.copy(say = (if (done) "computers.revoked" else "computers.revokeNotSaved") to grant.name) }
            reload()
        }
    }

    /** Android 17 and later: the rider asks for the local network here, the app never by itself. */
    fun allowNetwork() {
        val h = host ?: return
        scope.launch {
            val served = runCatching { h.serve(ask = true) }.getOrDefault(false)
            _state.update { it.copy(stillBlocked = !served, say = null) }
            reload()
        }
    }

    // --- computer ---

    fun go(screen: ConnectScreen) {
        _state.update { it.copy(connect = screen, say = null) }
    }

    /** A link from the paste box, a scanned code or the system: always a preview first. */
    fun showLink(raw: String) {
        val next = try {
            val link = PairingV2.parsePairingLinkV2(raw.trim(), nowMs() / 1000L)
            ConnectScreen.Preview(raw.trim(), phoneId(link.fingerprint), link.hosts, link.expiresAt)
        } catch (e: PairingException) {
            ConnectScreen.Failed(e.code.wire)
        } catch (_: Throwable) {
            ConnectScreen.Failed("bad-link")
        }
        go(next)
    }

    fun connect() {
        val at = _state.value.connect as? ConnectScreen.Preview ?: return
        val link = connection ?: return
        val open = connect ?: return
        go(ConnectScreen.Connecting)
        pairing = scope.launch {
            val end = try {
                val pin = PairingV2.parsePairingLinkV2(at.uri, nowMs() / 1000L).let { CertificatePin(it.hosts, it.port, it.fingerprint) }
                ConnectScreen.Done(
                    link.pair(
                        uri = at.uri, deviceName = deviceName, transport = open(pin), profile = profile,
                        onCode = { go(ConnectScreen.Code(it)) },
                        onStep = { step, done, total -> go(if (step == "files") ConnectScreen.Files(done, total) else ConnectScreen.Copying) },
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingException) {
                ConnectScreen.Failed(e.code.wire)
            } catch (_: Throwable) {
                ConnectScreen.Failed("unknown")
            }
            go(end)
        }
    }

    fun cancelConnect() {
        pairing?.cancel()
        pairing = null
        connection?.hangUp()
        go(ConnectScreen.Start)
    }

    /** What arrived stays; the summary follows. */
    fun stopFiles() {
        connection?.hangUp()
    }

    fun syncNow() {
        val link = connection ?: return
        scope.launch { link.sync() }
    }

    fun forgetPhone() {
        val rider = _state.value.phone.rider ?: return
        scope.launch { connection?.forget(rider) }
    }

    fun clearNotices() {
        connection?.clearNotices()
    }

    companion object {
        private const val LOG_LINES = 20

        /** "AB12 CD34" from a phone's certificate, as both screens show it. */
        fun phoneId(fingerprint: ByteArray): String {
            val hex = ByteEncoding.bytesToHex(fingerprint.copyOf(4)).uppercase()
            return "${hex.take(4)} ${hex.drop(4)}"
        }
    }
}
