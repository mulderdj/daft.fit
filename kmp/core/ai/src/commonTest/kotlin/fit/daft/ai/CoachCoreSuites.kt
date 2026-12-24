package fit.daft.ai

import fit.daft.ai.coach.AI_NOTES_MAX
import fit.daft.ai.coach.AI_NOTE_LENGTH
import fit.daft.ai.coach.CoachContract
import fit.daft.ai.coach.CoachError
import fit.daft.ai.coach.CoachNoteTools
import fit.daft.ai.coach.CoachProfile
import fit.daft.ai.coach.CoachReadTools
import fit.daft.ai.coach.CoachWriteTools
import fit.daft.ai.coach.RoomCoachSource
import fit.daft.storage.db.DaftDatabase
import fit.daft.storage.db.DaftStore
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.training.model.WellnessDay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

object CoachCoreSuites {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private fun sampleWorkout(id: String = "endurance-60", name: String = "Endurance 60"): SimpleWorkout =
        SimpleWorkout(
            id = id,
            meta = SimpleWorkoutMeta(name = name, category = "Endurance", description = "Steady aerobic spin"),
            intervals = listOf(
                SimpleWorkoutInterval(
                    duration = 3600.0,
                    steps = listOf(SimpleWorkoutStep(duration = 3600.0, power = 0.65)),
                ),
            ),
        )

    private fun seedStore(store: DaftStore) = run {
        // Done synchronously via suspend in caller
    }

