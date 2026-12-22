package fit.daft.training

import fit.daft.training.analysis.Insights
import fit.daft.training.fit.FileSummary
import fit.daft.training.history.CountedRides
import fit.daft.training.history.Merge
import fit.daft.training.history.Readiness
import fit.daft.training.history.RiderModel
import fit.daft.training.history.Wellness
import fit.daft.training.model.StoredRows
import fit.daft.training.model.ThresholdValues
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The Progress metrics against what the web app makes of the same rows (`scripts/export-kmp-progress-fixtures.mjs`). */
class ProgressParityTest {
    private val root = Json.parseToJsonElement(loadTrainingFixtureText("training-progress.json")).jsonObject
    private val today = root.str("today")!!
    private val thresholds = root["thresholds"]!!.jsonObject.let {
        ThresholdValues(it.num("ftp"), it.num("cycling"), it.num("running"), it.num("runningPace"))
    }
    private val wellness = root.rows("wellness").map { StoredRows.wellness(it)!! }
    private val merged = Merge.mergeRides(
        root.rows("own").map { StoredRows.ride(it)!! },
        root.rows("external").map { StoredRows.ride(it)!! },
    )
    private val rides = CountedRides.withLoad(merged, emptyMap(), { thresholds }, wellness.associateBy { it.day })

