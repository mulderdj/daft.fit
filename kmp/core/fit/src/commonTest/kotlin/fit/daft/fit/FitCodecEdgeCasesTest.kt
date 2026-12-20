package fit.daft.fit

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FitCodecEdgeCasesTest {
    private val t0: Long = FitProfile.FIT_EPOCH_MS + 1_164_621_600_000L // 2026-11-27T10:00:00Z
    private val ts0: Long = (t0 - FitProfile.FIT_EPOCH_MS) / 1000L

    private fun le16(v: Int): List<Byte> = listOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())
    private fun le32(v: Long): List<Byte> = listOf(
        (v and 0xFFL).toByte(),
        ((v ushr 8) and 0xFFL).toByte(),
        ((v ushr 16) and 0xFFL).toByte(),
        ((v ushr 24) and 0xFFL).toByte(),
    )
    private fun be32(v: Long): List<Byte> = le32(v).reversed()
    private fun cstr(s: String): List<Byte> = s.encodeToByteArray().toList() + 0.toByte()

    private fun fileOf(body: List<Byte>, dataSize: Int = body.size, includeCrc: Boolean = true, headerSize: Int = 14): ByteArray {
        val b = ByteArray(headerSize + body.size + 2)
        b[0] = headerSize.toByte()
        b[1] = 0x20
        FitBinary.writeUInt16LE(b, 2, 2100)
        FitBinary.writeUInt32LE(b, 4, dataSize.toLong())
        b[8] = 0x2E; b[9] = 0x46; b[10] = 0x49; b[11] = 0x54
        if (headerSize == 14) FitBinary.writeUInt16LE(b, 12, FitCrc.crc16(b, 0, 12))
        body.forEachIndexed { idx, v -> b[headerSize + idx] = v }
        if (includeCrc) FitBinary.writeUInt16LE(b, headerSize + body.size, FitCrc.crc16(b, 0, headerSize + body.size))
        return b
    }

    @Test
    fun corruptCrcLegacyHeaderAndTruncatedFilesHandledCleanly() {
        val body = buildList<Byte> {
            addAll(listOf(0x40, 0, 0, 20, 0, 2, 253.toByte(), 4, 0x86.toByte(), 7, 2, 0x84.toByte()))
            for (i in 0 until 3) {
                add(0x00)
                addAll(le32(ts0 + i))
                addAll(le16(200 + i))
            }
        }

        // Valid 14-byte file passes, then corrupt header CRC and file CRC fail
        val valid = fileOf(body)
        assertTrue(FitCrc.checkIntegrity(valid))
        val badHeader = valid.copyOf().also { it[12] = (it[12].toInt() xor 0xFF).toByte() }
        assertFalse(FitCrc.checkIntegrity(badHeader))
        val badFile = valid.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertFalse(FitCrc.checkIntegrity(badFile))

        // 12-byte legacy FIT header passes isFit, checkIntegrity, and readFit
        val legacy = fileOf(body, headerSize = 12)
        assertTrue(FitCrc.isFit(legacy))
        assertTrue(FitCrc.checkIntegrity(legacy))
        assertEquals(listOf(200L, 201L, 202L), FitCodec.readFit(legacy).map { it.fields.longOrNull("power") })

        // Unfinished file (dataSize = 0) returns all written records
        val unfinished = fileOf(body, dataSize = 0, includeCrc = false)
        assertFalse(FitCrc.checkIntegrity(unfinished))
        assertEquals(listOf(200L, 201L, 202L), FitCodec.readFit(unfinished).map { it.fields.longOrNull("power") })

        // Truncated file returns records prior to truncation without throwing
        val cut = valid.copyOfRange(0, 14 + body.size - 3)
        assertFalse(FitCrc.checkIntegrity(cut))
        assertEquals(listOf(200L, 201L), FitCodec.readFit(cut).map { it.fields.longOrNull("power") })

        // Empty / invalid inputs return empty list safely
        assertTrue(FitCodec.decodeFit(null).isEmpty())
        assertTrue(FitCodec.decodeFit(ByteArray(0)).isEmpty())
        assertTrue(FitCodec.decodeFit(ByteArray(24)).isEmpty())
    }

    @Test
    fun workoutRanFalseOmitsWorkoutMessagesAndMultiMinuteRampsRoundTrip() {
        val workout = FitWorkoutInput(
            name = "Croissant",
            intervals = listOf(
                FitWorkoutIntervalInput(
                    duration = 300.0,
                    steps = (0 until 30).map { i ->
                        FitWorkoutStepInput(duration = 10.0, power = 0.45 + (0.20 * i / 29.0))
                    },
                ),
                FitWorkoutIntervalInput(
                    duration = 180.0,
                    steps = listOf(FitWorkoutStepInput(duration = 180.0, power = 1.05, cadence = 92.0, name = "Work")),
                ),
                FitWorkoutIntervalInput(
                    duration = 300.0,
                    steps = (0 until 30).map { i ->
                        FitWorkoutStepInput(duration = 10.0, power = 0.65 - (0.23 * i / 29.0))
                    },
                ),
            ),
        )
        val records = listOf(
            FitActivityItem.Record(timestamp = t0, power = 150.0, heartRate = 130.0, cadence = 85.0),
            FitActivityItem.Record(timestamp = t0 + 1000L, power = 160.0, heartRate = 132.0, cadence = 86.0),
        )

        // workoutRan = false omits workout & workout_step messages
        val withoutWorkout = LocalActivity.encode(
            FitActivityInput(records = records, ftp = 200.0, workout = workout, workoutRan = false),
        )
        val decodedWithout = FitCodec.decodeFit(withoutWorkout)
        assertTrue(decodedWithout.none { it.name == "workout" || it.name == "workout_step" })
        assertNull(LocalActivity.decodeWorkout(decodedWithout))

        // workoutRan = true collapses ramps into single workout_step each, decodes back to 30x10s slices
        val withWorkout = LocalActivity.encode(
            FitActivityInput(records = records, ftp = 200.0, workout = workout, workoutRan = true),
        )
        assertTrue(FitCrc.checkIntegrity(withWorkout))
        val decodedWith = FitCodec.decodeFit(withWorkout)
        val stepMsgs = decodedWith.filter { it.name == "workout_step" }
        assertEquals(3, stepMsgs.size)
        assertEquals("warmup", stepMsgs[0].fields.stringOrNull("intensity"))
        assertEquals(1090L, stepMsgs[0].fields.longOrNull("custom_target_value_low"))
        assertEquals(1130L, stepMsgs[0].fields.longOrNull("custom_target_value_high"))
        assertEquals("active", stepMsgs[1].fields.stringOrNull("intensity"))
        assertEquals(1210L, stepMsgs[1].fields.longOrNull("custom_target_value_low"))
        assertEquals("cooldown", stepMsgs[2].fields.stringOrNull("intensity"))
        assertEquals(1084L, stepMsgs[2].fields.longOrNull("custom_target_value_low"))
        assertEquals(1130L, stepMsgs[2].fields.longOrNull("custom_target_value_high"))

        val rt = LocalActivity.decodeWorkout(decodedWith)
        assertNotNull(rt)
        assertEquals(listOf(300, 180, 300), rt.intervals.map { it.duration })
        assertEquals(30, rt.intervals[0].steps.size)
        assertEquals(90, rt.intervals[0].steps.first().power)
        assertEquals(130, rt.intervals[0].steps.last().power)
        assertEquals(30, rt.intervals[2].steps.size)
        assertEquals(130, rt.intervals[2].steps.first().power)
        assertEquals(84, rt.intervals[2].steps.last().power)
    }

    @Test
    fun sentinelsNullsAndCoastingZerosHandledProperly() {
        val body = buildList<Byte> {
            addAll(
                listOf(
                    0x40, 0, 0, 20, 0, 7,
                    253.toByte(), 4, 0x86.toByte(),
                    0, 4, 0x85.toByte(),
                    1, 4, 0x85.toByte(),
                    3, 1, 0x02,
                    4, 1, 0x02,
                    7, 2, 0x84.toByte(),
                    5, 4, 0x86.toByte(),
                ),
            )
            // Record 0: all invalid sentinels except timestamp
            add(0x00)
            addAll(le32(ts0))
            addAll(le32(0x7FFF_FFFFL))
            addAll(le32(0x7FFF_FFFFL))
            add(0xFF.toByte()); add(0xFF.toByte())
            addAll(le16(0xFFFF))
            addAll(le32(0xFFFF_FFFFL))
            // Record 1: genuine zeros for cadence/power/distance
            add(0x00)
            addAll(le32(ts0 + 1))
            addAll(le32(0x7FFF_FFFFL))
            addAll(le32(0x7FFF_FFFFL))
            add(0xFF.toByte()); add(0)
            addAll(le16(0))
            addAll(le32(0))
        }
        val recs = FitCodec.readFit(fileOf(body))
        assertEquals(setOf("timestamp"), recs[0].fields.keys)
        assertEquals(0L, recs[1].fields.longOrNull("cadence"))
        assertEquals(0L, recs[1].fields.longOrNull("power"))
        assertEquals(0.0, recs[1].fields.doubleOrNull("distance"))
        assertNull(recs[1].fields["heart_rate"])
        assertNull(recs[1].fields["position_lat"])

        // Writer drops invalid sentinels & out-of-range values
        val w = FitWriter()
        w.onMesg(FitMesgNum.RECORD, mapOf("timestamp" to t0, "heartRate" to 255, "cadence" to 300, "power" to 0xFFFF, "temperature" to 127))
        w.onMesg(FitMesgNum.RECORD, mapOf("timestamp" to t0 + 1000L, "heartRate" to 0, "cadence" to 0, "power" to 0, "temperature" to -5))
        val wRecs = FitCodec.readFit(w.close())
        assertEquals(setOf("timestamp"), wRecs[0].fields.keys)
        assertEquals(-5L, wRecs[1].fields.longOrNull("temperature"))
        assertEquals(0L, wRecs[1].fields.longOrNull("power"))

        // HRV array keeps 0xFFFF slots as null elements
        val hrvBytes = LocalActivity.encode(
            FitActivityInput(
                records = listOf(
                    FitActivityItem.Record(timestamp = t0, power = 180.0),
                    FitActivityItem.Hrv(listOf(0.882, 0.906, 0xFFFF.toDouble(), null, null)),
                ),
            ),
        )
        val hrv = FitCodec.decodeFit(hrvBytes).single { it.name == "hrv" }.fields.listOrNull("time")!!
        assertEquals(5, hrv.size)
        assertTrue(abs(hrv[0]!!.asDoubleOrNull()!! - 0.882) <= 1e-3)
        assertTrue(abs(hrv[1]!!.asDoubleOrNull()!! - 0.906) <= 1e-3)
        assertNull(hrv[2]); assertNull(hrv[3]); assertNull(hrv[4])
    }

    @Test
    fun bigEndianCompressedTimestampsUnknownFieldsAndDeveloperDataStayAligned() {
        // Big-endian + compressed timestamp rollover + unknown field_200 + unknown message_999
        val tsRoll = (ts0 and 0x1FL.inv()) + 30L
        val body1 = buildList<Byte> {
            // Def local 0, BE, record (20): ts, power, field_200
            addAll(listOf(0x40, 0, 1, 0, 20, 3, 253.toByte(), 4, 0x86.toByte(), 7, 2, 0x84.toByte(), 200.toByte(), 1, 0x02))
            add(0x00); addAll(be32(tsRoll)); add(0x00); add(0xC8.toByte()); add(7)
            // Compressed timestamp: local 0, offset 2 (< 30 => rolls over +0x20, i.e., +4 s)
            add((0x80 or 2).toByte()); add(0); add(0); add(0); add(0); add(0x00); add(0xD2.toByte()); add(8)
            // Unknown message 999 (0x03E7 LE) with 2-byte field
            addAll(listOf(0x41, 0, 0, 0xE7.toByte(), 0x03, 1, 0, 2, 0x84.toByte()))
            add(0x01); add(0x34); add(0x12)
        }
        val m1 = FitCodec.readFit(fileOf(body1))
        assertEquals(3, m1.size)
        assertEquals(FitProfile.FIT_EPOCH_MS + tsRoll * 1000L, m1[0].fields.longOrNull("timestamp"))
        assertEquals(200L, m1[0].fields.longOrNull("power"))
        assertEquals(7L, m1[0].fields.longOrNull("field_200"))
        assertEquals(FitProfile.FIT_EPOCH_MS + (tsRoll + 4L) * 1000L, m1[1].fields.longOrNull("timestamp"))
        assertEquals(210L, m1[1].fields.longOrNull("power"))
        assertEquals("message_999", m1[2].name)
        assertEquals(0x1234L, m1[2].fields.longOrNull("field_0"))

        // Developer data fields: Form Power decoded + scaled, __proto__ skipped, unknown dev field skipped
        val formName = cstr("Form Power")
        val protoName = cstr("__proto__")
        val units = cstr("watts")
        val body2 = buildList<Byte> {
            addAll(listOf(0x42, 0, 0, 206.toByte(), 0, 6, 0, 1, 0x02, 1, 1, 0x02, 2, 1, 0x02, 3, formName.size.toByte(), 0x07, 6, 1, 0x02, 8, units.size.toByte(), 0x07))
            add(0x02); add(0); add(0); add(0x84.toByte()); addAll(formName); add(10); addAll(units)

            addAll(listOf(0x42, 0, 0, 206.toByte(), 0, 4, 0, 1, 0x02, 1, 1, 0x02, 2, 1, 0x02, 3, protoName.size.toByte(), 0x07))
            add(0x02); add(0); add(1); add(0x84.toByte()); addAll(protoName)

            // Record with 0x20 dev-data flag: 2 standard fields + 3 dev fields (known, unsafe, unknown)
            addAll(listOf(0x63, 0, 0, 20, 0, 2, 253.toByte(), 4, 0x86.toByte(), 7, 2, 0x84.toByte()))
            add(3); add(0); add(2); add(0); add(1); add(2); add(0); add(9); add(3); add(0)
            add(0x03); addAll(le32(ts0)); addAll(le16(285)); addAll(le16(685)); addAll(le16(99)); add(1); add(2); add(3)
        }
        val rec = FitCodec.readFit(fileOf(body2)).single { it.name == "record" }
        assertEquals(285L, rec.fields.longOrNull("power"))
        assertTrue(abs(rec.developerFields.doubleOrNull("form_power")!! - 68.5) <= 1e-9)
        assertTrue(abs(rec.fields.doubleOrNull("form_power")!! - 68.5) <= 1e-9)
        assertFalse(rec.developerFields.containsKey("__proto__"))
    }

    @Test
    fun greenwichSmallLongitudeAndExistingSemicirclesConvertCorrectly() {
        val semiLat = LocalActivity.degreesToSemicircles(51.4779)
        assertTrue(abs(LocalActivity.semicirclesToDegrees(semiLat) - 51.4779) < 1e-6)

        val bytes = LocalActivity.encode(
            FitActivityInput(
                records = listOf(
                    FitActivityItem.Record(timestamp = t0, lat = 51.4779, lon = 0.0005, speed = 8.0, distance = 0.0),
                    FitActivityItem.Record(timestamp = t0 + 1000L, positionLat = semiLat.toDouble(), positionLong = 100.0, speed = 8.0, distance = 8.0),
                ),
            ),
        )
        val recs = FitCodec.decodeFit(bytes).filter { it.name == "record" }
        assertEquals(semiLat, recs[0].fields.intOrNull("position_lat"))
        assertEquals(LocalActivity.degreesToSemicircles(0.0005), recs[0].fields.intOrNull("position_long"))
        assertEquals(semiLat, recs[1].fields.intOrNull("position_lat"))
        assertEquals(100, recs[1].fields.intOrNull("position_long"))
    }
}
