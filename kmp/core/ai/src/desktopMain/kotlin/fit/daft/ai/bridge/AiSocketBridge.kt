package fit.daft.ai.bridge

import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import fit.daft.ai.coach.CoachContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-only bridge: a Unix domain socket ([UnixListener]), or on Windows a named pipe ([PipeListener]) — ZERO TCP listeners.
 *
 * Wire protocol (100% compatible with `server/mcp/client.mjs` & `electron/ai-bridge.cjs`):
 *   Client writes: `{v: 1, token, tool, args}\n`
 *   Server writes: `{ok: true, result}\n` | `{ok: false, code, message}\n` and closes socket immediately (EOF).
 */
class AiSocketBridge(
    private val dataDir: Path,
    private val gate: AiGate,
    private val maxRequestBytes: Int = MAX_REQUEST_BYTES,
    private val maxAnswerBytes: Int = MAX_ANSWER_BYTES,
    private val maxOpen: Int = MAX_OPEN,
    private val askTimeoutMs: Long = ASK_TIMEOUT_MS,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val running = AtomicBoolean(false)
    private val openClients = ConcurrentHashMap.newKeySet<AiConnection>()

    @Volatile
    private var listener: AiListener? = null

    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null

    val address: String? get() = listener?.address
    fun isListening(): Boolean = running.get() && listener != null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        var opened: AiListener? = null
        val ch = try {
            (if (windows) PipeListener() else UnixListener(AiEndpoint.newAddress(dataDir))).also {
                opened = it
                AiEndpoint.writeEndpoint(dataDir, it.address)
                listener = it
            }
        } catch (t: Throwable) {
            running.set(false)
            opened?.close()
            throw t
        }

        val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = bridgeScope
        acceptJob = bridgeScope.launch {
            while (running.get()) {
                val client = try {
                    ch.accept()
                } catch (_: Throwable) {
                    break
                }
                if (openClients.size >= maxOpen) {
                    sendAndClose(client, CoachContract.refusalJson("busy"))
                    continue
                }
                openClients += client
                bridgeScope.launch {
                    try {
                        handleClient(client)
                    } finally {
                        openClients -= client
                        runCatching { client.close() }
                    }
                }
            }
        }
    }

    private suspend fun handleClient(client: AiConnection) = coroutineScope {
        // Reading waits until something comes, so a silent AI app is hung up on.
        val hangUp = launch {
            delay(askTimeoutMs)
            runCatching { client.close() }
        }
        val rawLine = readSingleLine(client)
        hangUp.cancel()
        val reply = when (rawLine) {
            is ReadResult.TooLarge -> CoachContract.refusalJson("bad-request")
            is ReadResult.Closed -> return@coroutineScope
            is ReadResult.Line -> {
                val parsed = runCatching { json.parseToJsonElement(rawLine.text) }.getOrNull()
                if (parsed == null) {
                    CoachContract.refusalJson("bad-request")
                } else {
                    try {
                        gate.answer(parsed)
                    } catch (_: Throwable) {
                        CoachContract.refusalJson("failed")
                    }
                }
            }
        }
        sendAndClose(client, reply)
    }

    private sealed class ReadResult {
        data class Line(val text: String) : ReadResult()
        data object TooLarge : ReadResult()
        data object Closed : ReadResult()
    }

    private fun readSingleLine(client: AiConnection): ReadResult {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = try {
                client.read(buf)
            } catch (_: Throwable) {
                return ReadResult.Closed
            }
            if (n < 0) {
                return if (out.size() == 0) ReadResult.Closed else ReadResult.Line(out.toByteArray().decodeToString())
            }
            if (n == 0) continue
            val chunk = buf.copyOf(n)
            val nl = chunk.indexOf('\n'.code.toByte())
            val sliceLen = if (nl >= 0) nl else chunk.size
            if (out.size() + sliceLen > maxRequestBytes) {
                return ReadResult.TooLarge
            }
            out.write(chunk, 0, sliceLen)
            if (nl >= 0) {
                return ReadResult.Line(out.toByteArray().decodeToString())
            }
        }
    }

    private fun sendAndClose(client: AiConnection, obj: JsonObject) {
        try {
            var line = json.encodeToString(JsonObject.serializer(), obj)
            var bytes = (line + "\n").encodeToByteArray()
            if (bytes.size > maxAnswerBytes) {
                line = json.encodeToString(JsonObject.serializer(), CoachContract.refusalJson("too-large"))
                bytes = (line + "\n").encodeToByteArray()
            }
            client.write(bytes)
            runCatching { client.finish() }
        } catch (_: Throwable) {
            // Client disconnected
        } finally {
            runCatching { client.close() }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        val open = listener
        listener = null
        runCatching { open?.close() }
        for (client in openClients.toList()) {
            runCatching { client.close() }
        }
        openClients.clear()
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
        AiEndpoint.clearEndpoint(dataDir)
    }

    companion object {
        private val windows = System.getProperty("os.name").orEmpty().lowercase().startsWith("win")
        const val MAX_REQUEST_BYTES: Int = 1024 * 1024
        const val MAX_ANSWER_BYTES: Int = 4 * 1024 * 1024
        const val MAX_OPEN: Int = 16
        const val ASK_TIMEOUT_MS: Long = 10_000L
    }
}
