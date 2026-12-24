package fit.daft.storage.db

import androidx.room.RoomDatabase

/**
 * Platform-specific database directory handle (Android `Context` wrapper, Desktop directory path).
 */
expect class PlatformStorageContext

expect object PlatformDatabaseFactory {
    fun daftBuilder(context: PlatformStorageContext, fileName: String): RoomDatabase.Builder<DaftDatabase>
    fun replicaBuilder(context: PlatformStorageContext, fileName: String): RoomDatabase.Builder<ReplicaDatabase>
    fun databaseExists(context: PlatformStorageContext, fileName: String): Boolean
    fun deleteDatabaseFiles(context: PlatformStorageContext, fileName: String): Boolean
}
