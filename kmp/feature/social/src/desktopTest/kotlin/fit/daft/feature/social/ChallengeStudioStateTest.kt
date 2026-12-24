package fit.daft.feature.social

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenges
import fit.daft.protocol.LatLon
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.grading.TrackPoint
import fit.daft.protocol.grading.TrackSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChallengeStudioStateTest {
    private val today = "2026-12-23"
    private fun new() = StudioState.new(today, "cycling").copy(title = "Test")

    /** Due north from Alkmaar, a point each 10 m and 2 s, slowly up. */
    private val track = (0..500).map { TrackPoint(52.6 + it * 10 / 111_195.0, 4.7, it * 10.0, it * 2.0, it * 0.2) }

    /** Signed, read back and opened again for an edit. */
    private fun StudioState.again(): StudioState {
        val made = build()
        assertNull(made.problem)
        val asset = made.asset?.decodeToString()
        val blob = asset?.let { fit.daft.protocol.ChallengeBlobRef(fit.daft.protocol.crypto.ByteEncoding.bytesToHex(fit.daft.protocol.crypto.CryptoPrimitives.sha256(it.encodeToByteArray())), kind) }
        val me = Nip01.generateIdentity()
        val event = Nip01.finalizeEvent(Challenges.buildChallengeV2Template(input(made.spec!!).copy(blob = blob), 1_766_000_000L), me.secretKey)
        return assertNotNull(StudioState.of(assertNotNull(Challenges.parseChallenge(event)), asset, today))
    }

    @Test
    fun aDraftComesBackAsItWas() {
        val totals = new().copy(medals = mapOf("bronze" to "100", "silver" to "250,5", "gold" to ""), minSessionMin = "30", maxDriftPct = "4,5", minDurationMin = "45")
        val again = totals.again()
        assertEquals(totals.build().spec, again.build().spec)
        assertEquals("30", again.minSessionMin)
        assertEquals("250.5", again.medals["silver"])

        val run = StudioState.new(today, "running").copy(title = "5k", kind = "best_effort", effortMetric = "run_distance_s", medals = mapOf("bronze" to "25:00", "gold" to "20:00"), windowMode = "rolling")
        assertEquals(run.build().spec, run.again().build().spec)
        assertEquals("20:00", run.again().medals["gold"])
    }

    @Test
    fun aSegmentTakesTheSportOfItsActivity() {
        assertEquals("running", new().copy(kind = "segment").ofActivity("running").sport)
        assertEquals("multisport", new().copy(kind = "segment", sport = "multisport").ofActivity("running").sport)
    }

    @Test
    fun aStretchOfAnActivityBecomesASegment() {
        val s = new().copy(kind = "segment", title = "", medals = mapOf("bronze" to "10:00")).withCrop(StudioCrop("r", "Dunes", track, 0.0, 2000.0))
        assertEquals("Dunes", s.title)
        assertEquals(2000.0, assertNotNull(s.segment).lengthM.toDouble(), 20.0)
        // the ends push each other along and stay on the track
        assertEquals(3050.0, s.cropTo(from = 3000.0).crop!!.to)
        assertEquals(5000.0, s.cropTo(to = 9000.0).crop!!.to)
        assertEquals(4950.0, s.cropTo(from = 9000.0).crop!!.from)
        val back = s.again()
        assertEquals(s.build().spec, back.build().spec)
        assertTrue(s.build().spec!!.block is BlockSpec.Segment)

        fun ride(shiftM: Double) = track.map { TrackSample(it.t, it.lat, it.lon + shiftM / (111_195.0 * 0.607)) }
        assertTrue(assertNotNull(s.match(ride(5.0))).matched)
        assertEquals(false, assertNotNull(s.match(ride(35.0))).matched)
        assertTrue(assertNotNull(s.copy(wormM = WORM_MAX_M).match(ride(35.0))).matched)
    }

    @Test
    fun aWorkoutFileBecomesSteps() {
        val zwo = """<workout_file><name>Over unders</name><workout><Warmup Duration="600" PowerLow="0.5" PowerHigh="0.75"/><SteadyState Duration="300" Power="0.95"/></workout></workout_file>"""
        val s = workoutFromFile(new().copy(kind = "workout", title = "", medals = mapOf("bronze" to "80", "gold" to "95")), "a.zwo", zwo.encodeToByteArray())
        assertEquals("Over unders", s.title)
        assertEquals("personal", s.workout!!.scale)
        assertEquals(900, s.workout!!.steps.sumOf { it.d })
        assertEquals(95.0, s.workout!!.steps.last().from)
        assertEquals(s.build().spec, s.again().build().spec)
        assertFailsWith<StudioFileException> { workoutFromFile(new(), "a.zwo", "nothing".encodeToByteArray()) }
    }

    @Test
    fun aDraftSaysWhatIsMissing() {
        assertEquals("ch.build.needName", new().copy(title = " ").problem()?.key)
        assertEquals("ch.studio.segmentNeedFile", new().copy(kind = "segment", medals = mapOf("bronze" to "1:00")).problem()?.key)
        assertEquals("ch.studio.questNeedParts", new().copy(kind = "quest").problem()?.key)
        assertEquals("ch.studio.badMedals", new().copy(medals = mapOf("bronze" to "far")).problem()?.key)
        assertEquals("ch.studio.badMedals", new().copy(medals = mapOf("bronze" to "500", "gold" to "100")).problem()?.key)
        assertNull(new().problem())
    }

    @Test
    fun aGpxFileBecomesALine() {
        val gpx = "<gpx version=\"1.1\" creator=\"t\"><trk><name>North</name><trkseg>" + track.joinToString("") { "<trkpt lat=\"${it.lat}\" lon=\"${it.lon}\"><ele>${it.alt}</ele></trkpt>" } + "</trkseg></trk></gpx>"
        val s = segmentFromFile(new().copy(title = ""), "north.gpx", gpx.encodeToByteArray())
        assertEquals("North", s.title)
        assertNotNull(s.uploadTrack)
        assertEquals(LatLon(52.6, 4.7).lat, s.segment!!.points.first().lat, 1e-4)
        assertFailsWith<StudioFileException> { segmentFromFile(new(), "a.gpx", "nothing".encodeToByteArray()) }
    }
}
