package fit.daft.feature.analysis

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.training.analysis.Climbs
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.Intervals
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.analysis.RunInsights
import fit.daft.training.analysis.RunIntervals
import fit.daft.training.model.AiNote
import fit.daft.training.model.Bike
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.RunningDynamics
import fit.daft.training.model.Shoe
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartViewportState
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.IntervalHighlightBand
import fit.daft.ui.charts.PowerDurationPoint
import fit.daft.ui.charts.RideAnalysisSample
import fit.daft.ui.charts.RideSeriesToggles
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.maps.RouteMapPoint
import fit.daft.ui.maps.SegmentHandleState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Off-screen Compose Desktop smoke tests verifying all 5 `:feature:analysis` states
 * render cleanly across `COMPACT` (`390x844`), `MEDIUM` (`844x390`), and `EXPANDED` (`1280x800`)
 * in both `DARK` and `LIGHT` themes.
 */
class AnalysisRenderSmokeTest {

    private fun render(width: Int, height: Int, mode: DaftThemeMode, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(mode = mode) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    private val sizes = listOf(
        Triple(390, 844, DaftWindowSizeClass.COMPACT),
        Triple(844, 390, DaftWindowSizeClass.MEDIUM),
        Triple(1280, 800, DaftWindowSizeClass.EXPANDED),
    )

    private val themes = listOf(DaftThemeMode.DARK, DaftThemeMode.LIGHT)

    private val sampleRoute = List(120) { i ->
        RouteMapPoint(
            latitude = 45.0 + i * 0.0005,
            longitude = 6.0 + kotlin.math.sin(i * 0.08) * 0.005,
            colorArgb = if (i in 40..80) 0xFFFB923CL else 0xFF38BDF8L,
        )
    }

    private val sampleChartData = List(120) { i ->
        RideAnalysisSample(
            power = if (i in 40..80) 295.0 else 175.0,
            targetPower = if (i in 40..80) 290.0 else 170.0,
            heartRate = if (i in 40..80) 168.0 else 135.0,
            cadence = 90.0,
            speedMps = if (i in 40..80) 4.8 else 8.5,
            elevationM = 100.0 + i * 0.8,
            wbalJ = 20_000.0 - (if (i in 40..80) (i - 40) * 180.0 else 0.0),
            smo2Pct = 66.0,
            coreTempC = 38.1,
            gapSpeedMps = if (i in 40..80) 3.9 else 3.2,
        )
    }

    private fun outdoorCyclingState(): AnalysisUiState {
        val summary = RideSummary(
            id = "ride_out_cycle",
            day = "2026-12-19",
            name = "Col du Galibier",
            sport = "cycling",
            subSport = "road",
            duration = 3600.0,
            distance = 32_500.0,
            kj = 920.0,
            avgPower = 245.0,
            np = 262.0,
            intensity = 0.88,
            vi = 1.07,
            tss = 82.5,
            avgHr = 158.0,
            ef = 1.66,
            decoupling = 3.2,
            bikeId = "bike_1",
        )
        val climb = Climbs.DetectedClimb(
            start = 30, end = 90, startDistance = 5000, endDistance = 12000,
            length = 7000, gain = 490, grade = 7.0, maxGrade = 11.2,
            category = "2", startAlt = 1200, endAlt = 1690, vam = 1180,
            avgPower = 290, avgHr = 171, avgCadence = 78, avgSpeed = 4.6, seconds = 1500,
        )
        val ivStats = RideAnalysis.IntervalMetrics(
            duration = 240, avgPower = 295, np = 298, maxPower = 330,
            avgHr = 169, maxHr = 175, avgCadence = 88, intensityFactor = 1.05,
            vi = 1.01, adherence = 96, avgSpeed = 5.2,
        )
        val rideAnalysis = RideAnalysis.RideAnalysisResult(
            hasPower = true,
            hasHr = true,
            intervalSource = "detected",
            intervalChoice = "detected",
            intervals = listOf(
                RideAnalysis.AnalysedInterval(Intervals.RawInterval(start = 40, end = 80, kind = "work", rep = 1), ivStats),
            ),
            reps = emptyList(),
            sets = emptyList(),
            climbs = listOf(RideAnalysis.AnalysedClimb(climb, paused = 0, stats = ivStats, vam = 1180, wkg = 3.87)),
            wbal = null,
            powerZones = listOf(
                RideAnalysis.ZoneBucket("Z1", "Recovery", 300),
                RideAnalysis.ZoneBucket("Z2", "Endurance", 1200),
                RideAnalysis.ZoneBucket("Z3", "Tempo", 900),
                RideAnalysis.ZoneBucket("Z4", "Threshold", 800),
                RideAnalysis.ZoneBucket("Z5", "VO2", 300),
                RideAnalysis.ZoneBucket("Z6", "Anaerobic", 80),
                RideAnalysis.ZoneBucket("Z7", "Neuromuscular", 20),
            ),
            hrZones = null,
            bests = emptyList(),
            decoupling = 3.2,
            ef = 1.66,
            durability = emptyList(),
            np = 262,
            avgHr = 158,
            activeSeconds = 3600,
        )
        return AnalysisUiState(
            isLoading = false,
            rideId = summary.id,
            summary = summary,
            hasSamples = true,
            hasGps = true,
            hasRawFit = true,
            isRun = false,
            canCrop = true,
            ftp = 290.0,
            rideAnalysis = rideAnalysis,
            cyclingEfforts = listOf(Insights.EffortSummary(40, 80, 240, 295, 102, 169, 88)),
            cyclingHrRecovery = listOf(Insights.HrRecoveryItem(40, 80, 175, 141, 34)),
            samples = List(120) { RideSample(power = 240.0, heartRate = 158.0, altitude = 100.0 + it, lat = 45.0, lon = 6.0) },
            chartSamples = sampleChartData,
            intervalBands = listOf(IntervalHighlightBand(40, 80, "Int 1")),
            routePoints = sampleRoute,
            elevations = sampleChartData.map { it.elevationM },
            rideCurve = listOf(PowerDurationPoint(5, 620.0), PowerDurationPoint(60, 410.0), PowerDurationPoint(300, 320.0), PowerDurationPoint(1200, 285.0)),
            curve90Day = listOf(PowerDurationPoint(5, 650.0), PowerDurationPoint(60, 425.0), PowerDurationPoint(300, 330.0), PowerDurationPoint(1200, 290.0)),
            cpModel = CpModelOverlay(cpWatts = 285.0, wPrimeJoules = 21_000.0),
            hasSmo2 = true,
            hasCoreTemp = true,
            hasTarget = true,
            hasCadence = true,
            hasHr = true,
            activeIntervalSource = "detected",
            availableIntervalModes = listOf(IntervalMode.AUTO, IntervalMode.LAPS, IntervalMode.DETECTED),
            expandedIntervalIndex = 0,
            selectedRange = SegmentHandleState(40, 80),
            rpe = 8,
            feelRating = 4,
            riderNotes = "Steady climb pacing.",
            aiNotes = listOf(AiNote("ai-1", 1000L, "Threshold drift stayed under 4%.")),
            bikes = listOf(Bike(id = "bike_1", name = "Road Aero", isDefault = true)),
            assignedBikeId = "bike_1",
        )
    }

    private fun indoorWorkoutState(): AnalysisUiState {
        val base = outdoorCyclingState()
        val reps = listOf(
            RideAnalysis.PlannedRepComparison(rep = 1, start = 20, end = 40, planned = 275.0, actual = 276, plannedDuration = 300, actualDuration = 300, delta = 1, status = "hit"),
            RideAnalysis.PlannedRepComparison(rep = 2, start = 50, end = 70, planned = 275.0, actual = 284, plannedDuration = 300, actualDuration = 300, delta = 9, status = "over"),
        )
        return base.copy(
            rideId = "ride_indoor_wo",
            hasGps = false,
            routePoints = emptyList(),
            summary = base.summary?.copy(id = "ride_indoor_wo", name = "Sweet Spot 2x5", subSport = "indoor"),
            rideAnalysis = base.rideAnalysis?.copy(intervalSource = "workout", reps = reps, climbs = emptyList()),
            intervalChoice = IntervalMode.WORKOUT,
            activeIntervalSource = "workout",
            availableIntervalModes = listOf(IntervalMode.AUTO, IntervalMode.WORKOUT, IntervalMode.LAPS),
        )
    }

    private fun outdoorRunState(): AnalysisUiState {
        val summary = RideSummary(
            id = "ride_run_gap",
            day = "2026-12-20",
            name = "Hill Tempo Run",
            sport = "running",
            subSport = "road",
            duration = 2400.0,
            distance = 8400.0,
            avgHr = 161.0,
            elevationGain = 145.0,
            shoeId = "shoe_1",
        )
        val runAnalysis = RunAnalysis.RunAnalysisResult(
            movingSeconds = 2400,
            distance = 8400,
            avgSpeed = 3.5,
            pace = 285.7,
            gapSpeed = 3.7,
            gapPace = 270.3,
            ngp = 3.72,
            ngpPace = 268.8,
            intensity = 0.94,
            rtss = 64.0,
            gain = 145,
            loss = 140,
            avgHr = 161,
            maxHr = 178,
            avgPower = null,
            dynamics = RunningDynamics(cadence = 178.0),
            decoupling = 2.8,
            bestGap = mapOf(60 to 4.1, 300 to 3.85),
            bestPace = mapOf(60 to 4.0, 300 to 3.75),
            bestRunPower = emptyMap(),
            splits = listOf(
                RunAnalysis.RunSplit(1, 1000.0, 290, 290.0, 275.0, 152, 22, 176),
                RunAnalysis.RunSplit(2, 1000.0, 282, 282.0, 266.0, 165, 34, 180),
            ),
            mileSplits = emptyList(),
            series = RunAnalysis.RunSeries(emptyList(), emptyList(), emptyList(), emptyList()),
        )
        return AnalysisUiState(
            isLoading = false,
            rideId = summary.id,
            summary = summary,
            hasSamples = true,
            hasGps = true,
            hasRawFit = true,
            isRun = true,
            canCrop = true,
            runAnalysis = runAnalysis,
            runRepSets = listOf(RunIntervals.RepSet(reps = 4, distanceM = 400, durationS = 95, restS = 60, avgSpeed = 4.2, start = 20, end = 80)),
            runPaceCurve = listOf(RunInsights.PaceCurvePoint(60, 4.1, 243.9, 4.0, true)),
            runDynamicsByGrade = listOf(RunInsights.GradeDynamicsBucket("uphill", 600, 179.0, null, null, null, 3.65, 166.0)),
            runThirds = listOf(
                RunInsights.ThirdSummary(1, 800, 3.6, 277.0, 154.0, 176.0, null, null, null),
                RunInsights.ThirdSummary(2, 800, 3.7, 270.0, 162.0, 178.0, null, null, null),
                RunInsights.ThirdSummary(3, 800, 3.75, 266.0, 168.0, 180.0, null, null, null),
            ),
            samples = List(120) { RideSample(speed = 3.5, heartRate = 161.0, altitude = 100.0 + it * 0.5, lat = 48.85, lon = 2.35) },
            chartSamples = sampleChartData,
            routePoints = sampleRoute,
            elevations = sampleChartData.map { it.elevationM },
            seriesToggles = RideSeriesToggles(power = false, target = false, speed = true, gap = true, heartRate = true, elevation = true),
            hasHr = true,
            shoes = listOf(Shoe(id = "shoe_1", name = "Tempo Racer", isDefault = true)),
            assignedShoeId = "shoe_1",
        )
    }

    private fun summaryOnlyState(): AnalysisUiState = AnalysisUiState(
        isLoading = false,
        rideId = "ride_sum_only",
        summary = RideSummary(
            id = "ride_sum_only",
            day = "2026-12-10",
            name = "Archived Endurance",
            sport = "cycling",
            duration = 5400.0,
            distance = 48_000.0,
            avgPower = 200.0,
            np = 212.0,
            tss = 95.0,
            kj = 1080.0,
        ),
        hasSamples = false,
        hasGps = false,
        hasRawFit = false,
        canCrop = false,
        riderNotes = "Summary preserved after blob trim.",
        aiNotes = listOf(AiNote("ai-s", 2000L, "Consistent aerobic session.")),
        bikes = listOf(Bike(id = "bike_1", name = "Road Aero", isDefault = true)),
        assignedBikeId = "bike_1",
    )

    @Test
    fun renderAllStatesAcrossSizesAndThemes() {
        val states = listOf(
            outdoorCyclingState(),
            indoorWorkoutState(),
            outdoorRunState(),
            summaryOnlyState(),
        )
        for (st in states) {
            for ((w, h, sizeClass) in sizes) {
                for (mode in themes) {
                    val cursor = ChartCursorState().apply { if (st.hasSamples) setFromIndex(50, st.samples.size) }
                    val viewport = ChartViewportState()
                    render(w, h, mode) {
                        AnalysisContent(
                            state = st,
                            cursorState = cursor,
                            viewportState = viewport,
                            windowSizeClass = sizeClass,
                            preferNativeMap = false,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun renderCropRideDialogAcrossStatesSizesAndThemes() {
        val cropStates = listOf(
            CropPreviewState(isOpen = true, totalDurationSec = 600, startSec = 30, endSec = 540, previewDurationSec = 510, previewDistanceM = 4250.0),
            CropPreviewState(isOpen = true, totalDurationSec = 600, startSec = 200, endSec = 240, previewDurationSec = 40, previewDistanceM = 310.0, validationError = "Keep at least 60 seconds of the activity"),
            CropPreviewState(isOpen = true, totalDurationSec = 600, startSec = 60, endSec = 480, previewDurationSec = 420, previewDistanceM = 3500.0, confirmingOverwrite = true),
        )
        for (crop in cropStates) {
            for ((w, h, _) in sizes) {
                for (mode in themes) {
                    render(w, h, mode) {
                        CropRideDialogContent(
                            crop = crop,
                            onUpdateBounds = { _, _ -> },
                            onRequestConfirm = {},
                            onCancelConfirm = {},
                            onConfirmApply = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }
    }
}
