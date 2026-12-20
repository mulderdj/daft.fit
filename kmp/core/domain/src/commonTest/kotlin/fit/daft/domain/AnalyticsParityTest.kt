package fit.daft.domain

import fit.daft.domain.analytics.AnalyticsConstants
import fit.daft.domain.analytics.SessionStats
import fit.daft.domain.analytics.TelemetrySample
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnalyticsParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun JsonElement?.nullableDouble(): Double? =
        if (this == null || this is JsonNull) null else this.jsonPrimitive.double

    private fun assertClose(expected: Double, actual: Double, label: String, tol: Double = 1e-9) {
        assertTrue(
            abs(expected - actual) <= tol,
            "$label: expected=$expected actual=$actual diff=${abs(expected - actual)} tol=$tol",
        )
    }

    private fun assertNullableClose(expected: JsonElement?, actual: Double?, label: String, tol: Double = 1e-9) {
        if (expected == null || expected is JsonNull) {
            assertNull(actual, "$label: expected null, got $actual")
        } else {
            assertNotNull(actual, "$label: expected ${expected.jsonPrimitive.double}, got null")
            assertClose(expected.jsonPrimitive.double, actual, label, tol)
        }
    }

    @Test
    fun matchesGoldenAnalyticsFixture() {
        val root = json.parseToJsonElement(loadFixtureText("analytics.json")).jsonObject
        val cfg = root["config"]!!.jsonObject
        val samples = root["samples"]!!.jsonArray
        val expected = root["expected"]!!.jsonObject

        val pcts = cfg["zonePercentages"]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
        val stats = SessionStats(
            ftp = cfg["ftp"]!!.jsonPrimitive.double,
            weight = cfg["weight"]!!.jsonPrimitive.double,
            percentages = pcts,
            wprime = cfg["wprime"]!!.jsonPrimitive.double,
        )

        for (el in samples) {
            val s = el.jsonObject
            stats.push(
                TelemetrySample(
                    power = s["power"].nullableDouble(),
                    heartRate = s["heartRate"].nullableDouble(),
                    cadence = s["cadence"].nullableDouble(),
                    target = s["target"].nullableDouble(),
                    interval = s["interval"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int,
                ),
            )
        }

        val actual = stats.summary()
        assertEquals(expected["seconds"]!!.jsonPrimitive.int, actual.seconds)
        assertClose(expected["ftp"]!!.jsonPrimitive.double, actual.ftp, "ftp")
        assertClose(expected["weight"]!!.jsonPrimitive.double, actual.weight, "weight")
        assertClose(expected["avgPower"]!!.jsonPrimitive.double, actual.avgPower, "avgPower")
        assertClose(expected["maxPower"]!!.jsonPrimitive.double, actual.maxPower, "maxPower")
        assertClose(expected["np"]!!.jsonPrimitive.double, actual.np, "np")
        assertClose(expected["intensity"]!!.jsonPrimitive.double, actual.intensity, "intensity")
        assertClose(expected["tss"]!!.jsonPrimitive.double, actual.tss, "tss")
        assertClose(expected["vi"]!!.jsonPrimitive.double, actual.vi, "vi")
        assertClose(expected["kj"]!!.jsonPrimitive.double, actual.kj, "kj")
        assertClose(expected["wkg"]!!.jsonPrimitive.double, actual.wkg, "wkg")
        assertClose(expected["npWkg"]!!.jsonPrimitive.double, actual.npWkg, "npWkg")
        assertClose(expected["avgHR"]!!.jsonPrimitive.double, actual.avgHR, "avgHR")
        assertClose(expected["maxHR"]!!.jsonPrimitive.double, actual.maxHR, "maxHR")
        assertClose(expected["ef"]!!.jsonPrimitive.double, actual.ef, "ef")
        assertNullableClose(expected["decoupling"], actual.decoupling, "decoupling")
        assertClose(expected["avgCadence"]!!.jsonPrimitive.double, actual.avgCadence, "avgCadence")
        assertClose(expected["xpower"]!!.jsonPrimitive.double, actual.xpower, "xpower")
        assertClose(expected["ri"]!!.jsonPrimitive.double, actual.ri, "ri")
        assertClose(expected["bikescore"]!!.jsonPrimitive.double, actual.bikescore, "bikescore")
        assertClose(expected["skibaVI"]!!.jsonPrimitive.double, actual.skibaVI, "skibaVI")
        assertClose(expected["aTISS"]!!.jsonPrimitive.double, actual.aTISS, "aTISS")
        assertClose(expected["anTISS"]!!.jsonPrimitive.double, actual.anTISS, "anTISS")
        assertNullableClose(expected["aerobicity"], actual.aerobicity, "aerobicity")
        assertClose(expected["wprime"]!!.jsonPrimitive.double, actual.wprime, "wprime")
        assertClose(expected["wbal"]!!.jsonPrimitive.double, actual.wbal, "wbal")
        assertClose(expected["wbalPct"]!!.jsonPrimitive.double, actual.wbalPct, "wbalPct")
        assertClose(expected["wbalMin"]!!.jsonPrimitive.double, actual.wbalMin, "wbalMin")
        assertClose(expected["wExpendedMax"]!!.jsonPrimitive.double, actual.wExpendedMax, "wExpendedMax")
        assertClose(expected["aboveCPkj"]!!.jsonPrimitive.double, actual.aboveCPkj, "aboveCPkj")
        assertEquals(expected["matches"]!!.jsonPrimitive.int, actual.matches)
        assertEquals(expected["inMatch"]!!.jsonPrimitive.boolean, actual.inMatch)
        assertNullableClose(expected["timeToEmpty"], actual.timeToEmpty, "timeToEmpty")
        assertNullableClose(expected["adherence"], actual.adherence, "adherence")

        val expZones = expected["zones"]!!.jsonArray
        assertEquals(expZones.size, actual.zones.size)
        for (i in expZones.indices) {
            val z = expZones[i].jsonObject
            assertEquals(z["key"]!!.jsonPrimitive.content, actual.zones[i].key)
            assertEquals(z["seconds"]!!.jsonPrimitive.int, actual.zones[i].seconds, "zone[$i].seconds")
            assertClose(z["fraction"]!!.jsonPrimitive.double, actual.zones[i].fraction, "zone[$i].fraction")
        }

        val expWbalZones = expected["wbalZones"]!!.jsonArray
        assertEquals(expWbalZones.size, actual.wbalZones.size)
        for (i in expWbalZones.indices) {
            val z = expWbalZones[i].jsonObject
            assertEquals(z["key"]!!.jsonPrimitive.content, actual.wbalZones[i].key)
            assertEquals(z["seconds"]!!.jsonPrimitive.int, actual.wbalZones[i].seconds, "wbalZone[$i].seconds")
            assertClose(z["fraction"]!!.jsonPrimitive.double, actual.wbalZones[i].fraction, "wbalZone[$i].fraction")
        }

        val expBest = expected["best"]!!.jsonArray
        assertEquals(expBest.size, actual.best.size)
        for (i in expBest.indices) {
            val b = expBest[i].jsonObject
            assertEquals(b["seconds"]!!.jsonPrimitive.int, actual.best[i].seconds)
            assertEquals(b["label"]!!.jsonPrimitive.content, actual.best[i].label)
            assertEquals(b["available"]!!.jsonPrimitive.boolean, actual.best[i].available)
            assertClose(b["watts"]!!.jsonPrimitive.double, actual.best[i].watts, "best[$i].watts")
            assertClose(b["wkg"]!!.jsonPrimitive.double, actual.best[i].wkg, "best[$i].wkg")
        }

        val expIv = expected["interval"]!!.jsonObject
        assertEquals(expIv["id"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int, actual.interval.id)
        assertEquals(expIv["seconds"]!!.jsonPrimitive.int, actual.interval.seconds)
        assertClose(expIv["avgPower"]!!.jsonPrimitive.double, actual.interval.avgPower, "interval.avgPower")
        assertClose(expIv["avgHR"]!!.jsonPrimitive.double, actual.interval.avgHR, "interval.avgHR")
        assertClose(expIv["avgCadence"]!!.jsonPrimitive.double, actual.interval.avgCadence, "interval.avgCadence")
        assertClose(expIv["avgTarget"]!!.jsonPrimitive.double, actual.interval.avgTarget, "interval.avgTarget")
        assertNullableClose(expIv["adherence"], actual.interval.adherence, "interval.adherence")
    }

    @Test
    fun excludesNullAndZeroHrCadenceFromAveragesAndRebuildsIdentically() {
        val stats = SessionStats(ftp = 250.0, weight = 75.0, wprime = 20_000.0)
        val samples = listOf(
            TelemetrySample(power = 200.0, heartRate = 140.0, cadence = 90.0, target = 200.0, interval = 0),
            TelemetrySample(power = null, heartRate = null, cadence = null, target = 200.0, interval = 0),
            TelemetrySample(power = 220.0, heartRate = 0.0, cadence = 0.0, target = 200.0, interval = 0),
            TelemetrySample(power = 320.0, heartRate = 160.0, cadence = 100.0, target = 300.0, interval = 1),
        )
        samples.forEach(stats::push)
        val s = stats.summary()
        assertEquals(4, s.seconds)
        assertClose((200.0 + 0.0 + 220.0 + 320.0) / 4.0, s.avgPower, "avgPower with null")
        assertClose(150.0, s.avgHR, "avgHR excludes null and 0")
        assertClose(95.0, s.avgCadence, "avgCadence excludes null and 0")
        assertEquals(1, s.interval.id)
        assertEquals(1, s.interval.seconds)

        // Mid-ride rebuild from sample history with updated FTP/weight must match fresh instance
        val rebuilt = SessionStats(ftp = 200.0, weight = 80.0, wprime = 15_000.0)
        rebuilt.setFtp(250.0)
        rebuilt.setWeight(75.0)
        rebuilt.setWprime(20_000.0)
        rebuilt.rebuildFrom(samples)
        assertEquals(s, rebuilt.summary())
    }

    @Test
    fun setWprimeRescalesAndCpOverrideTakesPrecedence() {
        val stats = SessionStats(ftp = 250.0, weight = 75.0, wprime = 20_000.0, cp = 240.0)
        repeat(60) { stats.push(TelemetrySample(power = 300.0, heartRate = 160.0)) }
        val before = stats.summary()
        assertTrue(before.wbal < 20_000.0)
        assertTrue(before.aboveCPkj > 0.0)
        assertEquals(AnalyticsConstants.DEFAULT_PERCENTAGES.size + 1, before.zones.size)

        stats.setWprime(30_000.0)
        val after = stats.summary()
        assertClose(30_000.0, after.wprime, "updated wprime")
        assertClose(before.wbalPct, after.wbalPct, "wbalPct preserved on rescale", tol = 1e-6)
        assertClose(before.wbal * 1.5, after.wbal, "wbal scaled proportionally", tol = 1e-6)
    }

    @Test
    fun decouplingRequires600SecondsAnd60HrPerHalf() {
        val stats = SessionStats(ftp = 250.0, weight = 75.0)
        repeat(599) { stats.push(TelemetrySample(power = 200.0, heartRate = 140.0)) }
        assertNull(stats.summary().decoupling)

        // 600th sample with steady power & HR -> decoupling = 0
        stats.push(TelemetrySample(power = 200.0, heartRate = 140.0))
        assertClose(0.0, stats.summary().decoupling!!, "steady decoupling")
    }
}
