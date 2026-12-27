package fit.daft.ai.bridge

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom

/** One AI app's connection: a request in, an answer out. */
internal interface AiConnection {
    /** Bytes read into [into], or -1 when the other side is done. */
    fun read(into: ByteArray): Int
    fun write(bytes: ByteArray)
    /** Everything is written: the other side reads it to the end. */
    fun finish()
    fun close()
}

/** Where AI apps on this computer connect. Never TCP, so no web page and no other computer can reach it. */
internal interface AiListener {
    val address: String
    /** The next connection; throws when closed. */
    fun accept(): AiConnection
    fun close()
}

/** Linux and macOS: a Unix socket only this user can open. */
internal class UnixListener(private val path: Path) : AiListener {
    override val address: String = path.toString()
    private val channel: ServerSocketChannel

    init {
        runCatching { Files.deleteIfExists(path) }
        channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            channel.bind(UnixDomainSocketAddress.of(path))
            AiEndpoint.applyPosixPermissions(path, "rw-------")
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    override fun accept(): AiConnection {
        val client = channel.accept()
        return object : AiConnection {
            override fun read(into: ByteArray): Int = client.read(ByteBuffer.wrap(into))
            override fun write(bytes: ByteArray) {
                val left = ByteBuffer.wrap(bytes)
                while (left.hasRemaining()) client.write(left)
            }
            override fun finish() { client.shutdownOutput() }
            override fun close() { client.close() }
        }
    }

    override fun close() {
        runCatching { channel.close() }
        runCatching { Files.deleteIfExists(path) }
    }
}

/** Windows: a named pipe with a name nobody can guess, closed to other computers. What Node's `net.connect` opens there. */
internal class PipeListener(override val address: String = newName()) : AiListener {
    private val win = Kernel32.INSTANCE

    @Volatile
    private var closed = false

    /** The instance the next AI app connects to: made ahead, so the pipe exists as soon as the address is written. */
    private var next: WinNT.HANDLE = instance(first = true)

    private fun instance(first: Boolean): WinNT.HANDLE {
        val handle = win.CreateNamedPipe(
            address,
            WinBase.PIPE_ACCESS_DUPLEX or (if (first) FIRST_INSTANCE else 0),
            WinBase.PIPE_TYPE_BYTE or WinBase.PIPE_READMODE_BYTE or WinBase.PIPE_WAIT or WinBase.PIPE_REJECT_REMOTE_CLIENTS,
            WinBase.PIPE_UNLIMITED_INSTANCES,
            BUFFER,
            BUFFER,
            0,
            null,
        )
        if (handle == null || handle == WinBase.INVALID_HANDLE_VALUE) throw IOException("CreateNamedPipe: ${win.GetLastError()}")
        return handle
    }

    override fun accept(): AiConnection {
        while (true) {
            val pipe = next
            val error = if (win.ConnectNamedPipe(pipe, null)) WinError.ERROR_SUCCESS else win.GetLastError()
            // An app that connected and left before we looked: on to the next one.
            val left = error == WinError.ERROR_NO_DATA
            if (closed || (error != WinError.ERROR_SUCCESS && error != WinError.ERROR_PIPE_CONNECTED && !left)) {
                win.CloseHandle(pipe)
                throw IOException("closed ($error)")
            }
            next = instance(first = false)
            if (!left) return PipeConnection(pipe)
            win.CloseHandle(pipe)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        // Wakes accept(), which waits inside Windows until someone connects.
        val wake = win.CreateFile(address, WinNT.GENERIC_READ or WinNT.GENERIC_WRITE, 0, null, WinNT.OPEN_EXISTING, 0, null)
        if (wake != null && wake != WinBase.INVALID_HANDLE_VALUE) win.CloseHandle(wake)
    }

    private inner class PipeConnection(private val pipe: WinNT.HANDLE) : AiConnection {
        @Volatile
        private var done = false

        @Volatile
        private var answered = false

        // Looks before it reads: a read that waits can't be stopped from another thread.
        override fun read(into: ByteArray): Int {
            val there = IntByReference()
            while (true) {
                synchronized(this) {
                    if (done || !win.PeekNamedPipe(pipe, null, 0, null, there, null)) return -1
                    if (there.value > 0) {
                        val got = IntByReference()
                        return if (win.ReadFile(pipe, into, minOf(into.size, there.value), got, null)) got.value else -1
                    }
                }
                Thread.sleep(POLL_MS)
            }
        }

        override fun write(bytes: ByteArray) {
            var from = 0
            while (from < bytes.size) {
                val part = bytes.copyOfRange(from, minOf(bytes.size, from + BUFFER))
                val wrote = IntByReference()
                if (!win.WriteFile(pipe, part, part.size, wrote, null)) throw IOException("WriteFile: ${win.GetLastError()}")
                from += wrote.value
            }
        }

        /** Waits until the other side has read everything. */
        override fun finish() { answered = win.FlushFileBuffers(pipe) }

        override fun close() = synchronized(this) {
            if (!done) {
                done = true
                // Disconnecting also ends a write that waits, but Node takes it as an error. After a
                // whole answer only the handle is closed, which Node takes as the end.
                if (!answered) win.DisconnectNamedPipe(pipe)
                win.CloseHandle(pipe)
            }
        }
    }

    companion object {
        /** FILE_FLAG_FIRST_PIPE_INSTANCE: fails if another program already took the name. */
        private const val FIRST_INSTANCE = 0x00080000
        private const val BUFFER = 64 * 1024
        private const val POLL_MS = 10L

        private fun newName(): String {
            val id = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { b -> (b.toInt() and 0xff).toString(16).padStart(2, '0') }
            return "\\\\.\\pipe\\daft-fit-$id"
        }
    }
}
