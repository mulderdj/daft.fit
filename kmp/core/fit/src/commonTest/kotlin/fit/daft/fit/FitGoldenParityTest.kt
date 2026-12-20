package fit.daft.fit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FitGoldenParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun assertFieldsMatch(expected: JsonObject, actual: Map<String, FitValue>, label: String) {
        assertEquals(expected.keys, actual.keys, "$label keys mismatch: exp=${expected.keys} act=${actual.keys}")
        for ((k, expVal) in expected) {
            val actVal = actual[k]!!
            val prim = expVal.jsonPrimitive
            when {
                prim.isString -> assertEquals(prim.content, actVal.asStringOrNull(), "$label.$k")
                prim.content.contains('.') || prim.content.contains('e') || prim.content.contains('E') -> {
                    val d = actVal.asDoubleOrNull()
                    assertNotNull(d, "$label.$k expected float, got $actVal")
                    assertTrue(abs(prim.double - d) <= 1e-9, "$label.$k exp=${prim.double} act=$d")
                }
                else -> {
                    val l = actVal.asLongOrNull()
                    assertNotNull(l, "$label.$k expected int, got $actVal")
                    assertEquals(prim.long, l, "$label.$k")
                }
            }
        }
    }

    @Test
    fun matchesGoldenFitFixtureAndByteForByteReencode() {
        val meta = json.parseToJsonElement(loadFitFixtureText("fit-roundtrip.json")).jsonObject
        val fixtureBytes = loadFitFixtureBytes(meta["binaryFile"]!!.jsonPrimitive.content)

        // FIT CRC-16 reference check ("123456789" -> 0xBB3D)
        assertEquals(0xBB3D, FitCrc.crc16("123456789".encodeToByteArray()))
        assertEquals(meta["byteLength"]!!.jsonPrimitive.int, fixtureBytes.size)
        assertTrue(FitCrc.isFit(fixtureBytes))
        assertEquals(meta["integrity"]!!.jsonPrimitive.boolean, FitCrc.checkIntegrity(fixtureBytes))
        assertEquals(meta["fullCrc16"]!!.jsonPrimitive.int, FitCrc.crc16(fixtureBytes))

        val decoded = FitCodec.decodeFit(fixtureBytes)
        val summary = meta["decodedSummary"]!!.jsonObject
        assertEquals(summary["messageCount"]!!.jsonPrimitive.int, decoded.size)
        assertEquals(
            summary["messageNames"]!!.jsonArray.map { it.jsonPrimitive.content },
            decoded.map { it.name }.distinct(),
        )

        val records = decoded.filter { it.name == "record" }
        val laps = decoded.filter { it.name == "lap" }
        val workouts = decoded.filter { it.name == "workout" }
        val steps = decoded.filter { it.name == "workout_step" }

        assertEquals(summary["recordCount"]!!.jsonPrimitive.int, records.size)
        assertEquals(summary["lapCount"]!!.jsonPrimitive.int, laps.size)
        assertEquals(summary["workoutCount"]!!.jsonPrimitive.int, workouts.size)

        val expSteps = summary["workoutSteps"]!!.jsonArray
        assertEquals(expSteps.size, steps.size)
        expSteps.forEachIndexed { idx, el ->
            assertFieldsMatch(el.jsonObject, steps[idx].fields, "workoutSteps[$idx]")
        }

        assertFieldsMatch(summary["firstRecord"]!!.jsonObject, records[0].fields, "firstRecord")
        assertFieldsMatch(summary["nullGapRecord"]!!.jsonObject, records[12].fields, "nullGapRecord")
        assertNull(records[12].fields["power"])
        assertNull(records[12].fields["heart_rate"])
        assertNull(records[12].fields["cadence"])

        // Re-encode the exact fixture activity in Kotlin and verify byte-for-byte parity
        val inp = meta["input"]!!.jsonObject
        val startMs = inp["startMs"]!!.jsonPrimitive.long
        val recInputs = (0 until 30).map { t ->
            FitActivityItem.Record(
                timestamp = startMs + t * 1000L,
                power = if (t == 12) null else (200 + t * 2).toDouble(),
                heartRate = if (t == 12) null else (140 + (t / 3)).toDouble(),
                cadence = if (t == 12) null else (88 + (t % 5)).toDouble(),
                speed = 8.5 + (t * 0.05),
                distance = t * 8.5,
                altitude = 120.0 + t * 0.2,
                positionLat = 48.8566 + t * 0.00005,
                positionLong = 2.3522 + t * 0.00005,
            )
        }
        val lapInputs = listOf(
            FitLapInput(startTime = startMs, timestamp = startMs + 14_000L),
            FitLapInput(startTime = startMs + 15_000L, timestamp = startMs + 29_000L),
        )
        val eventInputs = listOf(
            FitEventInput(timestamp = startMs, startTime = startMs, event = "timer", eventType = "start"),
            FitEventInput(timestamp = startMs + 29_000L, event = "timer", eventType = "stop_all"),
        )
        val workoutInput = FitWorkoutInput(
            name = "Slice0 Parity Test",
            intervals = listOf(
                FitWorkoutIntervalInput(
                    duration = 10.0,
                    steps = listOf(FitWorkoutStepInput(duration = 10.0, powerStart = 0.5, powerEnd = 0.8, ramp = true, name = "Warmup Ramp")),
                ),
                FitWorkoutIntervalInput(
                    duration = 10.0,
                    steps = listOf(FitWorkoutStepInput(duration = 10.0, power = 1.0, cadence = 90.0, name = "Steady FTP")),
                ),
                FitWorkoutIntervalInput(
                    duration = 10.0,
                    steps = listOf(FitWorkoutStepInput(duration = 10.0, powerStart = 0.8, powerEnd = 0.4, ramp = true, name = "Cooldown Ramp")),
                ),
            ),
        )

        val reencoded = LocalActivity.encode(
            FitActivityInput(
                records = recInputs,
                laps = lapInputs,
                events = eventInputs,
                ftp = 250.0,
                workout = workoutInput,
                workoutRan = true,
                sport = "cycling",
            ),
        )
        assertTrue(FitCrc.checkIntegrity(reencoded))
        assertEquals(fixtureBytes.size, reencoded.size, "Re-encoded byte length mismatch")
        assertTrue(fixtureBytes.contentEquals(reencoded), "Re-encoded FIT bytes differ from golden fit-roundtrip.fit")

        // Round-trip workout decode check (warmup rising, steady 250W, cooldown falling)
        val wkt = LocalActivity.decodeWorkout(FitCodec.decodeFit(reencoded))
        assertNotNull(wkt)
        assertEquals("Slice0 Parity Test", wkt.meta.name)
        assertEquals(3, wkt.intervals.size)
        assertEquals(125, wkt.intervals[0].steps.single().power)
        assertEquals(250, wkt.intervals[1].steps.single().power)
        assertEquals(200, wkt.intervals[2].steps.single().power)
    }
}
