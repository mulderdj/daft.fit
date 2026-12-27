package fit.daft.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.util.UUID

/**
 * One running app per data folder, so two never write to the same database. The first holds a lock
 * the OS drops when it ends, however it ends; a later one leaves its links and files in a small
 * folder the first one looks at.
 */
class SingleInstance(dataDir: File) {
    private val lockFile = File(dataDir, "app.lock")
    private val inbox = File(dataDir, "open")
    private val args = ListSerializer(String.serializer())
    private var file: RandomAccessFile? = null
    private var lock: FileLock? = null

    /** True when this is the only one (or when the folder can't be locked at all: starting matters more). */
    fun claim(): Boolean {
        val opened = runCatching {
            lockFile.parentFile.mkdirs()
            RandomAccessFile(lockFile, "rw")
        }.getOrElse { return true }
        val got = try {
            opened.channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        } catch (_: java.io.IOException) {
            return true
        }
        if (got == null) {
            opened.close()
            return false
        }
        file = opened
        lock = got
        return true
    }

    fun release() {
        runCatching { lock?.release() }
        runCatching { file?.close() }
        lock = null
        file = null
    }

    fun handOver(launch: DesktopLaunch) {
        inbox.mkdirs()
        val name = UUID.randomUUID().toString()
        val part = File(inbox, "$name.part")
        part.writeText(Json.encodeToString(args, launch.deepLinks + launch.files.map { it.absolutePath }))
        Files.move(part.toPath(), File(inbox, "$name.json").toPath())
    }

    /** What later launches were asked to open; an empty one only wants the window. */
    fun launches(): Flow<DesktopLaunch> = flow {
        while (true) {
            for (f in inbox.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.lastModified() }) {
                val asked = runCatching { Json.decodeFromString(args, f.readText()) }.getOrNull()
                // Only one that is gone is passed on, or it would be opened again and again.
                if (f.delete() && asked != null) emit(DesktopCli.parse(asked.toTypedArray()))
            }
            delay(POLL_MS)
        }
    }.flowOn(Dispatchers.IO)

    private companion object {
        const val POLL_MS = 400L
    }
}
