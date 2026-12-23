package fit.daft.sync.phonelink

import fit.daft.storage.db.DaftStore
import fit.daft.training.model.Bike
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.Shoe
import fit.daft.training.model.StoredRows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The rider's own records as paired devices exchange them, read from and written to this device's stores.
 *
 * One collection isn't one store here: a rider's notes, AI notes and effort are kept on the activity itself, and
 * the chosen bike or shoes beside it, while the web app keeps them all in its ratings. [ratingOf] joins them and
 * [putRating] takes them apart again.
 */
class RiderRecords(
    private val store: DaftStore,
    private val riderId: String,
    private val nowMs: () -> Long,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Every record of a collection, by id; null for one that was deleted here and is still remembered. */
    suspend fun all(collection: String): List<Pair<String, JsonObject?>> = when (collection) {
        "rides" -> rides().map { (id, r) -> id to rideData(r) }
        "workouts" -> rows(DaftStore.STORE_WORKOUTS).map { (id, r) -> id to clean(r) }
        "plan" -> rows(DaftStore.STORE_PLAN).map { (id, r) -> id to if (PhoneRecords.isDeleted(r)) null else clean(r) }
        "ratings" -> {
            val ratings = rows(DaftStore.STORE_RIDE_RATINGS).toMap()
            val rides = (rows(DaftStore.STORE_EXTERNAL_RIDES) + rows(DaftStore.STORE_RIDE_SUMMARIES)).toMap()
            (ratings.keys + rides.keys).mapNotNull { id ->
                rating(ratings[id], rides[id]).takeIf { it.isNotEmpty() || id in ratings }?.let { id to it }
            }
        }
        "shoes" -> rows(DaftStore.STORE_SHOES).map { (id, r) -> id to PhoneRecords.contentOf("shoes", r) }
        "bikes" -> rows(DaftStore.STORE_BIKES).map { (id, r) -> id to PhoneRecords.contentOf("bikes", r) }
        "wellness" -> store.getAll(DaftStore.STORE_WELLNESS).mapNotNull { r ->
            val day = text(r, "day")?.takeIf(DAY::matches) ?: return@mapNotNull null
            PhoneRecords.healthOf(r).takeIf { it.isNotEmpty() }?.let { day to it }
        }
        else -> emptyList()
    }

    /** A record's content now, or null when there is none (or it is marked deleted). */
    suspend fun get(collection: String, id: String): JsonObject? = when (collection) {
        "rides" -> rideRow(id)?.let(::rideData)
        "workouts" -> store.get(DaftStore.STORE_WORKOUTS, id)?.let(::clean)
        "plan" -> store.get(DaftStore.STORE_PLAN, id)?.takeIf { !PhoneRecords.isDeleted(it) }?.let(::clean)
        "ratings" -> ratingOf(id)
        "shoes" -> store.get(DaftStore.STORE_SHOES, id)?.let { PhoneRecords.contentOf("shoes", it) }
        "bikes" -> store.get(DaftStore.STORE_BIKES, id)?.let { PhoneRecords.contentOf("bikes", it) }
        "wellness" -> wellnessRow(id)?.let(PhoneRecords::healthOf)?.takeIf { it.isNotEmpty() }
        else -> null
    }

    /** Whether this app can read a record another device sent; one it can't is left out rather than breaking a screen. */
    fun readable(collection: String, id: String, data: JsonObject): Boolean {
        val row = JsonObject(data + ("id" to JsonPrimitive(id)))
        return when (collection) {
            "rides" -> StoredRows.ride(row)?.let { it.start > 0L && it.day.isNotEmpty() } == true
            "plan" -> runCatching { json.decodeFromJsonElement(PlanEntry.serializer(), row) }.isSuccess
            "shoes" -> runCatching { json.decodeFromJsonElement(Shoe.serializer(), row) }.isSuccess
            "bikes" -> runCatching { json.decodeFromJsonElement(Bike.serializer(), row) }.isSuccess
            "workouts" -> data["intervals"] is JsonArray || data["route"] != null || data["kind"] != null
            "wellness" -> DAY.matches(id) && PhoneRecords.isHealth(data)
            else -> true
        }
    }

    /** Takes a record as another device has it. */
    suspend fun put(collection: String, id: String, data: JsonObject) {
        when (collection) {
            "rides" -> putRide(id, data)
            "ratings" -> putRating(id, data)
            "wellness" -> store.put(DaftStore.STORE_WELLNESS, PhoneRecords.withHealth(wellnessRow(id), id, riderId, data, nowMs()))
            else -> store.put(STORES.getValue(collection), JsonObject(data + ("id" to JsonPrimitive(id))))
        }
    }

    suspend fun remove(collection: String, id: String) {
        when (collection) {
            "rides" -> {
                store.deleteOwnRideAtomically(id)
                store.remove(DaftStore.STORE_EXTERNAL_RIDES, id)
            }
            "ratings" -> putRating(id, JsonObject(emptyMap()))
            "wellness" -> wellnessRow(id)?.let { store.remove(DaftStore.STORE_WELLNESS, text(it, "id") ?: id) }
            else -> store.remove(STORES.getValue(collection), id)
        }
    }

    /** The rides a paired device gets: recorded or imported here, not what a service sent (each device asks those itself). */
    suspend fun rides(): List<Pair<String, JsonObject>> {
        val ignored = rows(DaftStore.STORE_IGNORED_EXTERNAL_IDS).map { it.first }.toSet()
        val imported = rows(DaftStore.STORE_EXTERNAL_RIDES).filter { (id, r) -> text(r, "source") == "fit" && id !in ignored }
        return (imported.toMap() + rows(DaftStore.STORE_RIDE_SUMMARIES).toMap()).toList().filter { !PhoneRecords.isDeleted(it.second) }
    }

    suspend fun hasRide(id: String): Boolean = rideRow(id) != null

    private suspend fun rideRow(id: String): JsonObject? =
        store.get(DaftStore.STORE_RIDE_SUMMARIES, id)
            ?: store.get(DaftStore.STORE_EXTERNAL_RIDES, id)?.takeIf { text(it, "source") == "fit" }

    private suspend fun putRide(id: String, data: JsonObject) {
        val old = store.get(DaftStore.STORE_RIDE_SUMMARIES, id)
        val mine = if (old != null) {
            old.filterKeys { it in RATING_KEYS }
        } else {
            // the rider's words on it may have come first
            store.get(DaftStore.STORE_RIDE_RATINGS, id)?.filterKeys { it in RATING_KEYS }.orEmpty()
        }
        store.put(DaftStore.STORE_RIDE_SUMMARIES, JsonObject(data.filterKeys { it !in RATING_KEYS } + mine.filterValues { it !is JsonNull } + ("id" to JsonPrimitive(id))))
    }

    /** What the rider noted on an activity: effort, notes, AI notes, bike and shoes. */
    suspend fun ratingOf(id: String): JsonObject = rating(
        store.get(DaftStore.STORE_RIDE_RATINGS, id),
        store.get(DaftStore.STORE_RIDE_SUMMARIES, id) ?: store.get(DaftStore.STORE_EXTERNAL_RIDES, id),
    )

    private fun rating(row: JsonObject?, ride: JsonObject?): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        ((row?.get("rpe") ?: ride?.get("rpe")) as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..10 }?.let { out["rpe"] = JsonPrimitive(it) }
        (text(ride, "notes") ?: text(row, "notes"))?.takeIf { it.isNotEmpty() }?.let { out["notes"] = JsonPrimitive(it) }
        val ai = (ride?.get("aiNotes") as? JsonArray)?.takeIf { it.isNotEmpty() } ?: (row?.get("aiNotes") as? JsonArray)
        if (!ai.isNullOrEmpty()) out["aiNotes"] = ai
        for (gear in listOf("shoeId", "bikeId")) {
            val v = if (row != null && gear in row) text(row, gear) else text(ride, gear)
            v?.takeIf { it.isNotEmpty() }?.let { out[gear] = JsonPrimitive(it) }
        }
        return JsonObject(out)
    }

    private suspend fun putRating(id: String, data: JsonObject) {
        val fields = PhoneRecords.FIELDS.getValue("ratings")
        store.change(DaftStore.STORE_RIDE_RATINGS, id) { row ->
            val next = LinkedHashMap<String, JsonElement>(row ?: emptyMap())
            next["id"] = JsonPrimitive(id)
            for (k in fields) data[k]?.let { next[k] = it } ?: next.remove(k)
            JsonObject(next)
        }
        for (name in listOf(DaftStore.STORE_RIDE_SUMMARIES, DaftStore.STORE_EXTERNAL_RIDES)) {
            store.change(name, id) { ride ->
                if (ride == null) return@change null
                val next = LinkedHashMap<String, JsonElement>(ride)
                for (k in listOf("rpe", "notes", "aiNotes")) data[k]?.let { next[k] = it } ?: next.remove(k)
                next.remove("bikeId")
                next.remove("shoeId")
                JsonObject(next).takeIf { it != ride }
            }
        }
    }

    private suspend fun wellnessRow(day: String): JsonObject? =
        store.getAll(DaftStore.STORE_WELLNESS).firstOrNull { text(it, "day") == day }

    private suspend fun rows(storeName: String): List<Pair<String, JsonObject>> =
        store.getAll(storeName).mapNotNull { r -> text(r, "id")?.takeIf { it.isNotBlank() }?.let { it to r } }

    private fun rideData(r: JsonObject): JsonObject = JsonObject(clean(r).filterKeys { it !in RATING_KEYS })

    companion object {
        private val DAY = Regex("""^\d{4}-\d{2}-\d{2}$""")

        /** Fields that only matter on this device. */
        private val LOCAL_ONLY = setOf("dirty", "from")

        /** On a ride's row here, but sent as its rating. */
        private val RATING_KEYS = setOf("notes", "aiNotes", "rpe", "rating", "bikeId", "shoeId")
        private val STORES = mapOf(
            "workouts" to DaftStore.STORE_WORKOUTS,
            "plan" to DaftStore.STORE_PLAN,
            "shoes" to DaftStore.STORE_SHOES,
            "bikes" to DaftStore.STORE_BIKES,
        )

        private fun text(o: JsonObject?, key: String): String? = (o?.get(key) as? JsonPrimitive)?.contentOrNull

        private fun clean(r: JsonObject): JsonObject = JsonObject(r.filterKeys { it !in LOCAL_ONLY })
    }
}
