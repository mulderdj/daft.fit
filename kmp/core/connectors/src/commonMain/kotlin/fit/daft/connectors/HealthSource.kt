package fit.daft.connectors

import fit.daft.domain.date.LocalDates
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Whether the phone's health store can be used. */
enum class HealthAccess { UNAVAILABLE, NEEDS_UPDATE, NOT_ALLOWED, ALLOWED }

/** The phone's own store of health data (Health Connect on Android), which other apps write to. Read only. */
interface HealthSource {
    suspend fun access(): HealthAccess

    /** Asks the rider which data the app may read; whether anything is allowed afterwards. */
    suspend fun ask(): Boolean

    /** The permissions the rider gave, by the names the store uses. */
    suspend fun allowed(): Set<String> = emptySet()

    /** False with the app closed, where the rider didn't allow reading in the background. */
    suspend fun canReadNow(): Boolean = true

    /** [bodyFromDay]: from when to read weight, body fat and VO2max, which come now and then. */
    suspend fun read(fromDay: String, toDay: String, bodyFromDay: String = fromDay): HealthReadings

    /** The workouts other apps recorded, where the rider allowed that. */
    suspend fun workouts(fromDay: String, toDay: String): List<HealthReadings.Workout> = emptyList()
}

/** The rider's choice to read the phone's health store, and the reading of it into their health days. */
class HealthConnector(
    val source: HealthSource,
    private val vault: ConnectorVault,
    private val store: DaftStore,
    private val wellness: WellnessStore,
    private val now: () -> Long,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val files = ActivityFiles(store)
    private fun meta() = vault.getMeta(HealthReadings.SERVICE)
    private fun text(key: String) = (meta()?.get(key) as? JsonPrimitive)?.contentOrNull
    private fun patch(build: JsonObjectBuilder.() -> Unit) = vault.updateMeta(HealthReadings.SERVICE, buildJsonObject(build))

    /** There is no key: being connected is the rider's switch, kept on this device. */
    fun status(): IntervalsStatus {
        val on = text("on") == "true"
        return IntervalsStatus(if (on) "active" else "disconnected", on, "", null, text("lastSyncAt")?.toLongOrNull(), text("lastError"))
    }

    suspend fun connect() {
        when (source.access()) {
            HealthAccess.UNAVAILABLE -> throw BrandError("Health Connect is not available on this phone.")
            HealthAccess.NEEDS_UPDATE -> throw BrandError("Install or update Health Connect from the Play Store first.")
            // also when something is allowed: connecting again is how a rider allows more
            HealthAccess.NOT_ALLOWED, HealthAccess.ALLOWED ->
                if (!source.ask()) throw BrandError("Nothing was allowed. You can allow it in Health Connect, under App permissions.")
        }
        // everything is read again: an app may share since today what it holds from long ago
        patch { put("on", true); put("lastError", JsonNull); put("allowed", JsonNull) }
    }

    fun disconnect() = vault.wipeCredentials(HealthReadings.SERVICE)

    suspend fun sync(rider: String, today: String): BrandSyncResult {
        try {
            if (source.access() != HealthAccess.ALLOWED) throw BrandError("DAFT.fit may no longer read Health Connect. Connect again.")
            val allowed = source.allowed()
            // with something newly allowed, its past isn't here yet
            val backfilled = text("lastSyncAt") != null && text("allowed")?.split(' ')?.containsAll(allowed) == true
            val from = syncFrom(store, HealthReadings.SERVICE, today, backfilled)
            // a scale can pass on its weigh-ins weeks later
            val bodyFrom = if (backfilled) minOf(from.health, LocalDates.addDays(today, -BODY_OVERLAP_DAYS)) else from.activities
            val z = zone()
            val days = source.read(from.health, today, bodyFrom).days { localDay(it, z) }.filter { it.day in bodyFrom..today }.mapNotNull { d ->
                // before from.health only these were read in full
                if (d.day >= from.health) d
                else WellnessDay(day = d.day, weight = d.weight, bodyFat = d.bodyFat, vo2max = d.vo2max)
                    .takeIf { d.weight != null || d.bodyFat != null || d.vo2max != null }
            }
            val saved = wellness.upsertBatch(rider = rider, source = HealthReadings.SERVICE, days = days, now = now()).size
            val workouts = saveWorkouts(from.activities, today, z)
            patch { put("lastSyncAt", now()); put("lastError", JsonNull); put("allowed", allowed.joinToString(" ")) }
            val weight = WeightRead(days.lastOrNull { it.weight != null }?.weight, bodyFrom, allowed.any { it.endsWith("READ_WEIGHT") })
            return BrandSyncResult(activities = workouts, healthDays = saved, weight = weight)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (status().connected) patch { put("lastError", e.message ?: "Sync failed.") }
            throw e
        }
    }

    /** Oldest first and a month at a time: when the store stops answering, the next sync goes on from there. */
    private suspend fun saveWorkouts(from: String, today: String, zone: TimeZone): Int {
        val ignored = files.ignoredIds()
        var saved = 0
        var start = from
        while (start <= today) {
            val end = minOf(LocalDates.addDays(start, WORKOUT_DAYS - 1), today)
            for (w in source.workouts(start, end).sortedBy { it.from }) {
                val row = w.summary(localDay(w.from, zone))
                if (row.id in ignored) continue
                val here = files.row(row.id)
                files.save(row.copy(notes = here?.notes, workoutId = here?.workoutId, rpe = here?.rpe, rating = here?.rating))
                saved += 1
            }
            start = LocalDates.addDays(end, 1)
        }
        return saved
    }

    private companion object {
        const val WORKOUT_DAYS = 30
        const val BODY_OVERLAP_DAYS = 30
    }
}

