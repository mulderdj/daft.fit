package fit.daft.storage.smoke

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
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

@Entity(tableName = "smoke_kv")
data class SmokeEntity(
    @PrimaryKey val id: String,
    val value: String,
)

@Dao
interface SmokeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SmokeEntity)

    @Query("SELECT * FROM smoke_kv WHERE id = :id")
    suspend fun findById(id: String): SmokeEntity?

    @Query("DELETE FROM smoke_kv WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [SmokeEntity::class],
    version = 1,
    exportSchema = true,
)
@ConstructedBy(SmokeDatabaseConstructor::class)
abstract class SmokeDatabase : RoomDatabase() {
    abstract fun smokeDao(): SmokeDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object SmokeDatabaseConstructor : RoomDatabaseConstructor<SmokeDatabase> {
    override fun initialize(): SmokeDatabase
}

data class StorageSmokeResult(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

object SmokeStorageCheck {
    suspend fun run(
        builder: RoomDatabase.Builder<SmokeDatabase>,
        driver: SQLiteDriver = BundledSQLiteDriver(),
        driverLabel: String = "BundledSQLiteDriver",
    ): StorageSmokeResult = runCatching {
        val db = builder
            .setDriver(driver)
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        try {
            val dao = db.smokeDao()
            val expected = SmokeEntity(id = "slice0", value = "daft-kmp-ok")
            dao.upsert(expected)
            val actual = dao.findById("slice0")
            require(actual == expected) { "Round-trip mismatch: expected=$expected actual=$actual" }
            dao.deleteById("slice0")
            val afterDelete = dao.findById("slice0")
            require(afterDelete == null) { "Row still present after delete: $afterDelete" }
            StorageSmokeResult(
                name = "Room KMP + $driverLabel",
                passed = true,
                detail = "insert/query/delete round-trip ok",
            )
        } finally {
            db.close()
        }
    }.getOrElse { err ->
        StorageSmokeResult(
            name = "Room KMP + $driverLabel",
            passed = false,
            detail = "${err::class.simpleName}: ${err.message}",
        )
    }
}
