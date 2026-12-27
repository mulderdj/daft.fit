package fit.daft.storage.db

import fit.daft.training.history.Gear
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.SmallActivities
import fit.daft.training.history.TrainingHistoryRepository
import fit.daft.training.model.Bike
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.training.model.StoredRows
import fit.daft.training.model.WellnessDay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Ids of small activities the rider chose to show, with a space between. */
private const val SHOWN_SMALL_KV_KEY = "feed:shownSmall"

/**
 * Adapts [DaftStore] to `:core:training`'s [TrainingHistoryRepository] contract.
 */
class RoomTrainingHistoryRepository(
    private val store: DaftStore,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
) : TrainingHistoryRepository {

    override suspend fun ownSummaries(): List<RideSummary> =
        store.read(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull(StoredRows::ride)

    /** Small ones come hidden ([SmallActivities]), except those the rider chose to show. */
    override suspend fun externalRides(): List<RideSummary> {
        val shown = shownSmallIds()
        return store.read(DaftStore.STORE_EXTERNAL_RIDES).mapNotNull(StoredRows::ride)
            .map { if (SmallActivities.isSmall(it) && it.id !in shown) it.copy(hidden = true) else it }
    }

    private suspend fun shownSmallIds(): Set<String> =
        store.kvGet(SHOWN_SMALL_KV_KEY)?.split(' ')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    override suspend fun ignoredExternalIds(): Set<String> =
        store.read(DaftStore.STORE_IGNORED_EXTERNAL_IDS)
            .mapNotNull { it["id"]?.jsonPrimitive?.contentOrNull }
            .toSet()

    override suspend fun hiddenRideIds(): Set<String> =
        store.read(DaftStore.STORE_HIDDEN_RIDES)
            .mapNotNull { it["id"]?.jsonPrimitive?.contentOrNull }
            .toSet()

    /** The rider's own ratings (1-10) by ride id. */
    suspend fun rideRatings(): Map<String, Int> =
        store.read(DaftStore.STORE_RIDE_RATINGS).mapNotNull { r ->
            val id = (r["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val value = ((r["rpe"] ?: r["rating"]) as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..10 } ?: return@mapNotNull null
            id to value
        }.toMap()

    /** The plan; an entry that can't be read is left out, so it never takes the whole plan with it. */
    override suspend fun planEntries(): List<PlanEntry> =
        store.read(DaftStore.STORE_PLAN).mapNotNull { runCatching { json.decodeFromJsonElement(PlanEntry.serializer(), it) }.getOrNull() }

    override suspend fun wellnessDays(riderId: String): List<WellnessDay> =
        store.read(DaftStore.STORE_WELLNESS).mapNotNull(StoredRows::wellness)

    override suspend fun bikes(): List<Bike> =
        store.read(DaftStore.STORE_BIKES).map { Gear.healed(json.decodeFromJsonElement(Bike.serializer(), it)) }

    override suspend fun shoes(): List<Shoe> =
        store.read(DaftStore.STORE_SHOES).map { Gear.healed(json.decodeFromJsonElement(Shoe.serializer(), it)) }

    /**
     * The bike ([BIKE]) or shoes ([SHOE]) the rider chose for an activity, by its id: gear id or `none`.
     * Earlier KMP versions kept the choice on the activity itself.
     */
    suspend fun chosenGear(kind: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (s in ownSummaries() + externalRides()) (if (kind == BIKE) s.bikeId else s.shoeId)?.let { out[s.id] = it }
        for (r in store.read(DaftStore.STORE_RIDE_RATINGS)) {
            val id = (r["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val chosen = r[kind] as? JsonPrimitive ?: continue
            chosen.contentOrNull?.takeIf { it.isNotEmpty() }?.let { out[id] = it } ?: out.remove(id)
        }
        return out
    }

    /** Changes fields of the rider's own notes on an activity, and leaves the others. */
    suspend fun putRating(id: String, fields: Map<String, JsonPrimitive>) {
        val old = store.get(DaftStore.STORE_RIDE_RATINGS, id) ?: JsonObject(emptyMap())
        store.put(DaftStore.STORE_RIDE_RATINGS, JsonObject(old + fields + ("id" to JsonPrimitive(id))))
    }

    override suspend fun saveSummary(summary: RideSummary) {
        store.put(DaftStore.STORE_RIDE_SUMMARIES, json.encodeToJsonElement(RideSummary.serializer(), summary).jsonObject)
    }

    override suspend fun saveExternalRide(summary: RideSummary) {
        store.put(DaftStore.STORE_EXTERNAL_RIDES, json.encodeToJsonElement(RideSummary.serializer(), summary).jsonObject)
    }

    override suspend fun ignoreExternalId(id: String) {
        store.put(DaftStore.STORE_IGNORED_EXTERNAL_IDS, buildJsonObject { put("id", id) })
    }

    override suspend fun setRideHidden(id: String, hidden: Boolean) {
        if (hidden) {
            store.put(DaftStore.STORE_HIDDEN_RIDES, buildJsonObject { put("id", id) })
        } else {
            store.remove(DaftStore.STORE_HIDDEN_RIDES, id)
        }
        val shown = shownSmallIds()
        val small = store.get(DaftStore.STORE_EXTERNAL_RIDES, id)?.let(StoredRows::ride)?.let(SmallActivities::isSmall) == true
        val now = if (small && !hidden) shown + id else shown - id
        if (now != shown) store.kvPut(SHOWN_SMALL_KV_KEY, now.joinToString(" "))
    }

    override suspend fun savePlanEntry(entry: PlanEntry) {
        store.put(DaftStore.STORE_PLAN, json.encodeToJsonElement(PlanEntry.serializer(), entry).jsonObject)
    }

    override suspend fun upsertWellnessDay(day: WellnessDay) {
        val encoded = json.encodeToJsonElement(WellnessDay.serializer(), day).jsonObject
        val withId = if ("id" in encoded) encoded else JsonObject(encoded + ("id" to buildJsonObject { put("v", day.day) }["v"]!!))
        store.put(DaftStore.STORE_WELLNESS, withId)
    }

    override suspend fun saveBike(bike: Bike) {
        store.put(DaftStore.STORE_BIKES, json.encodeToJsonElement(Bike.serializer(), bike).jsonObject)
    }

    override suspend fun saveShoe(shoe: Shoe) {
        store.put(DaftStore.STORE_SHOES, json.encodeToJsonElement(Shoe.serializer(), shoe).jsonObject)
    }

    companion object {
        /** Fields of a ride-ratings row that keep the chosen gear, and the value for "no bike" or "no shoe". */
        const val BIKE: String = "bikeId"
        const val SHOE: String = "shoeId"
        const val NO_GEAR: String = "none"
    }
}

/**
 * Durable key-value storage backed by Room's `kv_store` table.
 * Implements `:core:training`'s synchronous [KeyValueStore] contract as well as
 * suspend helpers for async callers.
 */
class RoomKeyValueStore(
    private val store: DaftStore,
    private val clockMs: () -> Long = { 0L },
) : KeyValueStore {
    override fun getString(key: String): String? = runBlocking { store.kvGet(key) }
    override fun putString(key: String, value: String) {
        runBlocking { store.kvPut(key, value, clockMs()) }
    }

    fun remove(key: String) {
        runBlocking { store.kvDelete(key) }
    }

    fun all(): Map<String, String> = runBlocking { store.kvAll() }

    suspend fun getSuspend(key: String): String? = store.kvGet(key)
    suspend fun putSuspend(key: String, value: String) = store.kvPut(key, value, clockMs())
    suspend fun removeSuspend(key: String) = store.kvDelete(key)
    suspend fun allSuspend(): Map<String, String> = store.kvAll()
}
