package fit.daft.connectors

import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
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

    /** False with the app closed, where the rider didn't allow reading in the background. */
    suspend fun canReadNow(): Boolean = true

    suspend fun read(fromDay: String, toDay: String): HealthReadings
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
            HealthAccess.NOT_ALLOWED -> if (!source.ask()) throw BrandError("Nothing was allowed. You can allow it in Health Connect, under App permissions.")
            HealthAccess.ALLOWED -> Unit
        }
        patch { put("on", true); put("lastError", JsonNull) }
    }

    fun disconnect() = vault.wipeCredentials(HealthReadings.SERVICE)

    /** How many days got health data. */
    suspend fun sync(rider: String, today: String): Int {
        try {
            if (source.access() != HealthAccess.ALLOWED) throw BrandError("DAFT.fit may no longer read Health Connect. Connect again.")
            val from = syncFrom(store, HealthReadings.SERVICE, today, backfilled = text("lastSyncAt") != null).health
            val z = zone()
            val days = source.read(from, today).days { localDay(it, z) }.filter { it.day in from..today }
            val saved = wellness.upsertBatch(rider = rider, source = HealthReadings.SERVICE, days = days, now = now()).size
            patch { put("lastSyncAt", now()); put("lastError", JsonNull) }
            return saved
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (status().connected) patch { put("lastError", e.message ?: "Sync failed.") }
            throw e
        }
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
    /** Per day, already without what two apps both counted. */
    val steps: Map<String, Double> = emptyMap(),
) {
    /** [app]: which app wrote it, as two apps can both write the same night. */
    data class Reading(val at: Long, val value: Double, val app: String = "")
    data class Night(val from: Long, val to: Long, val asleepSeconds: Double, val app: String = "")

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
        val all = nightOf.keys + hrvs.keys + rests.keys + weights.keys + vo2s.keys + oxygen.keys + breaths.keys + steps.keys
        return all.sorted().map { d ->
            val asleep = nightOf[d]?.asleepSeconds
            val rest = last(d, rests)
            WellnessDay(
                id = "", rider = "", day = d, source = SERVICE, updatedAt = 0L,
                hrv = average(d, hrvs), rhr = rest, restingHR = rest, sleepSeconds = asleep, sleep = asleep,
                weight = last(d, weights), vo2max = last(d, vo2s), spo2 = average(d, oxygen), respiration = average(d, breaths),
                steps = steps[d],
            )
        }
    }

    companion object {
        const val SERVICE: String = "healthconnect"
    }
}
