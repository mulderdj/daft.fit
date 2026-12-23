package fit.daft.training

import fit.daft.domain.analytics.SessionStats
import fit.daft.domain.analytics.TelemetrySample
import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitCodec
import fit.daft.fit.FitEventInput
import fit.daft.fit.FitLapInput
import fit.daft.fit.LocalActivity
import fit.daft.fit.doubleOrNull
import fit.daft.fit.stringOrNull
import fit.daft.training.analysis.GpsKalman
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.fit.CropRide
import fit.daft.training.fit.FitRecords
import fit.daft.training.fit.TrackActivity
import fit.daft.training.history.Load
import fit.daft.training.history.Merge
import fit.daft.training.history.Progress
import fit.daft.training.history.RiderModel
import fit.daft.training.history.Summary
import fit.daft.training.history.Wellness
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import kotlinx.datetime.TimeZone
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TrainingEdgeCasesTest {

    @Test
    fun mergeRespects79vs80OverlapBoundaryAndSportIsolation() {
        val base = 1_775_372_400_000L
        val own = listOf(RideSummary(id = "own-1", day = "2026-04-05", start = base, duration = 3600.0, sport = "cycling", tss = 70.0))
        val ext79 = RideSummary(id = "icu-79", source = "intervals", hasFit = false, day = "2026-04-05", start = base + 756_000L, duration = 3600.0, sport = "cycling", tss = 68.0)
        val ext80 = RideSummary(id = "icu-80", source = "intervals", hasFit = false, day = "2026-04-05", start = base + 720_000L, duration = 3600.0, sport = "cycling", tss = 68.0)
        val byId = RideSummary(id = "g-dup", source = "garmin", hasFit = true, auukiRideId = "own-1", day = "2026-04-05", start = base + 5_000_000L, duration = 1800.0, sport = "cycling")
        val runSameTime = RideSummary(id = "run-1", source = "garmin", hasFit = true, day = "2026-04-05", start = base, duration = 3600.0, sport = "running", tss = 65.0)

        val merged = Merge.mergeRides(own, listOf(ext79, ext80, byId, runSameTime))
        val ids = merged.map { it.id }.toSet()
        assertEquals(setOf("own-1", "icu-79", "run-1"), ids)
        val winner = merged.first { it.id == "own-1" }
        assertTrue(winner.mergedIds.contains("icu-80"))
        assertTrue(winner.mergedIds.contains("g-dup"))
    }

    @Test
    fun multiSportFiltersPowerCurveToCyclingButCountsAllSportsInPmc() {
        val cyc = RideSummary(id = "c1", day = "2026-04-05", sport = "cycling", duration = 3600.0, tss = 70.0, best = mapOf(1200 to 250.0))
        val run = RideSummary(id = "r1", day = "2026-04-05", sport = "running", duration = 3600.0, tss = 80.0, best = mapOf(1200 to 999.0))
        val all = listOf(cyc, run)

        val curve = Progress.powerCurve(all, "2026-04-05")
        val i20 = Progress.WINDOWS.indexOf(1200)
        assertEquals(250.0, curve.allTime.watts[i20])
        val mmp = RiderModel.meanMaximal(all, "2026-04-05")
        assertEquals(250.0, mmp[1200]?.watts)

        val daily = Load.dailyTss(all)
        assertEquals(150.0, daily["2026-04-05"])
    }

    @Test
    fun wellnessPrecedenceAndAliasNormalization() {
        val n = Wellness.normalizeWellnessMetrics(WellnessDay(day = "2026-04-05", sleep = 7.5, restingHR = 48.0))
        assertEquals(27_000.0, n.sleepSeconds)
        assertEquals(48.0, n.rhr)
        assertEquals(48.0, n.restingHR)

        val a = Wellness.mergeWellnessRecord(null, "default", "2026-04-05", "intervals", WellnessDay(day = "2026-04-05", hrv = 55.0, rhr = 52.0, weight = 72.0), 100L)
        val b = Wellness.mergeWellnessRecord(a, "default", "2026-04-05", "garmin", WellnessDay(day = "2026-04-05", hrv = 61.0, bodyBattery = 80.0), 200L)
        val c = Wellness.mergeWellnessRecord(b, "default", "2026-04-05", "manual", WellnessDay(day = "2026-04-05", rhr = 49.0), 300L)
        val d = Wellness.mergeWellnessRecord(c, "default", "2026-04-05", "intervals", WellnessDay(day = "2026-04-05", rhr = 99.0, hrv = 99.0, mood = 4.0), 400L)

        assertEquals(61.0, d.hrv) // garmin beats intervals
        assertEquals(49.0, d.rhr) // manual beats garmin/intervals
        assertEquals(4.0, d.mood) // missing field still filled by lower precedence
        assertEquals(72.0, d.weight) // intervals preserved when untouched
        assertEquals(80.0, d.bodyBattery)
    }

    @Test
    fun gpsKalmanRejectsOutlierSpikeAndReanchorsAfterThreeRejects() {
        val series = listOf(100.0, 100.2, 100.4, 150.0, 100.6, 100.8, 101.0)
        val despiked = GpsKalman.despikeHampel(series, halfWindow = 2, minDelta = 8.0, thresholdSigma = 3.0)
        assertTrue(despiked[3]!! < 105.0, "Expected spike to be despiked, got ${despiked[3]}")

        val live = GpsKalman.LiveGpsFilter(maxSpeedMps = 40.0)
        val r0 = live.update(GpsKalman.LiveGpsFix(accuracy = 5.0, altitude = 100.0, rawSpeed = 8.0, timestamp = 1000L, deltaM = 0.0, dt = 0.0, hasPrevFix = false))
        assertTrue(r0.acceptedPos)
        val spike1 = live.update(GpsKalman.LiveGpsFix(accuracy = 5.0, altitude = 100.0, rawSpeed = 8.0, timestamp = 2000L, deltaM = 200.0, dt = 1.0, hasPrevFix = true))
        assertFalse(spike1.acceptedPos)
        assertFalse(spike1.reanchorPos)
        val spike2 = live.update(GpsKalman.LiveGpsFix(accuracy = 5.0, altitude = 100.0, rawSpeed = 8.0, timestamp = 3000L, deltaM = 200.0, dt = 1.0, hasPrevFix = true))
        assertFalse(spike2.acceptedPos)
        assertFalse(spike2.reanchorPos)
        val spike3 = live.update(GpsKalman.LiveGpsFix(accuracy = 5.0, altitude = 100.0, rawSpeed = 8.0, timestamp = 4000L, deltaM = 200.0, dt = 1.0, hasPrevFix = true))
        assertFalse(spike3.acceptedPos)
        assertTrue(spike3.reanchorPos)
    }

    @Test
    fun cropFitRebasesDistanceClipsLapsAndRejectsShortRange() {
        val startMs = 1_775_815_200_000L
        val recs = (0 until 120).map { i ->
            FitActivityItem.Record(
                timestamp = startMs + i * 1000L,
                power = if (i < 20) 100.0 else 250.0,
                heartRate = 140.0,
                cadence = 90.0,
                speed = 10.0,
                distance = i * 10.0,
            )
        }
        val fit = LocalActivity.encode(
            FitActivityInput(
                records = recs,
                laps = listOf(
                    FitLapInput(startTime = startMs, timestamp = startMs + 60_000L),
                    FitLapInput(startTime = startMs + 60_000L, timestamp = startMs + 119_000L),
                ),
                events = listOf(
                    FitEventInput(timestamp = startMs, event = "timer", eventType = "start", startTime = startMs),
                    FitEventInput(timestamp = startMs + 119_000L, event = "timer", eventType = "stop_all"),
                ),
                ftp = 250.0,
            ),
        )
        assertFailsWith<IllegalArgumentException> {
            CropRide.cropFit(fit, startMs + 10_000L, startMs + 40_000L)
        }
        val cropped = CropRide.cropFit(fit, startMs + 20_000L, startMs + 100_000L)
        val decoded = FitCodec.decodeFit(cropped)
        val firstDist = decoded.first { it.name == "record" }.fields.doubleOrNull("distance") ?: -1.0
        assertEquals(0.0, firstDist)
        val laps = decoded.filter { it.name == "lap" }
        assertEquals(2, laps.size)
        val events = decoded.filter { it.name == "event" }
        assertTrue(events.any { it.fields.stringOrNull("event_type") == "start" })
        assertTrue(events.any { it.fields.stringOrNull("event_type") == "stop_all" })
    }

    @Test
    fun intervalStatsCarryFadeDriftAndPctFtp() {
        // 60 s: 300 W then 270 W, heart rate 150 then 160.
        val samples = (0 until 60).map { i ->
            RideSample(power = if (i < 30) 300.0 else 270.0, heartRate = if (i < 30) 150.0 else 160.0, cadence = 90.0)
        }
        val st = assertNotNull(RideAnalysis.intervalStats(samples, 0, 60, ftp = 300.0, target = 290.0))
        assertEquals(95.0, st.pctFtp)
        assertEquals(-0.1, st.fade)
        assertEquals(10.0, st.hrDrift)
        assertEquals(290, st.avgTarget)
        // Under 20 s: averages only.
        val short = assertNotNull(RideAnalysis.intervalStats(samples, 0, 10, ftp = 300.0))
        assertEquals(null, short.fade)
        assertEquals(null, short.hrDrift)
    }

    @Test
    fun bestEffortsBadgeBestEverAndBestInSixWeeks() {
        val samples = (0 until 400).map { RideSample(power = 300.0) }
        fun other(id: String, day: String, w: Double) = RideSummary(id = id, day = day, best = mapOf(5 to w, 30 to w, 60 to w, 300 to w))
        val ever = RideAnalysis.analyseRide(
            samples = samples, ftp = 250.0, weight = 70.0, day = "2025-06-10", id = "me",
            summaries = listOf(other("a", "2025-01-01", 290.0), other("b", "2025-06-01", 280.0)),
        )
        assertTrue(ever.bests.isNotEmpty())
        assertTrue(ever.bests.all { it.record == "all" }, "${ever.bests}")
        val recent = RideAnalysis.analyseRide(
            samples = samples, ftp = 250.0, weight = 70.0, day = "2025-06-10", id = "me",
            summaries = listOf(other("a", "2025-01-01", 350.0), other("b", "2025-06-01", 280.0), other("me", "2025-06-10", 999.0)),
        )
        assertTrue(recent.bests.all { it.record == "recent" }, "${recent.bests}")
        val none = RideAnalysis.analyseRide(
            samples = samples, ftp = 250.0, weight = 70.0, day = "2025-06-10", id = "me",
            summaries = listOf(other("b", "2025-06-01", 350.0)),
        )
        assertTrue(none.bests.all { it.record == null })
    }

    @Test
    fun durabilityComparesBestAfterEachMarkWithFresh() {
        // 300 W for an hour (1080 kJ), then 250 W for an hour: the 1000 kJ mark falls in the first hour.
        val samples = (0 until 7200).map { i -> RideSample(power = if (i < 3600) 300.0 else 250.0) }
        val d = RideAnalysis.analyseRide(samples = samples, ftp = 250.0, weight = 70.0).durability
        assertEquals(1, d.size)
        val e = d.first()
        assertEquals(1000, e.kj)
        assertEquals(300, e.fresh5)
        assertEquals(300, e.fresh20)
        // The mark falls at 3334 s: 266 s more at 300 W, then 250 W.
        assertEquals(294, e.best5)
    }

    @Test
    fun runCardsDynamicsInRunnersUnitsAndThirds() {
        // 30 min at 3 m/s, strides 85/min, steps 1050 mm, oscillation 80 mm; heart rate climbing.
        val samples = (0 until 1800).map { i ->
            RideSample(
                speed = 3.0, distance = i * 3.0, altitude = 100.0, heartRate = 140.0 + i / 60.0, cadence = 85.0,
                stepLength = 1050.0, verticalOscillation = 80.0, stanceTime = 250.0, verticalRatio = 8.0,
            )
        }
        val run = fit.daft.training.analysis.RunAnalysis.analyseRun(samples)
        assertEquals(170.0, run.dynamics.cadence)
        assertEquals(1.05, run.dynamics.stepLength)
        assertEquals(8.0, run.dynamics.verticalOscillation)
        assertEquals(250.0, run.dynamics.stanceTime)
        val thirds = fit.daft.training.analysis.RunCards.thirds(samples, run)
        val hr = thirds.first { it.key == "hr" }
        assertTrue(hr.last > hr.first && hr.change > 0, "$hr")
        assertEquals(setOf("gap", "hr", "ef", "cadence", "stepLength", "stanceTime", "verticalRatio"), thirds.map { it.key }.toSet())
        val curve = fit.daft.training.analysis.RunCards.paceCurve(samples, run)
        assertTrue(curve.run.first() != null && curve.before.all { it == null })
        val withPace = fit.daft.training.analysis.RunCards.withPace(
            RideAnalysis.analyseRide(samples = samples, laps = listOf(fit.daft.training.model.LapRange(0, 900), fit.daft.training.model.LapRange(900, 1800))),
            samples,
        )
        withPace.intervals.mapNotNull { it.stats?.pace }.forEach { assertTrue(abs(it - 1000.0 / 3.0) < 2.0, "$it") }
    }

    @Test
    fun liveSessionStatsMatchesPostRideSummaryAndAnalysis() {
        val samples = (0 until 600).map { i ->
            RideSample(
                power = if (i in 120 until 300) 320.0 else 180.0,
                heartRate = if (i in 120 until 300) 168.0 else 135.0,
                cadence = 90.0,
            )
        }
        val live = SessionStats(ftp = 250.0, weight = 70.0)
        for (s in samples) {
            live.push(TelemetrySample(power = s.power, heartRate = s.heartRate, cadence = s.cadence))
        }
        val liveSum = live.summary()
        val summary = Summary.rideSummary(
            samples = samples,
            id = "live-parity",
            start = 1_775_815_200_000L,
            ftp = 250.0,
            weight = 70.0,
            timeZone = TimeZone.UTC,
        )
        val analysis = RideAnalysis.analyseRide(samples = samples, ftp = 250.0, weight = 70.0)

        assertEquals(fit.daft.domain.math.jsRoundInt(liveSum.np).toDouble(), summary.np)
        assertEquals(fit.daft.domain.math.jsRoundInt(liveSum.np), analysis.np)
        assertTrue(abs(liveSum.tss - (summary.tss ?: 0.0)) < 0.1)
    }

    @Test
    fun trackActivityParsesGpxViaSimpleXmlParser() {
        val gpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"><trk><type>cycling</type><trkseg>
              <trkpt lat="48.8566" lon="2.3522"><ele>35</ele><time>2026-04-10T08:00:00Z</time><extensions><hr>130</hr><cad>85</cad><power>200</power></extensions></trkpt>
              <trkpt lat="48.8567" lon="2.3523"><ele>36</ele><time>2026-04-10T08:00:01Z</time><extensions><hr>132</hr><cad>86</cad><power>210</power></extensions></trkpt>
              <trkpt lat="48.8568" lon="2.3524"><ele>37</ele><time>2026-04-10T08:00:02Z</time><extensions><hr>134</hr><cad>87</cad><power>220</power></extensions></trkpt>
            </trkseg></trk></gpx>
        """.trimIndent()
        val parsed = TrackActivity.activityFromTrack(gpx, "ride.gpx")
        assertNotNull(parsed)
        assertEquals("cycling", parsed.sport)
        assertEquals(3, parsed.samples.size)
        assertEquals(200.0, parsed.samples.first().power)
        assertEquals(134.0, parsed.samples.last().heartRate)
    }
}
