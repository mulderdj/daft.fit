package fit.daft.storage.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Room KMP entities covering all 13 logical stores from `src/storage/idb.js`
 * (`DEFAULT_STORES`) plus `kv_store` and `sync_outbox`.
 *
 * Each store table keeps key queryable columns plus `payloadJson` holding the
 * exact tagged-JSON record so `.daftbackup` export/import round-trips losslessly
 * with JS/Electron peers (including unknown future fields and `$t` binary tags).
 */

@Entity(tableName = "session_samples")
data class SessionSampleEntity(
    @PrimaryKey val id: String,
    val ts: Long? = null,
    val payloadJson: String,
)

@Entity(tableName = "workouts")
data class WorkoutEntity(
    @PrimaryKey val id: String,
    val updatedAt: Long? = null,
    val payloadJson: String,
)

@Entity(tableName = "activities")
data class ActivityEntity(
    @PrimaryKey val id: String,
    val name: String? = null,
    val createdAt: Long? = null,
    val sizeBytes: Long = 0L,
    val fitBlob: ByteArray? = null,
    val payloadJson: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ActivityEntity) return false
        return id == other.id &&
            name == other.name &&
            createdAt == other.createdAt &&
            sizeBytes == other.sizeBytes &&
            ((fitBlob == null && other.fitBlob == null) ||
                (fitBlob != null && other.fitBlob != null && fitBlob.contentEquals(other.fitBlob))) &&
            payloadJson == other.payloadJson
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + (name?.hashCode() ?: 0)
        result = 31 * result + (createdAt?.hashCode() ?: 0)
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + (fitBlob?.contentHashCode() ?: 0)
        result = 31 * result + payloadJson.hashCode()
        return result
    }
}

@Entity(tableName = "ride_summaries")
data class RideSummaryEntity(
    @PrimaryKey val id: String,
    val day: String? = null,
    val startMs: Long? = null,
    val sport: String? = null,
    val payloadJson: String,
)

@Entity(tableName = "plan_entries")
data class PlanEntryEntity(
    @PrimaryKey val id: String,
    val day: String? = null,
    val updatedAt: Long? = null,
    val deleted: Boolean = false,
    val payloadJson: String,
)

@Entity(tableName = "external_rides")
data class ExternalRideEntity(
    @PrimaryKey val id: String,
    val day: String? = null,
    val startMs: Long? = null,
    val source: String? = null,
    val payloadJson: String,
)

@Entity(tableName = "hidden_rides")
data class HiddenRideEntity(
    @PrimaryKey val id: String,
    val hiddenAt: Long? = null,
    val payloadJson: String,
)

@Entity(tableName = "wellness_days")
data class WellnessDayEntity(
    @PrimaryKey val id: String,
    val day: String? = null,
    val updatedAt: Long? = null,
    val payloadJson: String,
)

@Entity(tableName = "ride_ratings")
data class RideRatingEntity(
    @PrimaryKey val id: String,
    val payloadJson: String,
)

@Entity(tableName = "ride_intervals")
data class RideIntervalsEntity(
    @PrimaryKey val id: String,
    val payloadJson: String,
)

@Entity(tableName = "ignored_external_ids")
data class IgnoredExternalIdEntity(
    @PrimaryKey val id: String,
    val ignoredAt: Long? = null,
    val payloadJson: String,
)

@Entity(tableName = "shoes")
data class ShoeEntity(
    @PrimaryKey val id: String,
    val payloadJson: String,
)

@Entity(tableName = "bikes")
data class BikeEntity(
    @PrimaryKey val id: String,
    val payloadJson: String,
)

@Entity(tableName = "kv_store")
data class KvEntity(
    @PrimaryKey val key: String,
    val value: String,
    val updatedAt: Long = 0L,
)

@Entity(tableName = "sync_outbox")
data class SyncOutboxEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val payloadJson: String,
    val attempts: Int = 0,
    val nextAttemptAt: Long = 0L,
    val createdAt: Long = 0L,
)
