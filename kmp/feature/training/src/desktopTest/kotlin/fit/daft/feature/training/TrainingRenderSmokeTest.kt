package fit.daft.feature.training

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.domain.date.LocalDates
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.feature.training.feed.FeedRideItem
import fit.daft.feature.training.feed.FeedScreen
import fit.daft.feature.training.feed.FeedUiState
import fit.daft.feature.training.plan.CalendarDayCell
import fit.daft.feature.training.plan.LibraryWorkoutItem
import fit.daft.feature.training.plan.PlanScreen
import fit.daft.feature.training.plan.PlanTab
import fit.daft.feature.training.plan.PlanUiState
import fit.daft.feature.training.plan.SeasonWeekBar
import fit.daft.feature.training.progress.ProgressScreen
import fit.daft.feature.training.progress.ProgressUiState
import fit.daft.training.history.PersonalBests
import fit.daft.training.history.Readiness
import fit.daft.training.history.RidePreview
import fit.daft.training.history.RiderModel
import fit.daft.training.history.Season
import fit.daft.training.model.GoalEvent
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.ThresholdEntry
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.HealthTrendPoint
import fit.daft.ui.charts.PmcPoint
import fit.daft.ui.charts.PowerDurationPoint
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import org.junit.Assert.assertEquals
import org.junit.Test

class TrainingRenderSmokeTest {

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

    private val sampleWorkout = Workout(
        id = "w_1",
        meta = WorkoutMeta(name = "Sweet Spot 3x10", category = "Threshold"),
        intervals = listOf(
            WorkoutInterval(duration = 300.0, steps = listOf(WorkoutStep(duration = 300.0, power = 0.6))),
            WorkoutInterval(duration = 600.0, steps = listOf(WorkoutStep(duration = 600.0, power = 0.9))),
            WorkoutInterval(duration = 300.0, steps = listOf(WorkoutStep(duration = 300.0, power = 0.5))),
        ),
    )

    private val sampleFeedState = FeedUiState(
        today = "2026-12-20",
        readiness = Readiness.ReadinessVerdict(
            state = "ready",
            reasons = listOf(Readiness.Reason("rd.form", mapOf("form" to "+2"))),
            signals = Readiness.ReadinessSignals(tsb = 2.0, hrvState = "normal", hrvStreak = 0, rhrDiff = 0.0, sleepSeconds = 27000.0, bodyBattery = 80.0),
            basis = "health",
        ),
        todayPlanned = PlanEntry(id = "p_1", day = "2026-12-20", workout = TrainingConverters.toSimpleWorkout(sampleWorkout)),
        rides = listOf(
            FeedRideItem(
                summary = RideSummary(id = "r_1", day = "2026-12-19", name = "Tempo Loop", sport = "cycling", duration = 3600.0, tss = 72.0, distance = 32000.0, kj = 780.0),
                effectiveTss = 72.0,
                loadSource = "power",
                isExternal = false,
                isHidden = false,
                preview = RidePreview.RidePreviewData(
                    power = listOf(150, 210, 240, 220, 190, 260, 180),
                    heartRate = listOf(130, 145, 155, 150, 148, 162, 140),
                    altitude = listOf(10.0, 15.0, 25.0, 20.0, 12.0, 30.0, 10.0),
                    track = listOf(52.37 to 4.89, 52.38 to 4.91, 52.39 to 4.92),
                    sampleCount = 3600,
                ),
                gearLabel = "Canyon Endurace",
            ),
        ),
        totalCount = 1,
    )

    private val samplePlanStateBase = PlanUiState(
        today = "2026-12-20",
        visibleMonthAnchor = "2026-12-01",
        calendarCells = (0 until 42).map { i ->
            val d = LocalDates.addDays("2026-11-30", i)
            CalendarDayCell(
                day = d,
                inMonth = d.startsWith("2026-12"),
                isToday = d == "2026-12-20",
                entries = if (d == "2026-12-20") listOf(PlanEntry(id = "p_1", day = d, origin = "intervals", workout = TrainingConverters.toSimpleWorkout(sampleWorkout))) else emptyList(),
                rides = emptyList(),
                totalTss = if (d == "2026-12-20") 68.0 else 0.0,
                status = if (d == "2026-12-20") "planned" else null,
                hasGoalEvent = d == "2026-12-28",
                hasIntervalsOrigin = d == "2026-12-20",
            )
        },
        libraryWorkouts = listOf(
            LibraryWorkoutItem("w_1", sampleWorkout, isBuiltIn = true, category = "Threshold", durationSec = 1200, estimatedTss = 28.0, blocks = TrainingConverters.buildProfileBlocks(sampleWorkout)),
        ),
        categories = listOf("All", "Threshold"),
        goalEvents = listOf(GoalEvent(id = "g_1", day = "2027-02-14", name = "Spring Fondo", priority = "A")),
        seasonWeeks = listOf(
            SeasonWeekBar(
                weekStart = "2026-12-14",
                phase = Season.WeekPhase(
                    week = "2026-12-14",
                    phase = "base",
                    label = "Base",
                    targetGoal = null,
                    weeksToGoal = 8,
                    miniTaper = false,
                    goals = emptyList(),
                ),
                plannedTss = 320.0,
                actualTss = 280.0,
            ),
        ),
    )

