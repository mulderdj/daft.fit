package fit.daft.sync.phonelink

import fit.daft.sync.social.SignRequest
import fit.daft.sync.social.SignAsk
import fit.daft.protocol.BlobErrorCode
import fit.daft.protocol.BlobException
import fit.daft.protocol.DeviceGrant
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.DeviceWrite
import fit.daft.protocol.GateApplyResult
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.WantsFileResult
import fit.daft.protocol.WriteCode
import fit.daft.protocol.WriteGate
import fit.daft.storage.db.DaftStore
import fit.daft.training.fit.FileSummary
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.Gear
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Season
import fit.daft.training.history.Summary
import fit.daft.training.model.Bike
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.training.model.StoredRows
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** What a computer asked this phone to share, waiting for the rider. */
@Serializable
data class ShareRequest(
    val id: String,
    val device: String,
    val rideId: String,
    val audience: String, // "public" | "circle"
    val circle: String? = null,
    val withFile: Boolean = false,
    val at: Long,
)

/**
 * Where a paired computer's changes go on the phone, once they passed the gate. The phone's version is the version:
 *
 * - a change made on another version than the phone's is refused (conflict)
 * - what was deleted here stays deleted
 * - the same change twice gets the same answer and is stored once (receipts)
 * - a ride's numbers come from its file, not from the computer
 * - a planned workout that was ridden, or comes from intervals.icu, can't be changed by a computer; it can only be
 *   marked as ridden
 * - health data is taken value by value: manual, then Garmin, then intervals.icu; of two values from the same source
 *   the phone's stays unless the computer had seen it
 *
 * A ride's file arrives before its change and waits here, an hour at most.
 *
 * Ported from `src/daft-backend/phone-writes.js`.
 */
