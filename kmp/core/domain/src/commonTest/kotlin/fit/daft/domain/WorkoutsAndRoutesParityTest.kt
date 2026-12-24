package fit.daft.domain

import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.RouteFileParser
import fit.daft.domain.workouts.SimpleXmlParser
import fit.daft.domain.workouts.WorkoutFormats
import fit.daft.domain.workouts.ZwoParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WorkoutsAndRoutesParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun matchesGoldenWorkoutsFixture() {
        val root = json.parseToJsonElement(loadFixtureText("workouts.json")).jsonObject

        // 1. Built-in workouts count & parse cleanly
        val builtinSummary = root["builtinSummary"]!!.jsonObject
        val builtins = BuiltInWorkouts.all()
        assertEquals(builtinSummary["count"]!!.jsonPrimitive.int, builtins.size)
        for (w in builtins) {
            assertTrue(w.meta.name.isNotBlank(), "Built-in workout name blank")
            assertTrue(w.intervals.isNotEmpty(), "Built-in workout ${w.meta.name} has no intervals")
            assertTrue(w.meta.duration > 0.0, "Built-in workout ${w.meta.name} has zero duration")
        }

        // 2. ZWO fixture parity
        val zwoFixture = root["zwo"]!!.jsonObject
        val zwoSource = zwoFixture["source"]!!.jsonPrimitive.content
        val zwoExp = zwoFixture["parsed"]!!.jsonObject
        val zwoAct = ZwoParser.readToInterval(zwoSource)

        val expMeta = zwoExp["meta"]!!.jsonObject
        assertEquals(expMeta["author"]!!.jsonPrimitive.content, zwoAct.meta.author)
        assertEquals(expMeta["name"]!!.jsonPrimitive.content, zwoAct.meta.name)
        assertEquals(expMeta["description"]!!.jsonPrimitive.content, zwoAct.meta.description)
        assertEquals(expMeta["category"]!!.jsonPrimitive.content, zwoAct.meta.category)
        assertEquals(expMeta["sportType"]!!.jsonPrimitive.content, zwoAct.meta.sportType)
        assertEquals(expMeta["duration"]!!.jsonPrimitive.double, zwoAct.meta.duration)

        val expIvs = zwoExp["intervals"]!!.jsonArray
        assertEquals(expIvs.size, zwoAct.intervals.size)
        for (i in expIvs.indices) {
            val eIv = expIvs[i].jsonObject
            val aIv = zwoAct.intervals[i]
            assertEquals(eIv["duration"]!!.jsonPrimitive.double, aIv.duration, "zwo.iv[$i].duration")
            val eSteps = eIv["steps"]!!.jsonArray
            assertEquals(eSteps.size, aIv.steps.size, "zwo.iv[$i].steps.size")
            for (j in eSteps.indices) {
                val eS = eSteps[j].jsonObject
                val aS = aIv.steps[j]
                assertEquals(eS["duration"]!!.jsonPrimitive.double, aS.duration, "zwo.iv[$i].step[$j].duration")
                val ePow = eS["power"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double
                if (ePow != null) {
                    assertNotNull(aS.power)
                    assertTrue(abs(ePow - aS.power) <= 1e-9, "zwo.iv[$i].step[$j].power exp=$ePow act=${aS.power}")
                }
                val eCad = eS["cadence"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double
                if (eCad != null) {
                    assertEquals(eCad, aS.cadence, "zwo.iv[$i].step[$j].cadence")
                }
            }
        }

        // 3. MRC fixture exact ZWO serialization parity
        val mrcFixture = root["mrc"]!!.jsonObject
        val mrcZwo = WorkoutFormats.toZwo(mrcFixture["source"]!!.jsonPrimitive.content, "parity.mrc")
        assertEquals(mrcFixture["asZwo"]!!.jsonPrimitive.content, mrcZwo)

        // 4. intervals.icu text fixture exact ZWO serialization parity
        val txtFixture = root["intervalsText"]!!.jsonObject
        val txtZwo = WorkoutFormats.toZwo(txtFixture["source"]!!.jsonPrimitive.content, "parity.txt")
        assertEquals(txtFixture["asZwo"]!!.jsonPrimitive.content, txtZwo)
    }

    @Test
    fun parsesGpxAndTcxRoutesAndHandlesXmlEdgeCases() {
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- sample comment -->
            <gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">
              <metadata><name><![CDATA[Test & "Route"]]></name></metadata>
              <trk><trkseg>
                <trkpt lat="48.8566" lon="2.3522"><ele>35.0</ele></trkpt>
                <trkpt lat="48.8576" lon="2.3532"><ele>45.0</ele></trkpt>
                <trkpt lat="48.8586" lon="2.3542"><ele>50.0</ele></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()

        val root = SimpleXmlParser.parse(gpx)
        assertEquals("gpx", root.localName)
        assertEquals("Test & \"Route\"", root.firstChildIgnoreCase("metadata")?.firstChildIgnoreCase("name")?.text)

        val gpxCourse = RouteFileParser.parse(gpx, "loop.gpx")
        assertNotNull(gpxCourse)
        assertTrue(gpxCourse.points.size >= 3)
        assertTrue(gpxCourse.meta.distance!! > 0.0)

        val tcx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <TrainingCenterDatabase>
              <Courses><Course><Name>Hill Repeat</Name><Track>
                <Trackpoint><Position><LatitudeDegrees>45.0</LatitudeDegrees><LongitudeDegrees>6.0</LongitudeDegrees></Position><AltitudeMeters>500</AltitudeMeters></Trackpoint>
                <Trackpoint><Position><LatitudeDegrees>45.002</LatitudeDegrees><LongitudeDegrees>6.002</LongitudeDegrees></Position><AltitudeMeters>525</AltitudeMeters></Trackpoint>
              </Track></Course></Courses>
            </TrainingCenterDatabase>
        """.trimIndent()

        val tcxCourse = RouteFileParser.parse(tcx, "hill.tcx")
        assertNotNull(tcxCourse)
        assertTrue(tcxCourse.points.size >= 2)
        assertEquals("Hill Repeat", tcxCourse.meta.name)
    }
}