    private val sampleProgressState = ProgressUiState(
        today = "2026-12-20",
        pmcPoints = listOf(
            PmcPoint("2026-12-18", 42.0, 48.0, -6.0, false),
            PmcPoint("2026-12-19", 43.0, 50.0, -7.0, false),
            PmcPoint("2026-12-20", 44.0, 52.0, -8.0, false),
            PmcPoint("2026-12-21", 44.5, 49.0, -4.5, true),
        ),
        healthPoints = listOf(
            HealthTrendPoint("2026-12-18", hrv = 58.0, hrvNormalLow = 50.0, hrvNormalHigh = 65.0, restingHr = 52.0, sleepHours = 7.5, readiness = 78.0),
            HealthTrendPoint("2026-12-19", hrv = 61.0, hrvNormalLow = 50.0, hrvNormalHigh = 65.0, restingHr = 51.0, sleepHours = 8.0, readiness = 84.0),
            HealthTrendPoint("2026-12-20", hrv = 59.0, hrvNormalLow = 50.0, hrvNormalHigh = 65.0, restingHr = 52.0, sleepHours = 7.2, readiness = 80.0),
            HealthTrendPoint("2026-12-21"),
        ),
        currentCtl = 44.0,
        currentAtl = 52.0,
        currentTsb = -8.0,
        formLabel = "Neutral",
        curve90Day = listOf(PowerDurationPoint(5, 850.0), PowerDurationPoint(60, 480.0), PowerDurationPoint(300, 325.0), PowerDurationPoint(1200, 276.0)),
        allTimeCurve = listOf(PowerDurationPoint(5, 910.0), PowerDurationPoint(60, 510.0), PowerDurationPoint(300, 340.0), PowerDurationPoint(1200, 285.0)),
        cpModelOverlay = CpModelOverlay(260.0, 20_000.0),
        riderModel = RiderModel.CurrentModelResult(
            fitted = RiderModel.CpFitResult(ok = true, cp = 260, wprime = 20_000, r2 = 0.99),
            effective = RiderModel.CpParams(250.0, 20_000.0),
            source = "manual",
            offer = true,
            trend = emptyList(),
        ),
        showCpOffer = true,
        zoneSeconds = listOf(600.0, 2400.0, 1200.0, 900.0, 450.0, 180.0, 60.0),
        thresholdEntries = listOf(ThresholdEntry(day = "2026-12-01", ftp = 250)),
        runningThresholdPaceSec = 275,
        runningVdot = 49.2,
        runningPbs = PersonalBests.PbOverviewResult(
            sport = "run",
            lower = true,
            from = null,
            keys = listOf(PersonalBests.KeyPb(5000, PersonalBests.Effort(1320.0, "2026-12-10", "r1", "5k PB"), null, null, null, emptyList(), true, emptyList(), 100.0)),
            newKeys = listOf(5000),
            oldest = null,
            any = true,
        ),
    )

    @Test
    fun allTrainingScreensRenderAcrossSizesAndThemes() {
        val sizes = listOf(
            Triple(DaftWindowSizeClass.COMPACT, 390, 844),
            Triple(DaftWindowSizeClass.MEDIUM, 844, 390),
            Triple(DaftWindowSizeClass.EXPANDED, 1280, 800),
        )
        val themes = listOf(DaftThemeMode.DARK, DaftThemeMode.LIGHT)

        for ((sc, w, h) in sizes) {
            for (theme in themes) {
                render(w, h, theme) {
                    FeedScreen(sampleFeedState, sc, {}, {}, {}, {})
                }
                for (tab in PlanTab.entries) {
                    render(w, h, theme) {
                        PlanScreen(samplePlanStateBase.copy(activeTab = tab), sc, {}, {}, {})
                    }
                }
                render(w, h, theme) {
                    ProgressScreen(sampleProgressState, sc, {})
                }
            }
        }
    }

    @Test
    fun trainingDialogsRenderOffScreen() {
        render(1280, 800, DaftThemeMode.DARK) {
            PlanScreen(
                state = samplePlanStateBase.copy(selectedDay = "2026-12-20", dayEntries = samplePlanStateBase.calendarCells.first { it.isToday }.entries),
                windowSizeClass = DaftWindowSizeClass.EXPANDED,
                onIntent = {},
                onStartWorkout = {},
                onImportWorkoutRequest = {},
            )
        }
        render(1280, 800, DaftThemeMode.DARK) {
            PlanScreen(
                state = samplePlanStateBase.copy(activeTab = PlanTab.LIBRARY, editingWorkout = sampleWorkout),
                windowSizeClass = DaftWindowSizeClass.EXPANDED,
                onIntent = {},
                onStartWorkout = {},
                onImportWorkoutRequest = {},
            )
        }
        render(1280, 800, DaftThemeMode.DARK) {
            ProgressScreen(
                state = sampleProgressState.copy(showWellnessDialog = true),
                windowSizeClass = DaftWindowSizeClass.EXPANDED,
                onIntent = {},
            )
        }
    }
}
