package fit.daft.feature.ride

import fit.daft.domain.model.ActivityKind
import fit.daft.ui.designsystem.DaftUnits
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RideFiguresTest {
    @Test
    fun lapAveragesStartAgainAtALapAndClimbingSpeedFollowsTheAltitude() {
        val t = RideFiguresTracker()
        var f = RideFigures()
        // 5 m/s up a 10 % slope: half a metre a second, 1800 m/h.
        for (s in 0..60) f = t.push(s.toDouble(), s * 5.0, 100.0 + s * 0.5, 200.0, 140.0, 90.0)
        assertEquals(200.0, f.lapPower)
        assertTrue(abs((f.vam30 ?: 0.0) - 1800.0) < 1.0, "vam ${f.vam30}")
        assertTrue((f.gapSpeedMps ?: 0.0) > 5.0, "uphill counts as faster")
        t.markLap()
        for (s in 61..70) f = t.push(s.toDouble(), s * 5.0, 130.0, 300.0, 150.0, 80.0)
        assertEquals(300.0, f.lapPower)
        assertEquals(80.0, f.lapCadence)
        t.reset()
        assertNull(t.push(0.0, 0.0, null, null, null, null).lapPower)
    }

    @Test
    fun gaugeReadsTheZone() {
        val r = indicatorReading(IndicatorKind.POWER, RideUiState(power = 250.0, ftp = 250.0), DaftUnits.of("metric"))
        assertEquals("250", r.value)
        assertEquals("ride.zoneThreshold", r.zoneKey)
        assertEquals("--", indicatorReading(IndicatorKind.HR, RideUiState(), DaftUnits.of("metric")).value)
    }

    @Test
    fun aRunsPowerIsReadAgainstItsOwnThreshold() {
        val run = RideUiState(power = 318.0, ftp = 200.0, activityKind = ActivityKind.RUN_OUTDOOR, runThresholdPower = 385)
        val r = indicatorReading(IndicatorKind.POWER, run, DaftUnits.of("metric"))
        assertEquals("kmp.run.zone2", r.zoneKey)
        assertEquals(83, r.subParams["pct"])
        assertEquals(2, run.powerHue(318.0))
        assertEquals(6, run.powerHue(500.0))
        // Not known: watts without a zone, never the bike's.
        val unknown = run.copy(runThresholdPower = null)
        assertEquals("kmp.run.noThreshold", indicatorReading(IndicatorKind.POWER, unknown, DaftUnits.of("metric")).zoneKey)
        assertEquals(null, unknown.powerHue(318.0))
        assertEquals(7, run.copy(activityKind = ActivityKind.RIDE_OUTDOOR).powerHue(318.0))
    }
}
