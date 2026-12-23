package fit.daft.sync.relay

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ShareEndpointRules
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.absoluteValue

data class PublishResult(
    val url: String,
    val ok: Boolean,
    val reason: String = "",
)

interface RelaySocket {
    val isClosed: Boolean
    suspend fun send(text: String)
    suspend fun receive(): String?
    suspend fun close()
}

fun interface RelaySocketFactory {
    suspend fun connect(url: String, timeoutMs: Long): RelaySocket
}

/** Ktor WebSockets implementation of [RelaySocketFactory]. */
class KtorRelaySocketFactory(
    private val httpClient: HttpClient = HttpClient { install(WebSockets) },
) : RelaySocketFactory {
    override suspend fun connect(url: String, timeoutMs: Long): RelaySocket {
        val session: WebSocketSession = withTimeout(timeoutMs) {
            httpClient.webSocketSession(url)
        }
        return object : RelaySocket {
            private var closed = false
            override val isClosed: Boolean get() = closed

            override suspend fun send(text: String) {
                session.send(Frame.Text(text))
            }

            override suspend fun receive(): String? {
                while (true) {
                    val frame = session.incoming.receiveCatching().getOrNull() ?: run {
                        closed = true
                        return null
                    }
                    if (frame is Frame.Text) return frame.readText()
                }
            }

            override suspend fun close() {
                closed = true
                runCatching {
                    session.close(CloseReason(CloseReason.Codes.NORMAL, "bye"))
                }
            }
        }
    }
}

/**
 * Multi-relay WebSocket pool with NIP-42 AUTH (`kind 22242`), single retry on
 * `auth-required`, subscription dedup, signature verification on every queried
 * event, idle disconnect, and strict `canContact` enforcement.
 *
 * Logs only `ShareEndpointRules.hostOf(url)` + reason (never event content).
 * Ported from `src/daft-backend/relay-client.js`.
 */
