package fit.daft.hardware.ble

import fit.daft.hardware.gatt.FtmsCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure-Kotlin port of `src/ble/trainer-control.js`:
 * - Serialized single-in-flight trainer command channel.
 * - While a command is in flight, only the newest target waits behind it.
 * - Confirmed-hex deduplication avoids re-sending targets the trainer already holds.
 * - Handles FTMS `opCodeNotSupported` fallback, `controlNotPermitted` automatic
 *   `RequestControl` retry, and silent mode if the first command times out.
 */
class TrainerControl(
    private val scope: CoroutineScope,
    private val write: suspend (ByteArray) -> Unit,
    private val replies: Boolean,
    private val log: (kind: String, text: String) -> Unit = { _, _ -> },
    private val timeoutMs: Long = CONTROL_TIMEOUT_MS,
    private val retryMs: Long = RETRY_MS,
    private val attempts: Int = ATTEMPTS,
) {
    data class Command(
        val bytes: ByteArray,
        val what: String,
        val fallback: Command? = null,
    ) {
        override fun equals(other: Any?): Boolean =
            other is Command && bytes.contentEquals(other.bytes) && what == other.what && fallback == other.fallback

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + what.hashCode()
    }

    private sealed class Outcome {
        data object Ok : Outcome()
        data object Timeout : Outcome()
        data object Closed : Outcome()
        data class Refused(val code: Int) : Outcome()
        data class Error(val error: Throwable) : Outcome()
    }

    private data class Waiter(val op: Int, val deferred: CompletableDeferred<FtmsCodec.ControlPointResponse?>)

    private val mutex = Mutex()
    private var closed = false
    private var answered = false
    private var silent = !replies
    private var waiter: Waiter? = null
    private var confirmed: String? = null
    private var current: Command? = null
    private var pending: Command? = null
    private var latest: Command? = null
    private val first = ArrayList<ByteArray>()
    private var forget = false
    private var runner: Job? = null

    private suspend fun exchange(bytes: ByteArray): Outcome {
        if (closed) return Outcome.Closed
        val expectedOp = if (bytes.isNotEmpty()) BleBytes.u8(bytes, 0) else 0
        val w = if (silent) null else Waiter(expectedOp, CompletableDeferred()).also { waiter = it }
        try {
            write(bytes)
        } catch (t: Throwable) {
            if (waiter === w) waiter = null
            return if (closed) Outcome.Closed else Outcome.Error(t)
        }
        if (closed) {
            if (waiter === w) waiter = null
            return Outcome.Closed
        }
        if (w == null) return Outcome.Ok
        val got = withTimeoutOrNull(timeoutMs) { w.deferred.await() }
        if (waiter === w) waiter = null
        if (closed) return Outcome.Closed
        if (got == null) return Outcome.Timeout
        return if (got.ok) Outcome.Ok else Outcome.Refused(got.resultCode)
    }

    private suspend fun deliver(cmd: Command): Boolean {
        var asked = false
        log("control", cmd.what)
        for (attempt in 1..attempts) {
            val out = exchange(cmd.bytes)
            when (out) {
                is Outcome.Ok -> return true
                is Outcome.Closed -> return false
                is Outcome.Refused -> {
                    if (out.code == FtmsCodec.ResultCode.OP_CODE_NOT_SUPPORTED && cmd.fallback != null) {
                        return deliver(cmd.fallback)
                    }
                    if (out.code != FtmsCodec.ResultCode.CONTROL_NOT_PERMITTED || asked) {
                        return false
                    }
                    asked = true
                    exchange(FtmsCodec.encodeRequestControl())
                }
                is Outcome.Timeout, is Outcome.Error -> {
                    val why = if (out is Outcome.Timeout) "no answer" else ((out as Outcome.Error).error.message ?: out.error.toString())
                    if (attempt == attempts) {
                        log("error", "${cmd.what} not sent: $why")
                        return false
                    }
                    log("retry", "${cmd.what}: $why, trying again")
                    if (out is Outcome.Error && retryMs > 0L) {
                        delay(retryMs)
                    }
                }
            }
            if (closed || pending != null) return false
        }
        return false
    }

    private fun ensureRunnerLocked() {
        if (runner?.isActive == true) return
        runner = scope.launch {
            var sent = false
            while (true) {
                val action = mutex.withLock {
                    if (closed || (!forget && pending == null)) {
                        current = null
                        runner = null
                        return@launch
                    }
                    if (forget) {
                        forget = false
                        val list = first.toList()
                        first.clear()
                        Pair(list, null)
                    } else {
                        val next = pending
                        pending = null
                        current = next
                        Pair(emptyList(), next)
                    }
                }
                val (commandsFirst, cmd) = action
                if (commandsFirst.isNotEmpty()) {
                    for (b in commandsFirst) exchange(b)
                    confirmed = null
                    continue
                }
                if (cmd != null) {
                    val key = BleBytes.toHex(cmd.bytes)
                    if (key == confirmed) {
                        sent = true
                    } else {
                        confirmed = null
                        sent = deliver(cmd)
                        if (sent) confirmed = key
                    }
                }
            }
        }
    }

    suspend fun target(cmd: Command): Boolean {
        val job = mutex.withLock {
            if (closed) return false
            latest = cmd
            val cur = current
            pending = if (runner?.isActive == true && cur != null && cur.bytes.contentEquals(cmd.bytes)) null else cmd
            ensureRunnerLocked()
            runner
        }
        job?.join()
        return !closed
    }

    fun targetAsync(cmd: Command) {
        scope.launch { target(cmd) }
    }

    suspend fun again(commands: List<ByteArray>, resend: Boolean = false): Boolean {
        val job = mutex.withLock {
            if (closed) return false
            forget = true
            first.addAll(commands)
            if (resend && pending == null) pending = latest
            ensureRunnerLocked()
            runner
        }
        job?.join()
        return !closed
    }

    suspend fun request(command: ByteArray): Boolean {
        val out = exchange(command)
        if (out is Outcome.Timeout && !answered) {
            silent = true
            log("status", "Trainer does not answer commands; sending without waiting")
        }
        if (out is Outcome.Error) throw out.error
        return out is Outcome.Ok
    }

    fun onReply(reply: FtmsCodec.ControlPointResponse) {
        answered = true
        silent = !replies
        val w = waiter
        if (w != null && w.op == reply.requestOpCode) {
            w.deferred.complete(reply)
        }
    }

    fun close() {
        closed = true
        pending = null
        first.clear()
        val w = waiter
        waiter = null
        w?.deferred?.complete(null)
        runner?.cancel()
        runner = null
    }

    companion object {
        const val CONTROL_TIMEOUT_MS: Long = 2000L
        const val RETRY_MS: Long = 250L
        const val ATTEMPTS: Int = 3
    }
}
