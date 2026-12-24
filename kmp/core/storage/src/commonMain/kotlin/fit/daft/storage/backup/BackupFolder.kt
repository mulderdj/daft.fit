package fit.daft.storage.backup

/**
 * Streaming backup folder abstraction matching `src/backup/folders.js`.
 * Only filenames matching [BackupFileCodec.BACKUP_NAME] are ever written, listed, or removed.
 */
interface BackupFolder {
    val kind: String
    suspend fun label(): String?
    suspend fun ready(): Boolean
    suspend fun write(name: String, bytes: ByteArray)
    suspend fun list(): List<String>
    suspend fun remove(name: String)

    companion object {
        const val CHUNK_SIZE: Int = 512 * 1024
        const val MAX_CHUNK_SIZE: Int = 1024 * 1024

        fun requireValidName(name: String) {
            if (!BackupFileCodec.BACKUP_NAME.matches(name)) {
                throw IllegalArgumentException("Not a backup file name: $name")
            }
        }
    }
}
