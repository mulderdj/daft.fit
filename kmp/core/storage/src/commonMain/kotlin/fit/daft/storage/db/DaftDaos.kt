package fit.daft.storage.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface SessionSampleDao {
    @Query("SELECT * FROM session_samples")
    suspend fun getAll(): List<SessionSampleEntity>

    @Query("SELECT * FROM session_samples WHERE id = :id")
    suspend fun getById(id: String): SessionSampleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: SessionSampleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<SessionSampleEntity>)

    @Query("DELETE FROM session_samples WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM session_samples")
    suspend fun clear()
}

@Dao
interface WorkoutDao {
    @Query("SELECT * FROM workouts")
    suspend fun getAll(): List<WorkoutEntity>

    @Query("SELECT * FROM workouts WHERE id = :id")
    suspend fun getById(id: String): WorkoutEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: WorkoutEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<WorkoutEntity>)

    @Query("DELETE FROM workouts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM workouts")
    suspend fun clear()
}

class ActivitySize(val id: String, val sizeBytes: Long, val payloadJson: String)

@Dao
interface ActivityDao {
    @Query("SELECT * FROM activities")
    suspend fun getAll(): List<ActivityEntity>

    @Query("SELECT * FROM activities WHERE id = :id")
    suspend fun getById(id: String): ActivityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: ActivityEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<ActivityEntity>)

    @Query("DELETE FROM activities WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM activities")
    suspend fun clear()

    /** Every activity without its file, newest first. */
    @Query("SELECT id, sizeBytes, payloadJson FROM activities ORDER BY COALESCE(createdAt, 0) DESC, id DESC")
    suspend fun sizesNewestFirst(): List<ActivitySize>

    @Query("DELETE FROM activities WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}

@Dao
interface RideSummaryDao {
    @Query("SELECT * FROM ride_summaries")
    suspend fun getAll(): List<RideSummaryEntity>

    @Query("SELECT * FROM ride_summaries WHERE id = :id")
    suspend fun getById(id: String): RideSummaryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: RideSummaryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<RideSummaryEntity>)

    @Query("DELETE FROM ride_summaries WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM ride_summaries")
    suspend fun clear()
}

@Dao
interface PlanEntryDao {
    @Query("SELECT * FROM plan_entries")
    suspend fun getAll(): List<PlanEntryEntity>

    @Query("SELECT * FROM plan_entries WHERE id = :id")
    suspend fun getById(id: String): PlanEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: PlanEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<PlanEntryEntity>)

    @Query("DELETE FROM plan_entries WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM plan_entries")
    suspend fun clear()
}

@Dao
interface ExternalRideDao {
    @Query("SELECT * FROM external_rides")
    suspend fun getAll(): List<ExternalRideEntity>

    @Query("SELECT * FROM external_rides WHERE id = :id")
    suspend fun getById(id: String): ExternalRideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: ExternalRideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<ExternalRideEntity>)

    @Query("DELETE FROM external_rides WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM external_rides")
    suspend fun clear()
}

@Dao
interface HiddenRideDao {
    @Query("SELECT * FROM hidden_rides")
    suspend fun getAll(): List<HiddenRideEntity>

    @Query("SELECT * FROM hidden_rides WHERE id = :id")
    suspend fun getById(id: String): HiddenRideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: HiddenRideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<HiddenRideEntity>)

    @Query("DELETE FROM hidden_rides WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM hidden_rides")
    suspend fun clear()
}

@Dao
interface WellnessDayDao {
    @Query("SELECT * FROM wellness_days")
    suspend fun getAll(): List<WellnessDayEntity>

    @Query("SELECT * FROM wellness_days WHERE id = :id")
    suspend fun getById(id: String): WellnessDayEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: WellnessDayEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<WellnessDayEntity>)

    @Query("DELETE FROM wellness_days WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM wellness_days")
    suspend fun clear()
}

@Dao
interface RideRatingDao {
    @Query("SELECT * FROM ride_ratings")
    suspend fun getAll(): List<RideRatingEntity>

    @Query("SELECT * FROM ride_ratings WHERE id = :id")
    suspend fun getById(id: String): RideRatingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: RideRatingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<RideRatingEntity>)

    @Query("DELETE FROM ride_ratings WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM ride_ratings")
    suspend fun clear()
}

@Dao
interface RideIntervalsDao {
    @Query("SELECT * FROM ride_intervals")
    suspend fun getAll(): List<RideIntervalsEntity>

    @Query("SELECT * FROM ride_intervals WHERE id = :id")
    suspend fun getById(id: String): RideIntervalsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: RideIntervalsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<RideIntervalsEntity>)

    @Query("DELETE FROM ride_intervals WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM ride_intervals")
    suspend fun clear()
}

@Dao
interface IgnoredExternalIdDao {
    @Query("SELECT * FROM ignored_external_ids")
    suspend fun getAll(): List<IgnoredExternalIdEntity>

    @Query("SELECT * FROM ignored_external_ids WHERE id = :id")
    suspend fun getById(id: String): IgnoredExternalIdEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: IgnoredExternalIdEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<IgnoredExternalIdEntity>)

    @Query("DELETE FROM ignored_external_ids WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM ignored_external_ids")
    suspend fun clear()
}

@Dao
interface ShoeDao {
    @Query("SELECT * FROM shoes")
    suspend fun getAll(): List<ShoeEntity>

    @Query("SELECT * FROM shoes WHERE id = :id")
    suspend fun getById(id: String): ShoeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: ShoeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<ShoeEntity>)

    @Query("DELETE FROM shoes WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM shoes")
    suspend fun clear()
}

@Dao
interface BikeDao {
    @Query("SELECT * FROM bikes")
    suspend fun getAll(): List<BikeEntity>

    @Query("SELECT * FROM bikes WHERE id = :id")
    suspend fun getById(id: String): BikeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: BikeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<BikeEntity>)

    @Query("DELETE FROM bikes WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM bikes")
    suspend fun clear()
}

@Dao
interface KvDao {
    @Query("SELECT * FROM kv_store WHERE `key` = :key")
    suspend fun get(key: String): KvEntity?

    @Query("SELECT * FROM kv_store")
    suspend fun getAll(): List<KvEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: KvEntity)

    @Query("DELETE FROM kv_store WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM kv_store")
    suspend fun clear()
}

@Dao
interface SyncOutboxDao {
    @Query("SELECT * FROM sync_outbox ORDER BY nextAttemptAt ASC, createdAt ASC")
    suspend fun getAll(): List<SyncOutboxEntity>

    @Query("SELECT * FROM sync_outbox WHERE nextAttemptAt <= :nowMs ORDER BY createdAt ASC")
    suspend fun due(nowMs: Long): List<SyncOutboxEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: SyncOutboxEntity)

    @Query("DELETE FROM sync_outbox WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM sync_outbox")
    suspend fun clear()
}