    private fun JsonObject.str(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.num(key: String): Double? = (get(key) as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.rows(key: String): List<JsonObject> = getValue(key).jsonArray.map { it.jsonObject }
    private fun JsonObject.numbers(key: String): Map<Int, Double> = (get(key) as? JsonObject).orEmpty()
        .mapNotNull { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { k.toInt() to it } }.toMap()

    private fun same(expected: Double?, actual: Double?, label: String, eps: Double = 1e-6) {
        assertEquals(expected == null, actual == null, "$label: expected $expected, got $actual")
        if (expected != null) assertTrue(abs(expected - actual!!) <= eps, "$label: expected $expected, got $actual")
    }

    private fun same(expected: Map<Int, Double>, actual: Map<Int, Double>, label: String, eps: Double = 1e-6) {
        assertEquals(expected.keys, actual.keys, label)
        expected.forEach { (k, v) -> same(v, actual[k], "$label $k", eps) }
    }

    @Test
    fun mergedRidesKeepEveryNumberAndCountTheirLoad() {
        val expected = root.rows("merged").associateBy { it.str("id")!! }
        assertEquals(expected.keys, rides.map { it.id }.toSet())
        for (r in rides) {
            val e = expected.getValue(r.id)
            same(e.num("tss"), r.tss, "${r.id} tss")
            assertEquals(e.str("loadSource"), r.loadSource, "${r.id} loadSource")
            same(e.num("np"), r.np, "${r.id} np")
            same(e.num("kj"), r.kj, "${r.id} kj")
            same(e.num("ngp"), r.ngp, "${r.id} ngp")
            same(e.num("runDecoupling"), r.runDecoupling, "${r.id} runDecoupling")
            same(e.numbers("best"), r.best, "${r.id} best")
            same(e.numbers("bestGap"), r.bestGap, "${r.id} bestGap")
            same((e["zoneSeconds"] as JsonArray).sumOf { it.jsonPrimitive.doubleOrNull ?: 0.0 }, r.zoneSeconds.sum(), "${r.id} zones")
        }
        // Garmin's copy without numbers, intervals.icu's with them: one ride, with a power curve
        assertTrue(rides.any { it.id.startsWith("garmin-") && it.best.isNotEmpty() && it.mergedIds.isNotEmpty() })
        assertTrue(rides.any { it.sport == "run" && (it.tss ?: 0.0) > 0.0 && it.rawTss == null })
    }

    private fun trend(key: String, value: String, actual: List<Insights.TrendPoint>) {
        val expected = root.rows(key)
        assertEquals(expected.map { it.str("id") }, actual.map { it.id }, key)
        expected.zip(actual).forEach { (e, a) ->
            same(e.num(value), a.value, "$key ${a.day}")
            // the web app's running sum drifts, so a mean ending in exactly 5 may round the other way
            same(e.num("rolling"), a.rolling, "$key rolling ${a.day}", if (value == "ef") 0.0101 else 0.101)
        }
    }

    @Test
    fun rideInsightsMatchTheWebApp() {
        trend("efficiency", "ef", Insights.efficiency(rides))
        trend("decoupling", "decoupling", Insights.decouplingTrend(rides))

        root.rows("durability").zip(Insights.durabilityTrend(rides, today, 1000, 300, 30)).forEach { (e, a) ->
            assertEquals(e.str("week"), a.week)
            same(e.num("watts"), a.watts, "durability watts ${a.week}")
            same(e.num("fresh"), a.fresh, "durability fresh ${a.week}")
            same(e.num("pct"), a.pct, "durability pct ${a.week}")
        }
        root.rows("polarised").zip(Insights.polarised(rides, today, 30)).forEach { (e, a) ->
            assertEquals(e.str("week"), a.week)
            same(e.num("seconds"), a.total, "polarised ${a.week}")
            val total = a.total.takeIf { it > 0.0 } ?: return@forEach
            same(e.num("easy"), a.low / total, "easy ${a.week}")
            same(e.num("middle"), a.mid / total, "middle ${a.week}")
            same(e.num("hard"), a.high / total, "hard ${a.week}")
        }
        assertEquals(root.str("pattern"), Insights.classifyIntensity(rides, today))
        for ((key, metric) in listOf("readinessHrv" to "hrv", "readinessSleep" to "sleep")) {
            val actual = Insights.readinessPairs(rides, wellness, metric)
            assertEquals(root.rows(key).map { it.str("id") }, actual.map { it.id }, key)
            root.rows(key).zip(actual).forEach { (e, a) ->
                same(e.num("x"), a.x, "$key x ${a.day}")
                same(e.num("y"), a.y, "$key y ${a.day}")
            }
        }
    }

    @Test
    fun powerModelMatchesTheWebApp() {
        root.rows("cpTrend").zip(RiderModel.cpTrend(rides, today, 30)).forEach { (e, a) ->
            same(e.num("cp"), a.cp?.toDouble(), "cp ${e.str("week")}")
            same(e.num("wprime"), a.wprime?.toDouble(), "wprime ${e.str("week")}")
        }
        for ((key, table) in listOf("profileMen" to "men", "profileWomen" to "women")) {
            val bars = RiderModel.powerProfile(rides, today, weight = 72.0, table = table, ftp = 250.0).bars
            val expected = root.rows(key)
            assertEquals(expected.size, bars.size)
            expected.zip(bars).forEach { (e, a) ->
                same(e.num("watts"), a.watts, "$key ${a.label}")
                same(e.num("wkg"), a.wkg, "$key wkg ${a.label}")
                assertEquals(e.str("category")!!.replace(" ", "").lowercase(), a.category!!.lowercase())
                same(e.num("score")!! / 8.0 * 100.0, a.pct, "$key score ${a.label}", 0.051)
            }
        }
    }

    @Test
    fun healthSmoothingAndHrvRangeMatchTheWebApp() {
        val byDay = wellness.associateBy { it.day }
        val days = wellness.map { it.day }
        fun check(key: String, actual: List<Double?>) = root[key]!!.jsonArray.zip(actual).forEachIndexed { i, (e, a) ->
            same((e as JsonPrimitive).doubleOrNull, a, "$key ${days[i]}")
        }
        check("hrv7", Wellness.rolling(byDay, days, 7) { it.hrv })
        check("resting14", Wellness.rolling(byDay, days, 14) { it.rhr ?: it.restingHR })
        root["hrvRanges"]!!.jsonArray.zip(days).forEach { (e: JsonElement, day) ->
            val range = Wellness.hrvRangeOn(wellness, day)
            same((e as? JsonObject)?.num("low"), range?.low, "low $day")
            same((e as? JsonObject)?.num("high"), range?.high, "high $day")
        }
        assertEquals(listOf(1, 7, 7, 14, 14), listOf(28, 42, 180, 365, 900).map(Wellness::smoothDays))
    }

    @Test
    fun readinessVerdictsMatchTheWebApp() {
        val cases = root.rows("readiness")
        for (e in cases) {
            val day = e.str("day")!!
            val a = Readiness.readiness(day, wellness, rides.filter { it.day <= day })
            assertEquals(e.str("state"), a.state, day)
            assertEquals(e.str("basis"), a.basis, day)
            assertEquals(e.getValue("reasons").jsonArray.map { it.jsonPrimitive.content }, a.reasons.map { it.text }, day)
        }
        assertEquals(setOf("ready", "take-care", "rest"), cases.map { it.str("state") }.toSet())
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun aFileGivesTheSameNumbersAsTheWebApp() {
        for (file in root.rows("files")) {
            val row = assertNotNull(StoredRows.ride(file["row"]!!.jsonObject))
            val profile = { _: String -> FileSummary.Profile(ftp = 250.0, weight = 72.0) }
            val a = FileSummary.read(row, Base64.decode(file.str("fit")!!), profile)
            val e = file["summary"]!!.jsonObject
            val pairs = listOf(
                "tss" to a.tss, "if" to a.intensity, "np" to a.np, "avgPower" to a.avgPower, "kj" to a.kj, "duration" to a.duration,
                "distance" to a.distance, "avgHr" to a.avgHr, "maxHr" to a.maxHr, "decoupling" to a.decoupling, "ftp" to a.ftp,
                "ngp" to a.ngp, "gapSpeed" to a.gapSpeed, "runDecoupling" to a.runDecoupling, "movingSeconds" to a.movingSeconds?.toDouble(),
                "runVersion" to a.runVersion?.toDouble(), "fileVersion" to a.fileVersion?.toDouble(),
            )
            for ((key, value) in pairs) same(e.num(key), value, "${a.id} $key", 1e-3)
            same(e.numbers("best"), a.best, "${a.id} best", 1e-3)
            same(e.numbers("bestGap"), a.bestGap, "${a.id} bestGap", 1e-3)
            same(e.numbers("bestPace"), a.bestPace, "${a.id} bestPace", 1e-3)
            same(e.numbers("bestEfforts"), a.bestEfforts, "${a.id} bestEfforts", 1e-3)
            assertTrue(!FileSummary.isStale(a, profile))
            assertTrue(FileSummary.isStale(row, profile))
            if (row.sport == "cycling") assertTrue(FileSummary.isStale(a) { FileSummary.Profile(ftp = 260.0) }) else assertTrue(a.bestGap.isNotEmpty())
        }
    }
}
