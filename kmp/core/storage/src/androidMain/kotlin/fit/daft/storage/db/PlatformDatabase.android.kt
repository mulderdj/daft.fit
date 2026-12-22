package fit.daft.storage.db

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import java.io.File

actual class PlatformStorageContext(val context: Context) {
    val appContext: Context get() = context.applicationContext ?: context
}

actual object PlatformDatabaseFactory {
    actual fun daftBuilder(context: PlatformStorageContext, fileName: String): RoomDatabase.Builder<DaftDatabase> {
        val dbFile = context.appContext.getDatabasePath(fileName)
        dbFile.parentFile?.mkdirs()
        return Room.databaseBuilder(
            context = context.appContext,
            klass = DaftDatabase::class.java,
            name = dbFile.absolutePath,
        )
    }

    actual fun replicaBuilder(context: PlatformStorageContext, fileName: String): RoomDatabase.Builder<ReplicaDatabase> {
        val dbFile = context.appContext.getDatabasePath(fileName)
        dbFile.parentFile?.mkdirs()
        return Room.databaseBuilder(
            context = context.appContext,
            klass = ReplicaDatabase::class.java,
            name = dbFile.absolutePath,
        )
    }

    actual fun databaseExists(context: PlatformStorageContext, fileName: String): Boolean =
        context.appContext.getDatabasePath(fileName).exists()

    actual fun deleteDatabaseFiles(context: PlatformStorageContext, fileName: String): Boolean {
        val main = context.appContext.getDatabasePath(fileName)
        var removed = false
        for (f in listOf(main, File("${main.path}-wal"), File("${main.path}-shm"), File("${main.path}.lck"), File("${main.path}-journal"))) {
            if (f.exists() && f.delete()) removed = true
        }
        return removed
    }
}
