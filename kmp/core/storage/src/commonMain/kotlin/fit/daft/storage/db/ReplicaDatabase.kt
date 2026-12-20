package fit.daft.storage.db

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

@Entity(
    tableName = "replica_records",
    primaryKeys = ["scope", "recordId"],
)
data class ReplicaRecordEntity(
    val scope: String,
    val recordId: String,
    val seq: Long = 0L,
    val deleted: Boolean = false,
    val payloadJson: String,
)

@Entity(tableName = "replica_blobs")
data class ReplicaBlobEntity(
    @PrimaryKey val hash: String,
    val sizeBytes: Long = 0L,
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReplicaBlobEntity) return false
        return hash == other.hash && sizeBytes == other.sizeBytes && data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = hash.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

@Dao
interface ReplicaDao {
    @Query("SELECT * FROM replica_records WHERE scope = :scope")
    suspend fun recordsInScope(scope: String): List<ReplicaRecordEntity>

    @Query("SELECT * FROM replica_records WHERE scope = :scope AND recordId = :recordId")
    suspend fun getRecord(scope: String, recordId: String): ReplicaRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRecord(record: ReplicaRecordEntity)

    @Query("DELETE FROM replica_records WHERE scope = :scope AND recordId = :recordId")
    suspend fun deleteRecord(scope: String, recordId: String)

    @Query("SELECT * FROM replica_blobs WHERE hash = :hash")
    suspend fun getBlob(hash: String): ReplicaBlobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBlob(blob: ReplicaBlobEntity)

    @Query("DELETE FROM replica_blobs WHERE hash = :hash")
    suspend fun deleteBlob(hash: String)
}

@Database(
    entities = [
        ReplicaRecordEntity::class,
        ReplicaBlobEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@ConstructedBy(ReplicaDatabaseConstructor::class)
abstract class ReplicaDatabase : RoomDatabase() {
    abstract fun replicaDao(): ReplicaDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object ReplicaDatabaseConstructor : RoomDatabaseConstructor<ReplicaDatabase> {
    override fun initialize(): ReplicaDatabase
}
