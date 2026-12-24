package fit.daft.storage.db

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers

@Database(
    entities = [
        SessionSampleEntity::class,
        WorkoutEntity::class,
        ActivityEntity::class,
        RideSummaryEntity::class,
        PlanEntryEntity::class,
        ExternalRideEntity::class,
        HiddenRideEntity::class,
        WellnessDayEntity::class,
        RideRatingEntity::class,
        RideIntervalsEntity::class,
        IgnoredExternalIdEntity::class,
        ShoeEntity::class,
        BikeEntity::class,
        KvEntity::class,
        SyncOutboxEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@ConstructedBy(DaftDatabaseConstructor::class)
abstract class DaftDatabase : RoomDatabase() {
    abstract fun sessionSampleDao(): SessionSampleDao
    abstract fun workoutDao(): WorkoutDao
    abstract fun activityDao(): ActivityDao
    abstract fun rideSummaryDao(): RideSummaryDao
    abstract fun planEntryDao(): PlanEntryDao
    abstract fun externalRideDao(): ExternalRideDao
    abstract fun hiddenRideDao(): HiddenRideDao
    abstract fun wellnessDayDao(): WellnessDayDao
    abstract fun rideRatingDao(): RideRatingDao
    abstract fun rideIntervalsDao(): RideIntervalsDao
    abstract fun ignoredExternalIdDao(): IgnoredExternalIdDao
    abstract fun shoeDao(): ShoeDao
    abstract fun bikeDao(): BikeDao
    abstract fun kvDao(): KvDao
    abstract fun syncOutboxDao(): SyncOutboxDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object DaftDatabaseConstructor : RoomDatabaseConstructor<DaftDatabase> {
    override fun initialize(): DaftDatabase
}

data class StorageSmokeResult(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

/**
 * Boot-time smoke check verifying Room KMP + SQLite driver round-trip on the
 * production [DaftDatabase] schema (replaces Slice 0's `SmokeDatabase`).
 */
object StorageSmokeCheck {
    suspend fun run(
        builder: RoomDatabase.Builder<DaftDatabase>,
        driver: SQLiteDriver = BundledSQLiteDriver(),
        driverLabel: String = "BundledSQLiteDriver",
    ): StorageSmokeResult = runCatching {
        val db = builder
            .setDriver(driver)
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        try {
            val dao = db.kvDao()
            val expected = KvEntity(key = "smoke:check", value = "daft-kmp-ok", updatedAt = 1L)
            dao.put(expected)
            val actual = dao.get("smoke:check")
            require(actual == expected) { "Round-trip mismatch: expected=$expected actual=$actual" }
            dao.delete("smoke:check")
            val afterDelete = dao.get("smoke:check")
            require(afterDelete == null) { "Row still present after delete: $afterDelete" }
            StorageSmokeResult(
                name = "Room KMP DaftDatabase + $driverLabel",
                passed = true,
                detail = "15-table schema kv insert/query/delete ok",
            )
        } finally {
            db.close()
        }
    }.getOrElse { err ->
        StorageSmokeResult(
            name = "Room KMP DaftDatabase + $driverLabel",
            passed = false,
            detail = "${err::class.simpleName}: ${err.message}",
        )
    }
}
