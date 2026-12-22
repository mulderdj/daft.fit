package fit.daft.storage.db

import androidx.room.Room
import androidx.room.RoomDatabase
import java.io.File

actual class PlatformStorageContext(val directory: File) {
    init {
        directory.mkdirs()
    }
}

actual object PlatformDatabaseFactory {
    actual fun daftBuilder(context: PlatformStorageContext, fileName: String): RoomDatabase.Builder<DaftDatabase> {
        context.directory.mkdirs()
        val dbFile = File(context.directory, fileName)
        return Room.databaseBuilder(name = dbFile.absolutePath)
    }

    actual fun replicaBuilder(context: PlatformStorageContext, fileName: String): RoomDatabase.Builder<ReplicaDatabase> {
        context.directory.mkdirs()
        val dbFile = File(context.directory, fileName)
        return Room.databaseBuilder(name = dbFile.absolutePath)
    }

    actual fun databaseExists(context: PlatformStorageContext, fileName: String): Boolean =
        File(context.directory, fileName).exists()

    actual fun deleteDatabaseFiles(context: PlatformStorageContext, fileName: String): Boolean {
        val main = File(context.directory, fileName)
        var removed = false
        for (f in listOf(main, File("${main.path}-wal"), File("${main.path}-shm"), File("${main.path}.lck"), File("${main.path}-journal"))) {
            if (f.exists() && f.delete()) removed = true
        }
        return removed
    }
}