class PhoneWrites(
    private val store: DaftStore,
    private val records: RiderRecords,
    private val riderId: String,
    /** The phone told computers that this record is gone. */
    private val isDeleted: suspend (collection: String, id: String) -> Boolean = { _, _ -> false },
    private val onChange: suspend (collection: String, id: String) -> Unit = { _, _ -> },
    private val nowMs: () -> Long,
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    private val filesPerDay: Int = FILES_PER_DAY,
) : WriteGate {
    private class Waiting(val sha256: String, val bytes: ByteArray, val at: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private val turn = Mutex()
    private val waiting = HashMap<String, Waiting>()
    private val ok: GateApplyResult = GateApplyResult.Ok

    /** The grant is the host's business. */
    override fun grant(): DeviceGrant? = null

    private fun no(code: WriteCode, reason: String): GateApplyResult = GateApplyResult.Rejected(code, reason)
    private val gone get() = no(WriteCode.REVOKED, "access was taken away")

    private suspend fun list(key: String): JsonArray =
        store.kvGet(key)?.let { runCatching { json.parseToJsonElement(it) as? JsonArray }.getOrNull() } ?: JsonArray(emptyList())

    private suspend fun set(key: String, value: JsonElement) = store.kvPut(key, value.toString(), nowMs())

    private fun text(el: JsonElement?): String? = (el as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun textOk(el: JsonElement?, max: Int): Boolean = el == null || el is JsonNull || (text(el)?.length ?: Int.MAX_VALUE) <= max
    private fun number(el: JsonElement?): Double? = (el as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
    private fun isDay(s: String?): Boolean = s != null && DAY.matches(s) && runCatching { LocalDate.parse(s) }.isSuccess

    private suspend fun received(): List<String> = list(RECEIVED).mapNotNull(::text)

    private suspend fun rideState(ride: String): String = when {
        records.hasRide(ride) -> "here"
        ride in received() || isDeleted("rides", ride) -> "deleted"
        else -> "new"
    }

    private fun planProblem(id: String, d: JsonObject): String? {
        if (!isDay(text(d["day"]))) return "bad day"
        if (!textOk(d["name"], 300) || !textOk(d["rideId"], DeviceSync.SYNC_MAX_ID_LENGTH)) return "bad name or ride"
        if (!records.readable("plan", id, d)) return "bad planned workout"
        val kind = text(d["kind"])
        if (kind == "event" || d["event"] != null) {
            val event = runCatching { json.decodeFromJsonElement(GoalEventData.serializer(), d["event"]!!) }.getOrNull()
            val fine = kind == "event" && d["workout"] == null && event != null &&
                runCatching { Season.normalizeGoalEvent(event) == event }.getOrDefault(false)
            return if (fine) null else "bad goal event"
        }
        if (kind != null && kind != "workout") return "unknown kind"
        return if (isWorkout(d["workout"])) null else "bad workout"
    }

    private fun isWorkout(v: JsonElement?): Boolean = (v as? JsonObject)?.get("intervals") is JsonArray

    private suspend fun plan(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val origin = text(w.data?.get("origin")) ?: "auuki"
        val data = PhoneRecords.contentOf("plan", w.data)
        if (w.op == "put") {
            (if (origin == "auuki" || origin == "ai") planProblem(w.id, data) else "bad origin")?.let { return no(WriteCode.INVALID, it) }
        }
        return update(w, allowed, DaftStore.STORE_PLAN) { cur ->
            if (PhoneRecords.isDeleted(cur)) return@update Decision(if (w.op == "delete") ok else no(WriteCode.DELETED, "removed on the phone"))
            if (cur == null && w.op == "delete") return@update Decision(ok)
            if (cur == null && w.base != PhoneRecords.NONE) return@update Decision(no(WriteCode.DELETED, "removed on the phone"))
            val version = PhoneRecords.versionOf("plan", cur)
            if (w.op == "put" && version == PhoneRecords.versionOf("plan", data)) return@update Decision(ok)
            if (version != w.base) return@update Decision(no(WriteCode.CONFLICT, "changed on the phone"))
            val rideId = text(cur?.get("rideId"))
            if (cur != null && (rideId != null || text(cur["origin"]) == "intervals")) {
                fun rest(o: JsonObject) = PhoneRecords.stableJson(JsonObject(PhoneRecords.contentOf("plan", o) - "day" - "rideId"))
                val ridden = w.op == "put" && rideId == null && text(data["rideId"]) != null && rest(cur) == rest(data)
                if (!ridden) return@update Decision(no(WriteCode.CONFLICT, if (rideId != null) "already ridden" else "planned on intervals.icu"))
            }
            val updatedAt = JsonPrimitive(maxOf(nowMs(), ((cur?.get("updatedAt") as? JsonPrimitive)?.longOrNull ?: 0L) + 1))
            val marks = mapOf("id" to JsonPrimitive(w.id), "updatedAt" to updatedAt, "dirty" to JsonPrimitive(true))
            if (w.op == "delete") return@update Decision(write = JsonObject(cur!! + marks + ("deleted" to JsonPrimitive(true))))
            val kept = cur ?: JsonObject(mapOf("origin" to JsonPrimitive(origin)))
            val sameWorkout = PhoneRecords.stableJson(cur?.get("workout") ?: JsonNull) == PhoneRecords.stableJson(data["workout"] ?: JsonNull)
            val drop = PhoneRecords.FIELDS.getValue("plan") - "kind" + if (sameWorkout) emptyList() else listOf("zwo")
            Decision(write = JsonObject(kept - drop.toSet() + data + marks + ("deleted" to JsonPrimitive(false))))
        }
    }

    private suspend fun ratings(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val data = PhoneRecords.contentOf("ratings", w.data)
        val rpe = data["rpe"]
        val rpeOk = rpe == null || number(rpe).let { it != null && it in 1.0..10.0 && it % 1.0 == 0.0 }
        if (w.op != "put" || !rpeOk || !textOk(data["notes"], 10_000) || !aiNotesOk(data["aiNotes"]) ||
            !textOk(data["shoeId"], DeviceSync.SYNC_MAX_ID_LENGTH) || !textOk(data["bikeId"], DeviceSync.SYNC_MAX_ID_LENGTH)
        ) {
            return no(WriteCode.INVALID, "bad rating")
        }
        if (rideState(w.id) == "deleted") return no(WriteCode.DELETED, "the ride was removed on the phone")
        val version = PhoneRecords.versionOf("ratings", records.ratingOf(w.id))
        if (version == PhoneRecords.versionOf("ratings", data)) return ok
        if (version != w.base) return no(WriteCode.CONFLICT, "changed on the phone")
        if (!allowed()) return gone
        val whole = (rpe as? JsonPrimitive)?.let { p -> number(p)?.let { mapOf("rpe" to JsonPrimitive(it.toInt())) } }.orEmpty()
        records.put("ratings", w.id, JsonObject(data + whole))
        onChange("ratings", w.id)
        return ok
    }

    private fun aiNotesOk(v: JsonElement?): Boolean = v == null || (v is JsonArray && v.size <= AI_NOTES && v.all { n ->
        n is JsonObject && (text(n["id"])?.length ?: 99) <= 64 && number(n["at"]) != null && (text(n["text"])?.length ?: Int.MAX_VALUE) <= AI_NOTE_LENGTH
    })

    /** A shoe or bike added or changed on a computer; never deleted there (retired instead). */
    private suspend fun equipment(name: String, w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val data = PhoneRecords.contentOf(name, w.data)
        if (w.op != "put") return no(WriteCode.INVALID, "retired, not deleted")
        val row = JsonObject(data + ("id" to JsonPrimitive(w.id)))
        val problem = runCatching {
            if (name == "shoes") Gear.shoeProblem(json.decodeFromJsonElement(Shoe.serializer(), row))
            else Gear.bikeProblem(json.decodeFromJsonElement(Bike.serializer(), row))
        }.getOrElse { "can't be read" }
        if (problem != null) return no(WriteCode.INVALID, problem)
        val deleted = isDeleted(name, w.id)
        return update(w, allowed, if (name == "shoes") DaftStore.STORE_SHOES else DaftStore.STORE_BIKES) { cur ->
            versioned(w, name, cur, data, deleted)?.let { return@update Decision(it) }
            Decision(write = JsonObject(cur.orEmpty() - PhoneRecords.FIELDS.getValue(name).toSet() + data +
                mapOf("id" to JsonPrimitive(w.id), "updatedAt" to JsonPrimitive(nowMs()))))
        }
    }

    /** The answer to a change that needs no write, or null when [data] may replace [cur]. */
    private fun versioned(w: DeviceWrite, name: String, cur: JsonObject?, data: JsonObject, deleted: Boolean): GateApplyResult? {
        if (cur == null && (deleted || w.base != PhoneRecords.NONE)) return no(WriteCode.DELETED, "removed on the phone")
        val version = PhoneRecords.versionOf(name, cur)
        return when {
            version == PhoneRecords.versionOf(name, data) -> ok
            version != w.base -> no(WriteCode.CONFLICT, "changed on the phone")
            else -> null
        }
    }

    /** A computer's own library workouts. */
    private suspend fun workouts(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val data = PhoneRecords.contentOf("workouts", w.data)
        val meta = data["meta"] as? JsonObject
        if (w.op == "put" && (!isWorkout(data) || meta == null || !textOk(meta["name"], 300))) return no(WriteCode.INVALID, "bad workout")
        if (w.op == "delete") {
            val cur = store.get(DaftStore.STORE_WORKOUTS, w.id) ?: return ok
            if (text(cur["from"]) != w.device || PhoneRecords.versionOf("workouts", cur) != w.base) return no(WriteCode.CONFLICT, "the phone's own workout")
            if (!allowed()) return gone
            store.remove(DaftStore.STORE_WORKOUTS, w.id)
            onChange("workouts", w.id)
            return ok
        }
        val deleted = isDeleted("workouts", w.id)
        return update(w, allowed, DaftStore.STORE_WORKOUTS) { cur ->
            versioned(w, "workouts", cur, data, deleted)?.let { return@update Decision(it) }
            if (cur != null && text(cur["from"]) != w.device) return@update Decision(no(WriteCode.CONFLICT, "changed on the phone"))
            Decision(write = JsonObject(data + mapOf("id" to JsonPrimitive(w.id), "from" to JsonPrimitive(w.device))))
        }
    }

    private suspend fun rides(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val d = w.data ?: JsonObject(emptyMap())
        val sha = w.sha256
        if (w.op != "put" || sha == null) return no(WriteCode.INVALID, "a ride needs its file")
        fun positive(k: String, max: Double) = d[k] == null || d[k] is JsonNull || number(d[k]).let { it != null && it > 0 && it <= max }
        if (!textOk(d["name"], 300) || !textOk(d["workoutId"], DeviceSync.SYNC_MAX_ID_LENGTH) || !positive("ftp", 1000.0) || !positive("weight", 400.0)) {
            return no(WriteCode.INVALID, "bad ride")
        }
        val state = rideState(w.id)
        if (state != "new") {
            waiting.remove(w.id)
            return if (state == "here") ok else no(WriteCode.DELETED, "removed on the phone")
        }
        val file = waiting[w.id]?.takeIf { it.sha256 == sha } ?: return no(WriteCode.ERROR, "the file isn't here yet")
        val name = text(d["name"])?.takeIf { it.isNotEmpty() } ?: "Free ride"
        val summary = runCatching { summaryOf(w.id, name, text(d["workoutId"]), file.bytes, number(d["ftp"]), number(d["weight"])) }.getOrNull()
        if (summary == null || summary.start <= 0L || summary.start > nowMs() + 86_400_000L) {
            waiting.remove(w.id)
            return no(WriteCode.INVALID, "the file can't be read")
        }
        // both devices recorded it: the phone keeps its own
        if (store.getAll(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull(StoredRows::ride).none { Merge.sameRide(it, summary) }) {
            if (!allowed()) return gone
            store.put(
                DaftStore.STORE_ACTIVITY,
                buildJsonObject {
                    put("id", w.id)
                    put("name", name)
                    put("createdAt", summary.start)
                    put("size", file.bytes.size.toLong())
                },
                fitBlob = file.bytes,
            )
            store.put(DaftStore.STORE_RIDE_SUMMARIES, compact.encodeToJsonElement(RideSummary.serializer(), summary).jsonObject)
            set(RECEIVED, JsonArray((received() + w.id).map(::JsonPrimitive)))
            matchPlan(summary)
            onChange("rides", w.id)
        }
        waiting.remove(w.id)
        return ok
    }

    private fun summaryOf(id: String, name: String, workoutId: String?, bytes: ByteArray, ftp: Double?, weight: Double?): RideSummary? {
        val ride = FitRecords.readRide(bytes)
        if (ride.samples.isEmpty()) return null
        val s = Summary.rideSummary(
            samples = ride.samples,
            id = id,
            start = ride.start ?: return null,
            name = name,
            workoutId = workoutId,
            ftp = ftp ?: ride.ftp ?: 200.0,
            weight = weight ?: 75.0,
            distance = ride.distance,
            sport = ride.sport ?: "cycling",
            subSport = ride.subSport,
            timeZone = timeZone,
        )
        return FileSummary.read(s.copy(hasFit = true), bytes)
    }

    /** Like a ride recorded here: it counts for the day's planned workout. */
    private suspend fun matchPlan(summary: RideSummary) {
        val entries = store.getAll(DaftStore.STORE_PLAN).mapNotNull { runCatching { json.decodeFromJsonElement(PlanEntry.serializer(), it) }.getOrNull() }
        if (entries.any { it.rideId == summary.id }) return
        val match = Plan.matchRide(summary, entries) ?: return
        store.change(DaftStore.STORE_PLAN, match.id) { row ->
            row?.let {
                JsonObject(it + mapOf(
                    "rideId" to JsonPrimitive(summary.id),
                    "updatedAt" to JsonPrimitive(maxOf(nowMs(), match.updatedAt + 1)),
                    "dirty" to JsonPrimitive(true),
                ))
            }
        }
    }

    private suspend fun wellness(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val data = w.data ?: JsonObject(emptyMap())
        if (w.op != "put" || !isDay(w.id) || !PhoneRecords.isHealth(data)) return no(WriteCode.INVALID, "bad health data")
        val cur = records.get("wellness", w.id)
        val seen = PhoneRecords.versionOf("wellness", cur) == w.base
        val take = PhoneRecords.healthOver(cur, data, equal = seen)
        val asked = PhoneRecords.healthOver(cur, data, equal = true)
        // a value the rider typed on both devices
        val kept = (asked?.get("sources") as? JsonObject).orEmpty().any { (f, s) -> text(s) == "manual" && take?.containsKey(f) != true }
        if (take != null) {
            if (!allowed()) return gone
            records.put("wellness", w.id, take)
            onChange("wellness", w.id)
        }
        return if (kept) no(WriteCode.CONFLICT, "changed on the phone") else ok
    }

    /**
     * A computer asks the phone to share a ride. Nothing is shared here: the request waits until the rider says yes on
     * the phone. Asking again for the same ride and audience is answered without a copy.
     */
    private suspend fun shareRequest(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val d = w.data ?: JsonObject(emptyMap())
        val rideId = text(d["rideId"])
        val audience = text(d["audience"])
        val circle = text(d["circle"])
        val withFile = (d["withFile"] as? JsonPrimitive)?.takeIf { !it.isString }?.content
        val keys = setOf("audience", "rideId", "withFile") + if (audience == "circle") setOf("circle") else emptySet()
        val fine = w.op == "put" && ProtocolValidation.isHex32(w.id) && d.keys == keys && !rideId.isNullOrEmpty() &&
            rideId.length <= DeviceSync.SYNC_MAX_ID_LENGTH && (withFile == "true" || withFile == "false") &&
            (audience == "public" || (audience == "circle" && circle != null && ProtocolValidation.isHex32(circle)))
        if (!fine) return no(WriteCode.INVALID, "not a share request")
        if (rideState(rideId!!) != "here") return no(WriteCode.DELETED, "no such ride on the phone")
        if (!allowed()) return gone
        val entry = ShareRequest(w.id, w.device, rideId, audience!!, circle, withFile == "true", nowMs())
        val rest = shareList().filter { it.rideId != rideId || it.audience != audience || it.circle != circle }
        store.kvPut(SHARE_REQUESTS, json.encodeToString((rest + entry).takeLast(MAX_REQUESTS)), nowMs())
        onChange("share-requests", w.id)
        return ok
    }

    private suspend fun shareList(): List<ShareRequest> =
        store.kvGet(SHARE_REQUESTS)?.let { runCatching { json.decodeFromString<List<ShareRequest>>(it) }.getOrNull() }.orEmpty()

    /** What computers asked the phone to share, waiting for the rider. */
    suspend fun shareRequests(): List<ShareRequest> = turn.withLock { shareList() }

    /** Answered: shared or declined. */
    suspend fun dropShareRequest(id: String) = turn.withLock {
        store.kvPut(SHARE_REQUESTS, json.encodeToString(shareList().filter { it.id != id }), nowMs())
    }

    /**
     * A computer asks the phone to sign a challenge, an award or a witness mark. Nothing is signed here: the request
     * waits until the rider says yes on the phone.
     */
    private suspend fun signRequest(w: DeviceWrite, allowed: () -> Boolean): GateApplyResult {
        val entry = SignRequest(w.id, w.device, w.data ?: JsonObject(emptyMap()), nowMs())
        val ask = entry.ask
        if (w.op != "put" || !ProtocolValidation.isHex32(w.id) || ask == null) return no(WriteCode.INVALID, "not a sign request")
        if (ask is SignAsk.Claim && rideState(ask.rideId) != "here") return no(WriteCode.DELETED, "no such ride on the phone")
        if (!allowed()) return gone
        store.kvPut(SIGN_REQUESTS, json.encodeToString((signList().filter { it.ask?.key != ask.key } + entry).takeLast(MAX_REQUESTS)), nowMs())
        onChange("sign-requests", w.id)
        return ok
    }

    private suspend fun signList(): List<SignRequest> =
        store.kvGet(SIGN_REQUESTS)?.let { runCatching { json.decodeFromString<List<SignRequest>>(it) }.getOrNull() }.orEmpty()

    /** What computers asked the phone to sign, waiting for the rider. */
    suspend fun signRequests(): List<SignRequest> = turn.withLock { signList() }

    /** Answered: signed or declined. */
    suspend fun dropSignRequest(id: String) = turn.withLock {
        store.kvPut(SIGN_REQUESTS, json.encodeToString(signList().filter { it.id != id }), nowMs())
    }

    private class Decision(val answer: GateApplyResult? = null, val write: JsonObject? = null)

    /** One record of a store, checked and written in one go. */
    private suspend fun update(
        w: DeviceWrite,
        allowed: () -> Boolean,
        storeName: String,
        decide: (JsonObject?) -> Decision,
    ): GateApplyResult {
        var answer: GateApplyResult = no(WriteCode.ERROR, "the store isn't open")
        val wrote = store.change(storeName, w.id) { cur ->
            val r = decide(cur)
            when {
                r.write == null -> {
                    answer = r.answer!!
                    null
                }
                !allowed() -> {
                    answer = gone
                    null
                }
                else -> {
                    answer = ok
                    r.write
                }
            }
        }
        if (wrote) onChange(w.collection, w.id)
        return answer
    }

    override suspend fun apply(write: DeviceWrite, allowed: () -> Boolean): GateApplyResult = turn.withLock {
        val receipts = list(RECEIPTS)
        val before = receipts.firstOrNull { text((it as? JsonArray)?.getOrNull(0)) == write.eventId } as? JsonArray
        if (before != null) {
            val code = text(before.getOrNull(1)) ?: return@withLock ok
            return@withLock no(WriteCode.fromWire(code) ?: WriteCode.ERROR, "answered before")
        }
        val answer = when (write.collection) {
            "plan" -> plan(write, allowed)
            "ratings" -> ratings(write, allowed)
            "workouts" -> workouts(write, allowed)
            "rides" -> rides(write, allowed)
            "wellness" -> wellness(write, allowed)
            "shoes", "bikes" -> equipment(write.collection, write, allowed)
            "share-requests" -> shareRequest(write, allowed)
            "sign-requests" -> signRequest(write, allowed)
            else -> no(WriteCode.INVALID, "not supported")
        }
        val code = (answer as? GateApplyResult.Rejected)?.code
        // "not now" isn't an answer to keep
        if (code != WriteCode.ERROR && code != WriteCode.REVOKED) {
            val receipt = JsonArray(listOf(JsonPrimitive(write.eventId), JsonPrimitive(code?.wire)))
            set(RECEIPTS, JsonArray((receipts + receipt).takeLast(MAX_RECEIPTS)))
        }
        answer
    }

    override suspend fun wantsFile(ride: String, sha256: String, size: Long): WantsFileResult = turn.withLock {
        waiting.values.removeAll { nowMs() - it.at >= WAIT_MS }
        when (rideState(ride)) {
            "here" -> WantsFileResult.Have
            "deleted" -> WantsFileResult.Refuse(BlobErrorCode.NOT_FOUND)
            else -> when {
                waiting[ride]?.sha256 == sha256 -> WantsFileResult.Have
                filesToday() >= filesPerDay -> WantsFileResult.Refuse(BlobErrorCode.ERROR)
                else -> WantsFileResult.Send
            }
        }
    }

    private suspend fun filesToday(): Int {
        val (day, files) = store.kvGet(DAY_FILES)?.split(":")?.takeIf { it.size == 2 } ?: return 0
        return if (day.toLongOrNull() == nowMs() / 86_400_000L) files.toIntOrNull() ?: 0 else 0
    }

    override suspend fun storeFile(ride: String, sha256: String, bytes: ByteArray, allowed: () -> Boolean) = turn.withLock {
        if (!allowed()) throw BlobException(BlobErrorCode.RESTRICTED, "Access was taken away")
        waiting[ride] = Waiting(sha256, bytes.copyOf(), nowMs())
        store.kvPut(DAY_FILES, "${nowMs() / 86_400_000L}:${filesToday() + 1}", nowMs())
    }

    companion object {
        private const val RECEIPTS = "phone-writes:receipts"
        /** Ids of rides a computer sent: gone from the store means deleted here. */
        private const val RECEIVED = "phone-writes:received"
        private const val DAY_FILES = "phone-writes:day"
        private const val SIGN_REQUESTS = "phone-writes:sign-requests"
        private const val SHARE_REQUESTS = "phone-writes:share-requests"
        private const val MAX_RECEIPTS = 2000
        private const val MAX_REQUESTS = 50
        private const val WAIT_MS = 60L * 60L * 1000L
        const val FILES_PER_DAY: Int = 200
        private const val AI_NOTES = 20
        private const val AI_NOTE_LENGTH = 2000
        private val DAY = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val compact = Json { encodeDefaults = false }
    }
}