    fun runContractAllowlistAndSecrets() {
        val rawAthlete = buildJsonObject {
            put("today", "2026-06-15")
            put("ftp_w", 280)
            put("secret_leak", "should_be_dropped")
            put(
                "readiness_today",
                buildJsonObject {
                    put("verdict", "ready")
                    put("reasons", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("HRV good")) })
                    put("based_on", "health data and training load")
                },
            )
        }
        val readOnly = CoachContract.allow(CoachContract.OUTPUT["get_athlete"], rawAthlete, listOf("read"))!!.jsonObject
        assertEquals("2026-06-15", readOnly["today"]?.jsonPrimitive?.contentOrNull)
        assertNull(readOnly["secret_leak"], "Unlisted field must be dropped")
        assertNull(readOnly["readiness_today"], "Health subtree must be stripped without health scope")

        val withHealth = CoachContract.allow(CoachContract.OUTPUT["get_athlete"], rawAthlete, listOf("read", "health"))!!.jsonObject
        assertNotNull(withHealth["readiness_today"], "Health subtree should be present with health scope")
        assertNull(withHealth["secret_leak"])

        // Secret detection
        val fakeNsec = "nsec1" + "q".repeat(58)
        val fakeDft = "dft_" + "A".repeat(43)
        assertFailsWith<CoachError> { CoachContract.assertNoSecrets(fakeNsec) }
        assertFailsWith<CoachError> { CoachContract.assertNoSecrets("Authorization: Bearer abcdefghijklmnopqrstuvwx") }
        assertFailsWith<CoachError> { CoachContract.assertNoSecrets("key is $fakeDft here") }
        assertFailsWith<CoachError> {
            CoachContract.assertNoSecrets(buildJsonObject { put("apiKey", "harmless") })
        }
        // Clean normal text passes
        CoachContract.assertNoSecrets("Great endurance ride, steady cadence at 90 rpm.")
    }

    fun runReadWriteAndNotesSuites(openDb: () -> DaftDatabase) = runTest {
        val db = openDb()
        val store = DaftStore(db)
        try {
            val ride = RideSummary(
                id = "ride-1",
                day = "2026-06-14",
                start = 1_750_000_000_000L,
                name = "Morning Ride",
                sport = "cycling",
                duration = 3600.0,
                tss = 60.0,
                avgPower = 200.0,
                np = 210.0,
                avgHr = 142.0,
                notes = "Rider's own note",
            )
            store.put(DaftStore.STORE_RIDE_SUMMARIES, json.encodeToJsonElement(RideSummary.serializer(), ride).jsonObject)

            val wellness = WellnessDay(
                id = "default::2026-06-15",
                rider = "default",
                day = "2026-06-15",
                hrv = 65.0,
                rhr = 50.0,
                sleepSeconds = 27_000.0,
                source = "garmin",
                fieldSources = mapOf("hrv" to "garmin", "rhr" to "garmin", "sleepSeconds" to "garmin"),
            )
            store.put(DaftStore.STORE_WELLNESS, json.encodeToJsonElement(WellnessDay.serializer(), wellness).jsonObject)

            val riddenEntry = PlanEntry(
                id = "plan-ridden",
                day = "2026-06-14",
                origin = "daftfit",
                workout = sampleWorkout("w-r", "Already Ridden"),
                rideId = "ride-1",
            )
            val icuEntry = PlanEntry(
                id = "plan-icu",
                day = "2026-06-18",
                origin = "intervals",
                workout = sampleWorkout("w-i", "From Intervals"),
            )
            store.put(DaftStore.STORE_PLAN, json.encodeToJsonElement(PlanEntry.serializer(), riddenEntry).jsonObject)
            store.put(DaftStore.STORE_PLAN, json.encodeToJsonElement(PlanEntry.serializer(), icuEntry).jsonObject)

            val source = RoomCoachSource(
                store = store,
                todayProvider = { "2026-06-15" },
                nowProvider = { 1_750_000_100_000L },
                profileProvider = { CoachProfile(ftp = 260.0, weight = 72.0) },
                libraryProvider = { listOf(sampleWorkout()) },
            )
            val readTools = CoachReadTools(source)
            val writeTools = CoachWriteTools(source, readTools)
            val noteTools = CoachNoteTools(source)

            // Read tools
            val athleteNoHealth = readTools.getAthlete(listOf("read"))
            assertNull(athleteNoHealth["readiness_today"])
            assertNotNull(athleteNoHealth["note"])
            val athleteHealth = readTools.getAthlete(listOf("read", "health"))
            assertNotNull(athleteHealth["readiness_today"])
            assertEquals(1, readTools.listRides(buildJsonObject {})["rides"]!!.jsonArray.size)
            assertEquals(1, readTools.getHealth(buildJsonObject {})["days"]!!.jsonArray.size)
            assertEquals(1, readTools.listWorkouts(buildJsonObject {})["workouts"]!!.jsonArray.size)

            // Protect ridden & intervals.icu entries from modification/removal
            assertFailsWith<CoachError> {
                writeTools.movePlanned(buildJsonObject { put("entry_id", "plan-ridden"); put("to", "2026-06-20") })
            }
            assertFailsWith<CoachError> {
                writeTools.removePlanned(buildJsonObject { put("entry_id", "plan-ridden") })
            }
            assertFailsWith<CoachError> {
                writeTools.movePlanned(buildJsonObject { put("entry_id", "plan-icu"); put("to", "2026-06-20") })
            }
            assertFailsWith<CoachError> {
                writeTools.removePlanned(buildJsonObject { put("entry_id", "plan-icu") })
            }

            // Revision conflict rejection + atomic rollback
            val initialRev = source.planRevision()
            val err = assertFailsWith<CoachError> {
                source.changePlan(expectedRevision = initialRev + 99) { emptyList() }
            }
            assertEquals("conflict", err.code)
            assertEquals(2, source.planEntries().size, "Plan must remain untouched on revision conflict")

            // Rollback on transform exception
            assertFailsWith<IllegalStateException> {
                source.changePlan(expectedRevision = initialRev) { throw IllegalStateException("boom") }
            }
            assertEquals(2, source.planEntries().size, "Plan must roll back on mid-transaction failure")
            assertEquals(initialRev, source.planRevision())

            // propose_plan & idempotent apply_plan
            val daysArg = buildJsonArray {
                add(
                    buildJsonObject {
                        put("day", "2026-06-17")
                        put("workout_id", "endurance-60")
                    },
                )
            }
            val proposal = writeTools.proposePlan(buildJsonObject { put("days", daysArg) })
            assertTrue(proposal["passed"]!!.jsonPrimitive.boolean)
            val handle = proposal["proposal_id"]!!.jsonPrimitive.content
            assertTrue(handle.startsWith("p1."))

            val applied1 = writeTools.applyPlan(buildJsonObject { put("proposal_id", handle); put("days", daysArg) })
            assertTrue(applied1["applied"]!!.jsonPrimitive.boolean)
            assertFalse(applied1["already"]!!.jsonPrimitive.boolean)

            val applied2 = writeTools.applyPlan(buildJsonObject { put("proposal_id", handle); put("days", daysArg) })
            assertTrue(applied2["applied"]!!.jsonPrimitive.boolean)
            assertTrue(applied2["already"]!!.jsonPrimitive.boolean)

            // apply_plan rejects conflicting intervals.icu day without overwriting
            val icuConflictDays = buildJsonArray {
                add(buildJsonObject { put("day", "2026-06-18"); put("workout_id", "endurance-60") })
            }
            val icuProp = writeTools.proposePlan(buildJsonObject { put("days", icuConflictDays) })
            if (icuProp["passed"]!!.jsonPrimitive.boolean) {
                val icuHandle = icuProp["proposal_id"]!!.jsonPrimitive.content
                assertFailsWith<CoachError> {
                    writeTools.applyPlan(buildJsonObject { put("proposal_id", icuHandle); put("days", icuConflictDays) })
                }
            }

            // AI ride notes: assertNoSecrets + rider note preserved
            val secretNote = "Don't leak nsec1" + "z".repeat(58)
            assertFailsWith<CoachError> {
                noteTools.addRideNote(buildJsonObject { put("ride_id", "ride-1"); put("text", secretNote) })
            }
            assertFailsWith<CoachError> {
                noteTools.addRideNote(buildJsonObject { put("ride_id", "ride-1"); put("text", "x".repeat(AI_NOTE_LENGTH + 1)) })
            }
            val noteRes = noteTools.addRideNote(
                buildJsonObject { put("ride_id", "ride-1"); put("text", "Good steady aerobic pacing.") },
            )
            assertTrue(noteRes["added"]!!.jsonPrimitive.boolean)
            val savedRide = source.summaries().first { it.id == "ride-1" }
            assertEquals("Rider's own note", savedRide.notes)
            assertEquals(1, savedRide.aiNotes.size)
            assertEquals("Good steady aerobic pacing.", savedRide.aiNotes.first().text)
        } finally {
            store.close()
        }
    }
}
