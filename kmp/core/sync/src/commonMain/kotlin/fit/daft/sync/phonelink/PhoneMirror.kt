package fit.daft.sync.phonelink

import fit.daft.protocol.BlobSync
import fit.daft.protocol.WriteCode
import fit.daft.storage.db.DaftStore
import fit.daft.training.history.Merge
import fit.daft.training.model.StoredRows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A change made on this computer that the phone doesn't have yet. */
data class PendingChange(
    val collection: String,
    val id: String,
    val op: String,
    /** The phone's version it was made on. */
    val base: String,
    val data: JsonObject,
    /** This computer's version, noted once the phone has it. */
    val version: String,
)

/**
 * Keeps this computer's own stores and its copy of the phone (the replica) in step, so every screen shows the phone's
 * data and a change made here travels back.
 *
 * For each record it remembers the version both sides agreed on. Only the phone's changed: it is taken over. Only this
 * computer's changed: it is sent. Both changed: the phone wins, and the rider hears so. Records that came from the
 * phone are marked, so forgetting the phone removes those and nothing else.
 */
class PhoneMirror(
    private val store: DaftStore,
    private val records: RiderRecords,
    private val replica: PhoneReplicaStore,
    private val notice: suspend (collection: String, id: String, reason: String, data: JsonObject?) -> Unit,
    private val onProfile: suspend (JsonObject) -> Unit = {},
    private val nowMs: () -> Long,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Records whose change the phone refused: its version is taken, whatever happened here. */
    private val refused = HashSet<Pair<String, String>>()

    /** What was agreed: id to version, and whether the record came from the phone. */
    private class Agreed(val map: LinkedHashMap<String, String>) {
        fun version(id: String): String = map[id]?.drop(2) ?: PhoneRecords.NONE
        fun fromPhone(id: String): Boolean = map[id]?.startsWith("p:") == true
        fun set(id: String, version: String, fromPhone: Boolean = fromPhone(id)) {
            map[id] = (if (fromPhone) "p:" else "m:") + version
        }
    }

    private suspend fun agreed(collection: String): Agreed {
        val o = store.kvGet(BASE + collection)?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        return Agreed(o.orEmpty().mapNotNullTo(ArrayList()) { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap(LinkedHashMap()))
    }

    private suspend fun keep(collection: String, a: Agreed) {
        store.kvPut(BASE + collection, JsonObject(a.map.mapValues { JsonPrimitive(it.value) }).toString(), nowMs())
    }

    private fun version(collection: String, data: JsonObject?): String = PhoneRecords.versionOf(collection, data)

    /** Whether this ride was copied from the phone, not recorded or imported on this computer. */
    suspend fun isFromPhone(rideId: String): Boolean = agreed("rides").fromPhone(rideId)

    /** Takes over what changed on the phone. Returns whether anything changed here. */
    suspend fun take(phone: String): Boolean {
        var changed = takeRides(phone)
        for (c in TWO_WAY) changed = take(phone, c) || changed
        changed = takeHealth(phone) || changed
        takeProfile(phone)
        refused.clear()
        return changed
    }

    private suspend fun take(phone: String, c: String): Boolean {
        val base = agreed(c)
        val here = records.all(c).toMap()
        val there = replica.list(phone, c).associate { it.id to it.data }
        val gone = replica.deletedIds(phone, c).toSet()
        var changed = false
        for (id in there.keys + gone) {
            val theirs = there[id]
            val mine = here[id]
            val t = version(c, theirs)
            val m = version(c, mine)
            val b = base.version(id)
            if (t == m) {
                if (b != t) base.set(id, t)
                continue
            }
            // unchanged there: what differs was done here, and is sent
            if (t == b && (c to id) !in refused) continue
            if (theirs != null && !records.readable(c, id, theirs)) continue
            if (m != b && mine != null && (c to id) !in refused && !fromService(c, mine)) {
                notice(c, id, if (theirs == null) "deleted" else "conflict", mine)
            }
            if (theirs == null) records.remove(c, id) else records.put(c, id, theirs)
            // noted as it reads back, so taking it never looks like a change made here
            base.set(id, version(c, records.get(c, id)), fromPhone = base.fromPhone(id) || mine == null)
            changed = true
        }
        for ((collection, id) in refused) {
            if (collection == c && id !in there && id !in gone) here[id]?.let { base.set(id, version(c, it)) }
        }
        keep(c, base)
        return changed
    }

    /** A plan entry intervals.icu made: each device gets those itself, so two versions of it are no conflict. */
    private fun fromService(c: String, data: JsonObject): Boolean =
        c == "plan" && (data["origin"] as? JsonPrimitive)?.contentOrNull == "intervals"

    private suspend fun takeRides(phone: String): Boolean {
        val c = "rides"
        val base = agreed(c)
        val there = replica.list(phone, c)
        var changed = false
        val own = store.getAll(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull(StoredRows::ride).filter { !base.fromPhone(it.id) }
        for (r in there) {
            val t = version(c, r.data)
            if (t == base.version(r.id) || !records.readable(c, r.id, r.data)) continue
            val row = StoredRows.ride(JsonObject(r.data + ("id" to JsonPrimitive(r.id)))) ?: continue
            // recorded on both devices, or sent from here: this computer keeps its own
            if (own.any { it.id == r.id || Merge.sameRide(it, row) }) {
                base.set(r.id, t, fromPhone = false)
                continue
            }
            records.put(c, r.id, r.data)
            base.set(r.id, t, fromPhone = true)
            changed = true
        }
        for (id in replica.deletedIds(phone, c)) {
            if (base.fromPhone(id) && base.version(id) != PhoneRecords.NONE) {
                records.remove(c, id)
                base.set(id, PhoneRecords.NONE)
                changed = true
            }
        }
        keep(c, base)
        return changed
    }

    private suspend fun takeHealth(phone: String): Boolean {
        val c = "wellness"
        val base = agreed(c)
        val here = records.all(c).toMap()
        var changed = false
        for (r in replica.list(phone, c)) {
            if (!records.readable(c, r.id, r.data)) continue
            val mine = here[r.id]
            val touched = mine != null && r.id in base.map && version(c, mine) != base.version(r.id) && (c to r.id) !in refused
            val values = PhoneRecords.healthOver(mine, r.data, equal = !touched)
            if (values != null) {
                records.put(c, r.id, values)
                changed = true
            }
            // what the rider typed here since stays "changed here" until the phone has it
            if (!touched) base.set(r.id, version(c, records.get(c, r.id)), fromPhone = base.fromPhone(r.id) || mine == null)
        }
        keep(c, base)
        return changed
    }

    private suspend fun takeProfile(phone: String) {
        val theirs = replica.get(phone, "profile", "self")?.data ?: return
        val base = agreed("profile")
        val t = version("profile", theirs)
        if (t == base.version("self")) return
        onProfile(theirs)
        base.set("self", t, fromPhone = true)
        keep("profile", base)
    }

    /** What was changed here and the phone doesn't have, rides aside. Call it after [take]. */
    suspend fun pending(phone: String): List<PendingChange> {
        val out = ArrayList<PendingChange>()
        for (c in TWO_WAY) {
            val base = agreed(c)
            val here = records.all(c).toMap()
            for (id in here.keys + base.map.keys) {
                val mine = here[id]
                val m = version(c, mine)
                val b = base.version(id)
                if (m == b) continue
                if (mine == null && c in NEVER_DELETED) continue // comes back from the phone
                if (b == PhoneRecords.NONE && mine != null && fromService(c, mine)) continue
                if (c == "workouts" && mine != null && mine["intervals"] !is JsonArray) continue // a route
                val delete = mine == null && c != "ratings"
                out += PendingChange(c, id, if (delete) "delete" else "put", b, if (delete) JsonObject(emptyMap()) else content(c, mine), m)
            }
        }
        return out
    }

    private fun content(c: String, mine: JsonObject?): JsonObject {
        val data = PhoneRecords.contentOf(c, mine)
        val byCoach = c == "plan" && (mine?.get("origin") as? JsonPrimitive)?.contentOrNull == "ai"
        return if (byCoach) JsonObject(data + ("origin" to JsonPrimitive("ai"))) else data
    }

    /** Health values this computer has and the phone lacks, or has from a lesser source. Only with its permission. */
    suspend fun pendingHealth(phone: String): List<PendingChange> {
        val c = "wellness"
        val base = agreed(c)
        val there = replica.list(phone, c).associate { it.id to it.data }
        return records.all(c).mapNotNull { (day, mine) ->
            val theirs = there[day]
            val m = version(c, mine)
            val values = PhoneRecords.healthOver(theirs, mine, equal = theirs != null && m != base.version(day)) ?: return@mapNotNull null
            if (answeredHealth[day] == PhoneRecords.stableJson(values)) return@mapNotNull null
            PendingChange(c, day, "put", version(c, PhoneRecords.healthOf(theirs)), JsonObject(values), m)
        }
    }

    /** Health values the phone answered already in this run, by day. */
    private val answeredHealth = HashMap<String, String>()

    /** Rides recorded or imported here that the phone doesn't have, oldest first, with their file. */
    suspend fun pendingRides(phone: String): List<String> {
        val base = agreed("rides")
        val gone = replica.deletedIds(phone, "rides").toSet()
        val there = replica.list(phone, "rides").mapNotNull { StoredRows.ride(JsonObject(it.data + ("id" to JsonPrimitive(it.id)))) }
        return store.getAll(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull(StoredRows::ride)
            .filter { r -> r.id !in base.map && r.id !in gone && there.none { it.id == r.id || Merge.sameRide(it, r) } }
            .sortedBy { it.start }
            .map { it.id }
    }

    /** The phone's answer to a change. Null: it took it. */
    suspend fun answered(change: PendingChange, code: WriteCode?) {
        when (code) {
            null, WriteCode.CONFLICT, WriteCode.DELETED, WriteCode.INVALID -> Unit
            else -> return // asked again another time
        }
        if (change.collection == "wellness") answeredHealth[change.id] = PhoneRecords.stableJson(change.data)
        val base = agreed(change.collection)
        if (code == null) {
            base.set(change.id, change.version)
        } else {
            notice(change.collection, change.id, code.wire, change.data)
            refused += change.collection to change.id
            if (code == WriteCode.INVALID) base.set(change.id, change.version) // stays here as it is, and isn't sent again
        }
        keep(change.collection, base)
    }

    /** The phone has this ride now, or never wants it. */
    suspend fun rideAnswered(id: String, code: WriteCode?) {
        if (code != null && code != WriteCode.DELETED && code != WriteCode.INVALID) return
        val base = agreed("rides")
        base.set(id, "sent", fromPhone = false)
        keep("rides", base)
        if (code != null) notice("rides", id, code.wire, records.get("rides", id))
    }

    /** What a ride sent to the phone says beside its file; its numbers are worked out there. */
    suspend fun rideNote(id: String): JsonObject {
        val r = store.get(DaftStore.STORE_RIDE_SUMMARIES, id)
        return buildJsonObject {
            for (k in listOf("name", "workoutId", "ftp", "weight")) (r?.get(k) as? JsonPrimitive)?.takeIf { it.contentOrNull != null }?.let { put(k, it) }
        }
    }

    suspend fun hasFile(id: String): Boolean = store.getActivityFitBlob(id)?.isNotEmpty() == true

    suspend fun file(id: String): Pair<ByteArray, String>? =
        store.getActivityFitBlob(id)?.takeIf { it.isNotEmpty() }?.let { it to BlobSync.sha256Hex(it) }

    /** A ride's file that came from the phone. */
    suspend fun keepFile(phone: String, file: StoredRideFile) {
        val r = replica.get(phone, "rides", file.ride)?.data
        store.put(
            DaftStore.STORE_ACTIVITY,
            buildJsonObject {
                put("id", file.ride)
                r?.get("name")?.let { put("name", it) }
                r?.get("start")?.let { put("createdAt", it) }
                put("size", file.size)
            },
            fitBlob = file.bytes,
        )
        store.get(DaftStore.STORE_RIDE_SUMMARIES, file.ride)?.let {
            store.put(DaftStore.STORE_RIDE_SUMMARIES, JsonObject(it + ("hasFit" to JsonPrimitive(true))))
        }
        replica.dropRideFile(phone, file.ride)
    }

    /** Removes everything that came from the phone; what the rider made here stays. */
    suspend fun forget() {
        for (c in listOf("rides", "wellness") + TWO_WAY) {
            val base = agreed(c)
            for (id in base.map.keys.toList()) if (base.fromPhone(id)) records.remove(c, id)
            store.kvDelete(BASE + c)
        }
        store.kvDelete(BASE + "profile")
        refused.clear()
        answeredHealth.clear()
    }

    companion object {
        private const val BASE = "phone-link:agreed:"

        /** Collections both sides can change, in the order they are sent. */
        val TWO_WAY: List<String> = listOf("shoes", "bikes", "workouts", "plan", "ratings")
        private val NEVER_DELETED = setOf("shoes", "bikes")
    }
}