class RelayClient(
    private val canContact: (String) -> Boolean,
    private val signer: (NostrEventTemplate) -> NostrEvent,
    private val socketFactory: RelaySocketFactory = KtorRelaySocketFactory(),
    private val connectTimeoutMs: Long = CONNECT_TIMEOUT_MS,
    private val queryTimeoutMs: Long = QUERY_TIMEOUT_MS,
    private val idleCloseMs: Long = IDLE_CLOSE_MS,
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    private val log: (String) -> Unit = {},
    dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val poolMutex = Mutex()
    private val connections = LinkedHashMap<String, ManagedConnection>()
    private var subSeq = 0L

    private class ManagedConnection(
        val url: String,
        val socket: RelaySocket,
        private val onMessage: (JsonArray) -> Unit,
        private val onClosed: () -> Unit,
        private val scope: CoroutineScope,
    ) {
        val sendMutex = Mutex()

        // The reader and every publish or query change these at the same time, so each change is atomic.
        val okWaiters = MutableStateFlow<Map<String, CompletableDeferred<Pair<Boolean, String>>>>(emptyMap())
        val subWaiters = MutableStateFlow<Map<String, SubState>>(emptyMap())
        var lastChallenge: String? = null
        var challengeWaiter: CompletableDeferred<String>? = null
        var authDone = false
        var idleJob: Job? = null
        val closed = CompletableDeferred<Unit>()
        private var readerJob: Job? = null

        class SubState(
            val events: MutableList<NostrEvent> = ArrayList(),
            val eose: CompletableDeferred<Unit> = CompletableDeferred(),
        )

        fun startReader() {
            readerJob = scope.launch {
                try {
                    while (!socket.isClosed) {
                        val raw = socket.receive() ?: break
                        val el = runCatching { Nip01.json.parseToJsonElement(raw) }.getOrNull()
                        val arr = el as? JsonArray ?: continue
                        onMessage(arr)
                    }
                } finally {
                    failAll("closed")
                    onClosed()
                }
            }
        }

        suspend fun sendJson(text: String) {
            sendMutex.withLock {
                socket.send(text)
            }
        }

        fun failAll(reason: String) {
            closed.complete(Unit)
            okWaiters.getAndUpdate { emptyMap() }.values.forEach { it.complete(false to reason) }
            subWaiters.getAndUpdate { emptyMap() }.values.forEach { it.eose.complete(Unit) }
        }

        suspend fun closeQuietly() {
            idleJob?.cancel()
            readerJob?.cancel()
            failAll("closed")
            runCatching { socket.close() }
        }
    }

    private suspend fun getOrConnect(url: String): ManagedConnection {
        poolMutex.withLock {
            val existing = connections[url]
            if (existing != null && !existing.socket.isClosed && !existing.closed.isCompleted) {
                existing.idleJob?.cancel()
                return existing
            }
            connections.remove(url)
        }
        val socket = socketFactory.connect(url, connectTimeoutMs)
        lateinit var conn: ManagedConnection
        conn = ManagedConnection(
            url = url,
            socket = socket,
            onMessage = { arr -> handleFrame(conn, arr) },
            onClosed = {
                scope.launch {
                    poolMutex.withLock {
                        if (connections[url] === conn) connections.remove(url)
                    }
                }
            },
            scope = scope,
        )
        conn.startReader()
        poolMutex.withLock {
            connections[url] = conn
        }
        return conn
    }

    private fun scheduleIdleClose(conn: ManagedConnection) {
        if (idleCloseMs <= 0L) return
        conn.idleJob?.cancel()
        conn.idleJob = scope.launch {
            delay(idleCloseMs)
            val hasWork = conn.okWaiters.value.isNotEmpty() || conn.subWaiters.value.isNotEmpty()
            if (!hasWork) {
                poolMutex.withLock {
                    if (connections[conn.url] === conn) connections.remove(conn.url)
                }
                conn.closeQuietly()
            }
        }
    }

    private fun handleFrame(conn: ManagedConnection, arr: JsonArray) {
        val kind = (arr.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return
        when (kind) {
            "AUTH" -> {
                val challenge = (arr.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return
                conn.lastChallenge = challenge
                conn.authDone = false
                conn.challengeWaiter?.complete(challenge)
                conn.challengeWaiter = null
            }

            "OK" -> {
                val eventId = (arr.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return
                val ok = (arr.getOrNull(2) as? JsonPrimitive)?.booleanOrNull ?: false
                val msg = (arr.getOrNull(3) as? JsonPrimitive)?.contentOrNull ?: ""
                conn.okWaiters.getAndUpdate { it - eventId }[eventId]?.complete(ok to msg)
            }

            "EVENT" -> {
                val subId = (arr.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return
                val evEl = arr.getOrNull(2) ?: return
                val verified = Nip01.verifySignedEvent(evEl) ?: return
                conn.subWaiters.value[subId]?.events?.add(verified)
            }

            "EOSE" -> {
                val subId = (arr.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return
                conn.subWaiters.value[subId]?.eose?.complete(Unit)
            }

            "CLOSED" -> {
                val subId = (arr.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return
                conn.subWaiters.value[subId]?.eose?.complete(Unit)
            }
        }
    }

    private suspend fun authenticate(conn: ManagedConnection, challenge: String): Boolean {
        val authTemplate = NostrEventTemplate(
            kind = NIP42_AUTH_KIND,
            createdAt = nowS(),
            tags = listOf(
                listOf("relay", conn.url),
                listOf("challenge", challenge),
            ),
            content = "",
        )
        val signed = runCatching { signer(authTemplate) }.getOrNull() ?: return false
        val waiter = CompletableDeferred<Pair<Boolean, String>>()
        conn.okWaiters.update { it + (signed.id to waiter) }
        return try {
            val frame = buildJsonArray {
                add(JsonPrimitive("AUTH"))
                add(Nip01.json.encodeToJsonElement(signed))
            }
            conn.sendJson(Nip01.json.encodeToString(frame))
            val res = withTimeoutOrNull(connectTimeoutMs) { waiter.await() }
            val ok = res?.first == true
            if (ok) conn.authDone = true
            ok
        } catch (_: Throwable) {
            false
        } finally {
            conn.okWaiters.update { it - signed.id }
        }
    }

    private suspend fun sendEventAndAwaitOk(conn: ManagedConnection, event: NostrEvent): Pair<Boolean, String> {
        val waiter = CompletableDeferred<Pair<Boolean, String>>()
        conn.okWaiters.update { it + (event.id to waiter) }
        return try {
            val frame = buildJsonArray {
                add(JsonPrimitive("EVENT"))
                add(Nip01.json.encodeToJsonElement(event))
            }
            conn.sendJson(Nip01.json.encodeToString(frame))
            withTimeoutOrNull(queryTimeoutMs) { waiter.await() } ?: (false to "timeout")
        } catch (t: Throwable) {
            false to (t.message ?: "network error")
        } finally {
            conn.okWaiters.update { it - event.id }
        }
    }

    suspend fun publishOne(url: String, event: NostrEvent): PublishResult {
        if (!canContact(url)) {
            val reason = "blocked: not one of your servers"
            log("${ShareEndpointRules.hostOf(url)} publish $reason")
            return PublishResult(url, ok = false, reason = reason)
        }
        return try {
            val conn = getOrConnect(url)
            var (ok, reason) = sendEventAndAwaitOk(conn, event)
            if (!ok && reason.lowercase().startsWith("auth-required")) {
                val challenge = waitForChallenge(conn)
                if (challenge != null && authenticate(conn, challenge)) {
                    val retry = sendEventAndAwaitOk(conn, event)
                    ok = retry.first
                    reason = retry.second
                }
            }
            scheduleIdleClose(conn)
            if (!ok) {
                log("${ShareEndpointRules.hostOf(url)} publish failed: $reason")
            }
            PublishResult(url, ok = ok, reason = reason)
        } catch (t: Throwable) {
            val reason = t.message?.takeIf { it.isNotBlank() } ?: "connection failed"
            log("${ShareEndpointRules.hostOf(url)} publish failed: $reason")
            PublishResult(url, ok = false, reason = reason)
        }
    }

    private suspend fun waitForChallenge(conn: ManagedConnection): String? {
        conn.lastChallenge?.let { return it }
        val waiter = conn.challengeWaiter ?: CompletableDeferred<String>().also { conn.challengeWaiter = it }
        return withTimeoutOrNull(connectTimeoutMs) { waiter.await() }
    }

    suspend fun publish(urls: List<String>, event: NostrEvent): List<PublishResult> = coroutineScope {
        urls.distinct().map { url ->
            async { publishOne(url, event) }
        }.awaitAll()
    }

    suspend fun query(
        urls: List<String>,
        filter: JsonObject,
        timeoutMs: Long = queryTimeoutMs,
    ): List<NostrEvent> = coroutineScope {
        val uniqueUrls = urls.distinct()
        val results = uniqueUrls.map { url ->
            async { queryOne(url, filter, timeoutMs) }
        }.awaitAll()
        val dedup = LinkedHashMap<String, NostrEvent>()
        for (list in results) {
            for (ev in list) {
                if (!dedup.containsKey(ev.id)) {
                    dedup[ev.id] = ev
                }
            }
        }
        dedup.values.sortedWith(compareByDescending<NostrEvent> { it.createdAt }.thenBy { it.id })
    }

    private suspend fun queryOne(url: String, filter: JsonObject, timeoutMs: Long): List<NostrEvent> {
        if (!canContact(url)) {
            log("${ShareEndpointRules.hostOf(url)} query blocked: not one of your servers")
            return emptyList()
        }
        return try {
            val conn = getOrConnect(url)
            val subId = "s${(++subSeq).absoluteValue}"
            val state = ManagedConnection.SubState()
            conn.subWaiters.update { it + (subId to state) }
            try {
                // If relay sent an AUTH challenge before querying, authenticate first.
                val challenge = conn.lastChallenge
                if (challenge != null && !conn.authDone) {
                    authenticate(conn, challenge)
                }
                val reqFrame = buildJsonArray {
                    add(JsonPrimitive("REQ"))
                    add(JsonPrimitive(subId))
                    add(filter)
                }
                conn.sendJson(Nip01.json.encodeToString(reqFrame))
                withTimeoutOrNull(timeoutMs) { state.eose.await() }
                runCatching {
                    val closeFrame = buildJsonArray {
                        add(JsonPrimitive("CLOSE"))
                        add(JsonPrimitive(subId))
                    }
                    conn.sendJson(Nip01.json.encodeToString(closeFrame))
                }
                state.events.toList()
            } finally {
                conn.subWaiters.update { it - subId }
                scheduleIdleClose(conn)
            }
        } catch (t: Throwable) {
            val reason = t.message?.takeIf { it.isNotBlank() } ?: "query failed"
            log("${ShareEndpointRules.hostOf(url)} query failed: $reason")
            emptyList()
        }
    }

    suspend fun close() {
        val toClose = poolMutex.withLock {
            val all = connections.values.toList()
            connections.clear()
            all
        }
        for (c in toClose) {
            c.closeQuietly()
        }
    }

    companion object {
        const val NIP42_AUTH_KIND: Int = 22242
        const val CONNECT_TIMEOUT_MS: Long = 8_000L
        const val QUERY_TIMEOUT_MS: Long = 8_000L
        const val IDLE_CLOSE_MS: Long = 60_000L
    }
}
