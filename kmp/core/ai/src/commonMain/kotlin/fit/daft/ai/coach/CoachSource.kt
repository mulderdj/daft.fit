package fit.daft.ai.coach

import fit.daft.storage.db.DaftStore
import fit.daft.training.model.AiNote
import fit.daft.training.model.Bike
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.ThresholdValues
import fit.daft.training.model.WellnessDay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

const val AI_NOTES_MAX: Int = 20
const val AI_NOTE_LENGTH: Int = 2000

data class CoachProfile(
    val ftp: Double = 250.0,
    val weight: Double = 75.0,
    val wprime: Double = 0.0,
)

/**
 * Abstract data source used by [CoachReadTools], [CoachWriteTools], and [CoachNoteTools].
 * Keeps `:core:ai` tools cleanly testable and decoupled from UI/platform state.
 */
interface CoachSource {
    fun today(): String
    fun nowMs(): Long
    suspend fun profile(): CoachProfile
    suspend fun thresholds(): ThresholdValues
    suspend fun summaries(): List<RideSummary>
    suspend fun planEntries(): List<PlanEntry>
    suspend fun wellnessDays(rider: String = "default"): List<WellnessDay>
    suspend fun library(): List<SimpleWorkout>
    suspend fun bikes(): List<Bike> = emptyList()
    suspend fun shoes(): List<Shoe> = emptyList()

    /**
     * Atomically replaces the active plan entries iff the stored plan revision
     * equals [expectedRevision]. Throws [CoachError] with code `"conflict"` on mismatch.
     */
    suspend fun changePlan(
        expectedRevision: Long? = null,
        transform: (List<PlanEntry>) -> List<PlanEntry>,
    ): Long

    suspend fun planRevision(): Long

    /**
     * Appends an [AiNote] to the ride summary identified by [rideId] without modifying
     * the rider's own `notes` field. Enforces [AI_NOTES_MAX] and [AI_NOTE_LENGTH].
     */
    suspend fun addNote(rideId: String, note: AiNote): RideSummary
}

/**
 * Production [CoachSource] backed by [DaftStore] (zero direct Room imports in `:core:ai`).
 * Plan changes execute inside a single SQLite `IMMEDIATE` transaction via
 * [DaftStore.replaceStoreIfKvEquals] with strict revision conflict checking.
 */
class RoomCoachSource(
    private val store: DaftStore,
    private val todayProvider: () -> String,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val profileProvider: suspend () -> CoachProfile = { CoachProfile() },
    private val thresholdsProvider: suspend () -> ThresholdValues = { ThresholdValues() },
    private val libraryProvider: suspend () -> List<SimpleWorkout> = { emptyList() },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
) : CoachSource {

    override fun today(): String = todayProvider()
    override fun nowMs(): Long = nowProvider()
    override suspend fun profile(): CoachProfile = profileProvider()
    override suspend fun thresholds(): ThresholdValues = thresholdsProvider()

    override suspend fun summaries(): List<RideSummary> {
        val own = store.read(DaftStore.STORE_RIDE_SUMMARIES)
            .map { json.decodeFromJsonElement(RideSummary.serializer(), it) }
        val ext = store.read(DaftStore.STORE_EXTERNAL_RIDES)
            .map { json.decodeFromJsonElement(RideSummary.serializer(), it) }
        return own + ext
    }

    override suspend fun planEntries(): List<PlanEntry> =
        store.read(DaftStore.STORE_PLAN)
            .map { json.decodeFromJsonElement(PlanEntry.serializer(), it) }

    override suspend fun wellnessDays(rider: String): List<WellnessDay> =
        store.read(DaftStore.STORE_WELLNESS)
            .map { json.decodeFromJsonElement(WellnessDay.serializer(), it) }
            .filter { it.rider == rider.ifBlank { "default" } }

    override suspend fun library(): List<SimpleWorkout> {
        val stored = store.read(DaftStore.STORE_WORKOUTS)
            .mapNotNull { runCatching { json.decodeFromJsonElement(SimpleWorkout.serializer(), it) }.getOrNull() }
        return (libraryProvider() + stored).distinctBy { it.id ?: it.meta.name }
    }

    override suspend fun bikes(): List<Bike> =
        store.read(DaftStore.STORE_BIKES)
            .map { json.decodeFromJsonElement(Bike.serializer(), it) }

    override suspend fun shoes(): List<Shoe> =
        store.read(DaftStore.STORE_SHOES)
            .map { json.decodeFromJsonElement(Shoe.serializer(), it) }

    override suspend fun planRevision(): Long =
        store.kvGet(PLAN_REVISION_KEY)?.toLongOrNull() ?: 0L

    override suspend fun changePlan(
        expectedRevision: Long?,
        transform: (List<PlanEntry>) -> List<PlanEntry>,
    ): Long {
        val newRev = store.replaceStoreIfKvEquals(
            storeName = DaftStore.STORE_PLAN,
            revisionKey = PLAN_REVISION_KEY,
            expectedRevision = expectedRevision,
            updatedAt = nowProvider(),
        ) { currentRows ->
            val current = currentRows.map { json.decodeFromJsonElement(PlanEntry.serializer(), it) }
            val next = transform(current)
            next.map { json.encodeToJsonElement(PlanEntry.serializer(), it).jsonObject }
        }
        return newRev ?: throw CoachError(
            "The plan changed while preparing this update (expected revision $expectedRevision). Reload the plan and try again.",
            code = "conflict",
        )
    }

    override suspend fun addNote(rideId: String, note: AiNote): RideSummary {
        val targetStore = when {
            store.get(DaftStore.STORE_RIDE_SUMMARIES, rideId) != null -> DaftStore.STORE_RIDE_SUMMARIES
            store.get(DaftStore.STORE_EXTERNAL_RIDES, rideId) != null -> DaftStore.STORE_EXTERNAL_RIDES
            else -> throw CoachError("No ride with id ${rideId.take(80)}. list_rides gives the ids.")
        }
        var updated: RideSummary? = null
        store.change(targetStore, rideId) { existingObj ->
            val obj = existingObj ?: throw CoachError("No ride with id ${rideId.take(80)}.")
            val cur = json.decodeFromJsonElement(RideSummary.serializer(), obj)
            val existingNotes = cur.aiNotes
            if (existingNotes.size >= AI_NOTES_MAX) {
                throw CoachError("This ride already has $AI_NOTES_MAX AI notes; remove one first.")
            }
            val next = cur.copy(aiNotes = existingNotes + note)
            updated = next
            json.encodeToJsonElement(RideSummary.serializer(), next).jsonObject
        }
        return requireNotNull(updated)
    }

    companion object {
        const val PLAN_REVISION_KEY: String = "daftfit:plan:revision"
    }
}
