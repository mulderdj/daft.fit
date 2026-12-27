package fit.daft.app

import android.app.ActivityManager
import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import fit.daft.connectors.HealthAccess
import fit.daft.connectors.HealthReadings
import fit.daft.connectors.HealthReadings.Night
import fit.daft.connectors.HealthReadings.Reading
import fit.daft.connectors.HealthReadings.Workout
import fit.daft.connectors.HealthSource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.reflect.KClass

/** Health Connect: what Withings, Polar Flow, Fitbit, Samsung Health and others share on this phone. Read only. */
class AndroidHealthSource(
    private val context: Context,
    private val askPermissions: suspend (Set<String>) -> Set<String>,
) : HealthSource {
    private val client by lazy { HealthConnectClient.getOrCreate(context) }

    private suspend fun granted(): Set<String> = client.permissionController.getGrantedPermissions()

    override suspend fun access(): HealthAccess = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> if (granted().any { it in DATA }) HealthAccess.ALLOWED else HealthAccess.NOT_ALLOWED
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthAccess.NEEDS_UPDATE
        else -> HealthAccess.UNAVAILABLE
    }

    private fun has(feature: Int) = client.features.getFeatureStatus(feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

    override suspend fun ask(): Boolean {
        val extra = setOfNotNull(
            HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY.takeIf { has(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) },
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND.takeIf { has(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) },
        )
        // a phone without skin temperature doesn't know that permission
        val data = if (has(HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE)) DATA else DATA - HealthPermission.getReadPermission(SkinTemperatureRecord::class)
        return (askPermissions(data + extra) + granted()).any { it in DATA }
    }

    override suspend fun allowed(): Set<String> = granted()

    override suspend fun canReadNow(): Boolean {
        val me = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        return me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND in granted()
    }

    /** Every record of one kind, or none where the rider didn't allow that kind. */
    private suspend fun <T : Record> all(type: KClass<T>, allowed: Set<String>, range: TimeRangeFilter): List<T> {
        if (HealthPermission.getReadPermission(type) !in allowed) return emptyList()
        val out = ArrayList<T>()
        var page: String? = null
        do {
            val got = client.readRecords(ReadRecordsRequest(type, range, pageToken = page))
            out += got.records
            page = got.pageToken?.takeIf { it.isNotEmpty() }
        } while (page != null)
        return out
    }

    override suspend fun read(fromDay: String, toDay: String, bodyFromDay: String): HealthReadings {
        val zone = ZoneId.systemDefault()
        val first = LocalDate.parse(fromDay)
        val end = LocalDate.parse(toDay).plusDays(1)
        val range = TimeRangeFilter.between(first.atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant())
        val body = TimeRangeFilter.between(LocalDate.parse(bodyFromDay).atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant())
        // the first day's night started the evening before
        val nights = TimeRangeFilter.between(first.minusDays(1).atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant())
        val ok = granted()
        fun Record.reading(at: Instant, value: Double) = Reading(at.toEpochMilli(), value, metadata.dataOrigin.packageName)
        return HealthReadings(
            nights = all(SleepSessionRecord::class, ok, nights).map { s ->
                val whole = Duration.between(s.startTime, s.endTime)
                fun spent(vararg stages: Int) = s.stages.filter { it.stage in stages }.fold(Duration.ZERO) { sum, x -> sum + Duration.between(x.startTime, x.endTime) }
                val awake = spent(SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)
                Night(
                    s.startTime.toEpochMilli(), s.endTime.toEpochMilli(), (whole - awake).seconds.toDouble(), s.metadata.dataOrigin.packageName,
                    deep = spent(SleepSessionRecord.STAGE_TYPE_DEEP).seconds.toDouble(),
                    rem = spent(SleepSessionRecord.STAGE_TYPE_REM).seconds.toDouble(),
                    light = spent(SleepSessionRecord.STAGE_TYPE_LIGHT).seconds.toDouble(),
                )
            },
            hrv = all(HeartRateVariabilityRmssdRecord::class, ok, range).map { it.reading(it.time, it.heartRateVariabilityMillis) },
            restingHr = all(RestingHeartRateRecord::class, ok, range).map { it.reading(it.time, it.beatsPerMinute.toDouble()) },
            weight = all(WeightRecord::class, ok, body).map { it.reading(it.time, it.weight.inKilograms) },
            vo2max = all(Vo2MaxRecord::class, ok, body).map { it.reading(it.time, it.vo2MillilitersPerMinuteKilogram) },
            spo2 = all(OxygenSaturationRecord::class, ok, range).map { it.reading(it.time, it.percentage.value) },
            respiration = all(RespiratoryRateRecord::class, ok, range).map { it.reading(it.time, it.rate) },
            bodyFat = all(BodyFatRecord::class, ok, body).map { it.reading(it.time, it.percentage.value) },
            skinTemp = all(SkinTemperatureRecord::class, ok, nights).filter { it.deltas.isNotEmpty() }
                .map { r -> r.reading(r.endTime, r.deltas.map { it.delta.inCelsius }.average()) },
        )
    }

    override suspend fun workouts(fromDay: String, toDay: String): List<Workout> {
        val zone = ZoneId.systemDefault()
        val ok = granted()
        val range = TimeRangeFilter.between(
            LocalDate.parse(fromDay).atStartOfDay(zone).toInstant(),
            LocalDate.parse(toDay).plusDays(1).atStartOfDay(zone).toInstant(),
        )
        val totals = TOTALS.filterValues { HealthPermission.getReadPermission(it) in ok }.keys
        return all(ExerciseSessionRecord::class, ok, range).mapNotNull { s ->
            val kind = KINDS[s.exerciseType] ?: return@mapNotNull null
            // a phone that notices every walk to the shop is no training
            if (kind == "WALKING" && s.metadata.recordingMethod == Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED) return@mapNotNull null
            val t = if (totals.isEmpty() || !s.endTime.isAfter(s.startTime)) null
            else client.aggregate(AggregateRequest(totals, TimeRangeFilter.between(s.startTime, s.endTime), setOf(s.metadata.dataOrigin)))
            Workout(
                id = s.metadata.id, from = s.startTime.toEpochMilli(), to = s.endTime.toEpochMilli(), kind = kind, title = s.title,
                avgHr = t?.get(HeartRateRecord.BPM_AVG)?.toDouble(), maxHr = t?.get(HeartRateRecord.BPM_MAX)?.toDouble(),
                distance = t?.get(DistanceRecord.DISTANCE_TOTAL)?.inMeters, elevation = t?.get(ElevationGainedRecord.ELEVATION_GAINED_TOTAL)?.inMeters,
                avgPower = t?.get(PowerRecord.POWER_AVG)?.inWatts,
            )
        }
    }

    private companion object {
        val DATA: Set<String> = setOf(
            SleepSessionRecord::class, HeartRateVariabilityRmssdRecord::class, RestingHeartRateRecord::class, WeightRecord::class,
            Vo2MaxRecord::class, OxygenSaturationRecord::class, RespiratoryRateRecord::class, BodyFatRecord::class,
            SkinTemperatureRecord::class, ExerciseSessionRecord::class, HeartRateRecord::class, DistanceRecord::class,
            ElevationGainedRecord::class, PowerRecord::class,
        ).map { HealthPermission.getReadPermission(it) }.toSet()

        val TOTALS: Map<AggregateMetric<*>, KClass<out Record>> = mapOf(
            HeartRateRecord.BPM_AVG to HeartRateRecord::class,
            HeartRateRecord.BPM_MAX to HeartRateRecord::class,
            DistanceRecord.DISTANCE_TOTAL to DistanceRecord::class,
            ElevationGainedRecord.ELEVATION_GAINED_TOTAL to ElevationGainedRecord::class,
            PowerRecord.POWER_AVG to PowerRecord::class,
        )

        /** What counts as training; the rest (stretching, breathing, golf) stays in Health Connect. */
        val KINDS: Map<Int, String> = mapOf(
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING to "BIKING",
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY to "BIKING_INDOOR",
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING to "RUNNING",
            ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL to "RUNNING_TREADMILL",
            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER to "SWIMMING",
            ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL to "SWIMMING",
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING to "WALKING",
            ExerciseSessionRecord.EXERCISE_TYPE_HIKING to "HIKING",
            ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING to "STRENGTH_TRAINING",
            ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING to "STRENGTH_TRAINING",
            ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS to "STRENGTH_TRAINING",
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING to "ROWING",
            ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE to "ROWING",
            ExerciseSessionRecord.EXERCISE_TYPE_PADDLING to "PADDLING",
            ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL to "ELLIPTICAL",
            ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING to "HIIT",
            ExerciseSessionRecord.EXERCISE_TYPE_SKIING to "SKIING",
            ExerciseSessionRecord.EXERCISE_TYPE_SKATING to "SKATING",
            ExerciseSessionRecord.EXERCISE_TYPE_ICE_SKATING to "SKATING",
            ExerciseSessionRecord.EXERCISE_TYPE_YOGA to "YOGA",
        )
    }
}