/** What the store holds, each value with its time, as it came. Times in ms. */
class HealthReadings(
    val nights: List<Night> = emptyList(),
    val hrv: List<Reading> = emptyList(),
    val restingHr: List<Reading> = emptyList(),
    val weight: List<Reading> = emptyList(),
    val vo2max: List<Reading> = emptyList(),
    val spo2: List<Reading> = emptyList(),
    val respiration: List<Reading> = emptyList(),
    val bodyFat: List<Reading> = emptyList(),
    /** Against the rider's own normal, in °C. */
    val skinTemp: List<Reading> = emptyList(),
) {
    /** [app]: which app wrote it, as two apps can both write the same night. */
    data class Reading(val at: Long, val value: Double, val app: String = "")
    data class Night(
        val from: Long,
        val to: Long,
        val asleepSeconds: Double,
        val app: String = "",
        val deep: Double? = null,
        val rem: Double? = null,
        val light: Double? = null,
    )

    /** One workout with its totals; [kind] is the sport as brands name it (`RUNNING_TREADMILL`). There is no file to get. */
    data class Workout(
        val id: String,
        val from: Long,
        val to: Long,
        val kind: String,
        val title: String? = null,
        val avgHr: Double? = null,
        val maxHr: Double? = null,
        val distance: Double? = null,
        val elevation: Double? = null,
        val avgPower: Double? = null,
    ) {
        fun summary(day: String): RideSummary = RideSummary(
            id = "$SERVICE-$id",
            day = day,
            start = from,
            name = title?.takeIf { it.isNotBlank() } ?: kind.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() },
            sport = BrandSports.sport(kind),
            subSport = BrandSports.subSport(kind),
            source = SERVICE,
            hasFit = false,
            fitStatus = "none",
            version = 1,
            duration = (to - from) / 1000.0,
            distance = distance?.takeIf { it > 0 },
            elevationGain = elevation?.takeIf { it > 0 },
            avgPower = avgPower?.takeIf { it > 0 },
            avgHr = avgHr,
            maxHr = maxHr,
        )
    }

    /** One row per day; a night counts for the day the rider woke up. */
    fun days(dayOf: (Long) -> String): List<WellnessDay> {
        val nightOf = nights.groupBy { dayOf(it.to) }.mapValues { (_, l) -> l.maxBy { it.asleepSeconds } }
        // The same measure of two apps isn't mixed: the app with the most of it that day counts.
        fun average(l: List<Reading>) = l.groupBy { it.app }.values.maxByOrNull { it.size }?.map { it.value }?.average()
        fun average(day: String, l: Map<String, List<Reading>>): Double? {
            val all = l[day].orEmpty()
            val night = nightOf[day]
            return average(all.filter { night != null && it.at in night.from..night.to }.ifEmpty { all })
        }
        fun byDay(l: List<Reading>) = l.groupBy { dayOf(it.at) }
        fun last(day: String, l: Map<String, List<Reading>>) = l[day]?.maxByOrNull { it.at }?.value
        val hrvs = byDay(hrv)
        val rests = byDay(restingHr)
        val weights = byDay(weight)
        val vo2s = byDay(vo2max)
        val oxygen = byDay(spo2)
        val breaths = byDay(respiration)
        val fats = byDay(bodyFat)
        val skins = byDay(skinTemp)
        val all = listOf(nightOf, hrvs, rests, weights, vo2s, oxygen, breaths, fats, skins).flatMap { it.keys }.toSet()
        return all.sorted().map { d ->
            val night = nightOf[d]
            val asleep = night?.asleepSeconds
            val rest = last(d, rests)
            WellnessDay(
                id = "", rider = "", day = d, source = SERVICE, updatedAt = 0L,
                hrv = average(d, hrvs), rhr = rest, restingHR = rest, sleepSeconds = asleep, sleep = asleep,
                weight = last(d, weights), vo2max = last(d, vo2s), spo2 = average(d, oxygen), respiration = average(d, breaths),
                sleepDeep = night?.deep, sleepRem = night?.rem, sleepLight = night?.light,
                bodyFat = last(d, fats), skinTempDelta = average(d, skins),
            )
        }
    }

    companion object {
        const val SERVICE: String = "healthconnect"
    }
}
