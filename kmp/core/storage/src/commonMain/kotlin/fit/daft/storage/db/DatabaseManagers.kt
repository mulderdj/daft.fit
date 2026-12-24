package fit.daft.storage.db

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9._-]")

internal fun sanitizeDbId(id: String): String {
    val clean = id.trim().replace(SAFE_ID_REGEX, "_")
    require(clean.isNotEmpty()) { "Database identifier cannot be blank" }
    return clean
}

/**
 * Manages per-rider Room KMP [DaftDatabase] instances.
 *
 * Naming invariant:
 * - `"default"` -> `store.db`
 * - any other rider id -> `store_<sanitizedRiderId>.db`
 */
class RiderDatabaseManager(
    private val context: PlatformStorageContext,
    private val driver: SQLiteDriver = BundledSQLiteDriver(),
) {
    private val openDbs = LinkedHashMap<String, DaftDatabase>()

    fun fileNameFor(riderId: String): String =
        if (riderId == "default") "store.db" else "store_${sanitizeDbId(riderId)}.db"

    fun open(riderId: String = "default"): DaftDatabase {
        openDbs[riderId]?.let { return it }
        val db = PlatformDatabaseFactory.daftBuilder(context, fileNameFor(riderId))
            .setDriver(driver)
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        openDbs[riderId] = db
        return db
    }

    fun store(riderId: String = "default"): DaftStore = DaftStore(open(riderId))

    fun close(riderId: String) {
        openDbs.remove(riderId)?.close()
    }

    fun deleteRider(riderId: String): Boolean {
        close(riderId)
        return PlatformDatabaseFactory.deleteDatabaseFiles(context, fileNameFor(riderId))
    }

    fun exists(riderId: String): Boolean =
        PlatformDatabaseFactory.databaseExists(context, fileNameFor(riderId))

    fun closeAll() {
        val all = openDbs.values.toList()
        openDbs.clear()
        for (db in all) db.close()
    }
}

/**
 * Manages separate per-phone [ReplicaDatabase] files (`replica_<phoneId>.db`).
 * Forgetting a paired phone closes and deletes its database file cleanly without
 * touching any rider tables.
 */
class ReplicaDatabaseManager(
    private val context: PlatformStorageContext,
    private val driver: SQLiteDriver = BundledSQLiteDriver(),
) {
    private val openDbs = LinkedHashMap<String, ReplicaDatabase>()

    fun fileNameFor(phoneId: String): String = "replica_${sanitizeDbId(phoneId)}.db"

    fun open(phoneId: String): ReplicaDatabase {
        openDbs[phoneId]?.let { return it }
        val db = PlatformDatabaseFactory.replicaBuilder(context, fileNameFor(phoneId))
            .setDriver(driver)
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        openDbs[phoneId] = db
        return db
    }

    fun close(phoneId: String) {
        openDbs.remove(phoneId)?.close()
    }

    fun forget(phoneId: String): Boolean {
        close(phoneId)
        return PlatformDatabaseFactory.deleteDatabaseFiles(context, fileNameFor(phoneId))
    }

    fun exists(phoneId: String): Boolean =
        PlatformDatabaseFactory.databaseExists(context, fileNameFor(phoneId))

    fun closeAll() {
        val all = openDbs.values.toList()
        openDbs.clear()
        for (db in all) db.close()
    }
}
