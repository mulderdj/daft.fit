package fit.daft.storage.backup

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Desktop atomic backup folder writer (ports `electron/backup-folder.cjs`):
 * writes to `<name>.part` with owner-only `0600` permissions on POSIX, calls `fsync`,
 * and atomically renames to `<name>`.
 */
class DesktopBackupFolder(
    private val directory: File,
) : BackupFolder {
    override val kind: String = "desktop"

    override suspend fun label(): String? = directory.takeIf { it.isDirectory }?.name

    override suspend fun ready(): Boolean = directory.isDirectory && directory.canWrite()

    override suspend fun write(name: String, bytes: ByteArray) {
        BackupFolder.requireValidName(name)
        if (!directory.exists()) directory.mkdirs()
        val part = File(directory, "$name.part")
        val dest = File(directory, name)
        try {
            if (part.exists()) part.delete()
            FileOutputStream(part).use { out ->
                var offset = 0
                while (offset < bytes.size) {
                    val end = minOf(bytes.size, offset + BackupFolder.CHUNK_SIZE)
                    out.write(bytes, offset, end - offset)
                    offset = end
                }
                out.flush()
                out.fd.sync()
            }
            setOwnerOnlyPosixPermissions(part)
            moveAtomic(part, dest)
        } catch (t: Throwable) {
            runCatching { if (part.exists()) part.delete() }
            throw t
        }
    }

    override suspend fun list(): List<String> {
        val entries = directory.list() ?: return emptyList()
        return entries.filter { BackupFileCodec.BACKUP_NAME.matches(it) }.sorted()
    }

    override suspend fun remove(name: String) {
        BackupFolder.requireValidName(name)
        val target = File(directory, name)
        if (target.exists()) target.delete()
    }

    private fun setOwnerOnlyPosixPermissions(file: File) {
        runCatching {
            val perms = PosixFilePermissions.fromString("rw-------")
            Files.setPosixFilePermissions(file.toPath(), perms)
        }
    }

    private fun moveAtomic(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
