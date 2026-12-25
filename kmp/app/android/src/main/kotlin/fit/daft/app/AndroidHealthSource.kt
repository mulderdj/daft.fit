package fit.daft.app

import android.app.ActivityManager
import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import fit.daft.connectors.HealthAccess
import fit.daft.connectors.HealthReadings
import fit.daft.connectors.HealthReadings.Night
import fit.daft.connectors.HealthReadings.Reading
import fit.daft.connectors.HealthSource
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.Period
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
        return (askPermissions(DATA + extra) + granted()).any { it in DATA }
    }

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

    override suspend fun read(fromDay: String, toDay: String): HealthReadings {
        val zone = ZoneId.systemDefault()
        val first = LocalDate.parse(fromDay)
        val end = LocalDate.parse(toDay).plusDays(1)
        val range = TimeRangeFilter.between(first.atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant())
        // the first day's night started the evening before
        val nights = TimeRangeFilter.between(first.minusDays(1).atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant())
        val ok = granted()
        fun Record.reading(at: Instant, value: Double) = Reading(at.toEpochMilli(), value, metadata.dataOrigin.packageName)
        return HealthReadings(
            nights = all(SleepSessionRecord::class, ok, nights).map { s ->
                val whole = Duration.between(s.startTime, s.endTime)
                val awake = s.stages.filter { it.stage in AWAKE }.fold(Duration.ZERO) { sum, x -> sum + Duration.between(x.startTime, x.endTime) }
                Night(s.startTime.toEpochMilli(), s.endTime.toEpochMilli(), (whole - awake).seconds.toDouble(), s.metadata.dataOrigin.packageName)
            },
            hrv = all(HeartRateVariabilityRmssdRecord::class, ok, range).map { it.reading(it.time, it.heartRateVariabilityMillis) },
            restingHr = all(RestingHeartRateRecord::class, ok, range).map { it.reading(it.time, it.beatsPerMinute.toDouble()) },
            weight = all(WeightRecord::class, ok, range).map { it.reading(it.time, it.weight.inKilograms) },
            vo2max = all(Vo2MaxRecord::class, ok, range).map { it.reading(it.time, it.vo2MillilitersPerMinuteKilogram) },
            spo2 = all(OxygenSaturationRecord::class, ok, range).map { it.reading(it.time, it.percentage.value) },
            respiration = all(RespiratoryRateRecord::class, ok, range).map { it.reading(it.time, it.rate) },
            steps = steps(ok, first, end),
        )
    }

    /** Health Connect's own daily totals, which count a phone and a watch only once. */
    private suspend fun steps(ok: Set<String>, first: LocalDate, end: LocalDate): Map<String, Double> {
        if (HealthPermission.getReadPermission(StepsRecord::class) !in ok) return emptyMap()
        val range = TimeRangeFilter.between(first.atStartOfDay(), end.atStartOfDay())
        return client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(setOf(StepsRecord.COUNT_TOTAL), range, Period.ofDays(1)))
            .mapNotNull { day -> day.result[StepsRecord.COUNT_TOTAL]?.let { day.startTime.toLocalDate().toString() to it.toDouble() } }
            .toMap()
    }

    private companion object {
        val DATA: Set<String> = setOf(
            SleepSessionRecord::class, HeartRateVariabilityRmssdRecord::class, RestingHeartRateRecord::class, WeightRecord::class,
            Vo2MaxRecord::class, OxygenSaturationRecord::class, RespiratoryRateRecord::class, StepsRecord::class,
        ).map { HealthPermission.getReadPermission(it) }.toSet()

        val AWAKE: Set<Int> = setOf(SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED)
    }
}
