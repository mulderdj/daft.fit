package fit.daft.feature.training

import fit.daft.training.history.RiderModelStore
import fit.daft.training.history.RiderModel
import kotlin.test.assertNull
import fit.daft.feature.training.plan.LibraryKind
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.feature.training.feed.FeedController
import fit.daft.feature.training.feed.FeedIntent
import fit.daft.feature.training.plan.PlanController
import fit.daft.feature.training.plan.PlanIntent
import fit.daft.feature.training.progress.ManualWellnessInput
import fit.daft.feature.training.progress.ProgressController
import fit.daft.feature.training.progress.ProgressIntent
import fit.daft.feature.training.progress.ProgressRange
import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitLapInput
import fit.daft.fit.LocalActivity
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.RoomKeyValueStore
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.WellnessDay
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

object TrainingControllerSuites {

    suspend fun runFeedControllerTest(store: DaftStore) = runTest {
        val repo = RoomTrainingHistoryRepository(store)
        val kv = RoomKeyValueStore(store)
        val today = "2026-12-20"
        val startMs = 1_797_750_000_000L

        // Own cycling ride + overlapping Garmin duplicate + distinct external running ride
        val ownCycling = RideSummary(
            id = "own_1",
            day = today,
            start = startMs,
            name = "Morning Threshold",
            sport = "cycling",
            duration = 3600.0,
            tss = 75.0,
            avgPower = 215.0,
            onPhone = true,
        )
        val garminDup = RideSummary(
            id = "garmin_dup_1",
            day = today,
            start = startMs + 60_000L, // 98% overlap with own_1
            name = "Garmin Duplicate",
            sport = "cycling",
            source = "garmin",
            duration = 3600.0,
            tss = 72.0,
        )
        val extRun = RideSummary(
            id = "garmin_run_1",
            day = "2026-12-19",
            start = startMs - 86_400_000L,
            name = "Easy Trail Run",
            sport = "run",
            source = "garmin",
            duration = 2400.0,
            tss = 48.0,
            distance = 8000.0,
        )
        repo.saveSummary(ownCycling)
        repo.saveExternalRide(garminDup)
        repo.saveExternalRide(extRun)
        repo.savePlanEntry(PlanEntry(id = "p_next", day = "2026-12-21", workout = SimpleWorkout(meta = SimpleWorkoutMeta(name = "Sweet spot"))))
        repo.savePlanEntry(PlanEntry(id = "p_done", day = "2026-12-22", workout = SimpleWorkout(), rideId = "own_1"))
        repo.savePlanEntry(PlanEntry(id = "p_goal", day = "2027-03-01", kind = "event", event = GoalEventData(name = "Gran Fondo", priority = "A")))

        val controller = FeedController(
            scope = backgroundScope,
            store = store,
            repo = repo,
            kvStore = kv,
            todayProvider = { today },
            ftpProvider = { 250.0 },
            timeZone = TimeZone.UTC,
            clockMs = { startMs + 5_000_000L },
        )
        controller.refresh()

        // Next up: open workouts from today on, then the next goal event; week card counts this week
        val next = controller.state.value.nextUp
        assertEquals(listOf("2026-12-21", "2027-03-01"), next.map { it.day })
        assertEquals("Sweet spot", next[0].title)
        assertEquals("A", next[1].goalPriority)
        assertEquals(2, controller.state.value.week?.current?.rides)

        // Deduplicated: own_1 wins over garmin_dup_1; extRun kept
        val afterMerge = controller.state.value.rides
        assertEquals(2, afterMerge.size)
        assertTrue(afterMerge.any { it.summary.id == "own_1" })
        assertTrue(afterMerge.any { it.summary.id == "garmin_run_1" })
        assertFalse(afterMerge.any { it.summary.id == "garmin_dup_1" })

        // Hide & unhide
        controller.handleIntent(FeedIntent.HideRide("own_1", true))
        assertEquals(1, controller.state.value.rides.size)
        controller.handleIntent(FeedIntent.ToggleShowHidden)
        assertEquals(2, controller.state.value.rides.size)
        controller.handleIntent(FeedIntent.HideRide("own_1", false))
        controller.handleIntent(FeedIntent.ToggleShowHidden)
        assertEquals(2, controller.state.value.rides.size)

        // Delete external run -> recorded in ignoredExternalIds without deleting own_1
        val runItem = controller.state.value.rides.first { it.summary.id == "garmin_run_1" }
        assertTrue(runItem.isExternal)
        controller.deleteRide(runItem)
        assertTrue("garmin_run_1" in repo.ignoredExternalIds())
        assertEquals(1, repo.ownSummaries().size)
        assertEquals("own_1", repo.ownSummaries().first().id)

        // Import real .fit binary -> creates summary + blob cleanly
        val impStartMs = startMs - 3 * 86_400_000L
        val records = (0 until 30).map { i ->
            FitActivityItem.Record(
                timestamp = impStartMs + i * 1_000L,
                power = 210.0 + (i % 15),
                heartRate = 148.0,
                cadence = 90.0,
                speed = 9.0,
                distance = i * 9.0,
            )
        }
        val fitBytes = LocalActivity.encode(
            FitActivityInput(
                records = records,
                laps = listOf(FitLapInput(startTime = impStartMs, timestamp = impStartMs + 29_000L)),
                ftp = 250.0,
                sport = "cycling",
                fallbackNowMs = impStartMs,
            ),
        )
        val result = controller.importActivityFile("imported.fit", fitBytes)
        assertEquals(1, result.added.size)
        val importedId = result.added.first()
        assertNotNull(store.getActivityFitBlob(importedId))
        assertTrue(controller.state.value.rides.any { it.summary.id == importedId })
    }

    suspend fun runPlanControllerTest(store: DaftStore) = runTest {
        val repo = RoomTrainingHistoryRepository(store)
        val today = "2026-12-20"
        val controller = PlanController(
            scope = backgroundScope,
            store = store,
            repo = repo,
            todayProvider = { today },
            ftpProvider = { 250.0 },
            clockMs = { 1_797_750_000_000L },
        )

        // Seed an intervals.icu-origin entry
        val ivEntry = PlanEntry(
            id = "iv_plan_1",
            day = "2026-12-21",
            origin = "intervals",
            kind = "workout",
            workout = TrainingConverters.toSimpleWorkout(
                Workout(
                    id = "w_iv",
                    meta = WorkoutMeta(name = "Intervals Synced"),
                    intervals = listOf(WorkoutInterval(duration = 600.0, steps = listOf(WorkoutStep(duration = 600.0, power = 0.85)))),
                ),
            ),
        )
        repo.savePlanEntry(ivEntry)
        controller.refresh()

        val initialCount = controller.state.value.libraryWorkouts.size
        assertTrue(initialCount >= 22, "Expected >= 22 built-in workouts, got $initialCount")

        // Verify origin == "intervals" preserved in calendar cell & across reschedule
        assertEquals("intervals", controller.state.value.planByDay.getValue("2026-12-21").single().origin)
        assertTrue(controller.rescheduleEntry("iv_plan_1", "2026-12-23"))
        val moved = repo.planEntries().first { it.id == "iv_plan_1" }
        assertEquals("2026-12-23", moved.day)
        assertEquals("intervals", moved.origin, "Must preserve origin == intervals on reschedule")

        // Schedule, reschedule, delete workout on local YYYY-MM-DD
        val customWkt = Workout(
            id = "w_sched",
            meta = WorkoutMeta(name = "Sweet Spot"),
            intervals = listOf(WorkoutInterval(duration = 900.0, steps = listOf(WorkoutStep(duration = 900.0, power = 0.88)))),
        )
        val entry = controller.scheduleWorkout("2026-12-22", customWkt)
        assertTrue(controller.rescheduleEntry(entry.id, "2026-12-24"))
        assertEquals("2026-12-24", repo.planEntries().first { it.id == entry.id }.day)
        controller.deletePlanEntry(entry.id)
        assertTrue(repo.planEntries().first { it.id == entry.id }.deleted)

        // Import .zwo, .mrc, and intervals.icu .txt into Room STORE_WORKOUTS
        val zwo = """
            <workout_file>
              <name>ZWO Import</name>
              <workout><SteadyState Duration="300" Power="0.75"/></workout>
            </workout_file>
        """.trimIndent()
        val mrc = """
            [COURSE HEADER]
            FILE NAME = mrc_import.mrc
            MINUTES PERCENT
            [END COURSE HEADER]
            [COURSE DATA]
            0.0 50
            5.0 50
            5.0 85
            10.0 85
            [END COURSE DATA]
        """.trimIndent()
        val txt = """
            - 10m 65%
            - 5m 95%
        """.trimIndent()

        assertNotNull(controller.importWorkoutFile("zwo_import.zwo", zwo.encodeToByteArray()))
        assertNotNull(controller.importWorkoutFile("mrc_import.mrc", mrc.encodeToByteArray()))
        assertNotNull(controller.importWorkoutFile("icu_import.txt", txt.encodeToByteArray()))
        // Watts without an FTP in the file: a share of the rider's FTP, not hundreds of times it.
        val erg = "[COURSE HEADER]\nMINUTES WATTS\n[END COURSE HEADER]\n[COURSE DATA]\n0 200\n5 200\n[END COURSE DATA]"
        val ergWorkout = assertNotNull(controller.importWorkoutFile("watts.erg", erg.encodeToByteArray()))
        assertTrue(ergWorkout.intervals.flatMap { it.steps }.all { (it.power ?: 0.0) in 0.3..2.0 }, "$ergWorkout")
        controller.deleteCustomWorkout(ergWorkout.id!!)
        assertEquals(initialCount + 3, controller.state.value.libraryWorkouts.size)
        assertEquals(3, store.read(DaftStore.STORE_WORKOUTS).size)

        // Season goal events
        controller.saveGoalEvent(
            day = "2027-02-14",
            data = GoalEventData(name = "Spring Gran Fondo", priority = "A", eventType = "race"),
        )
        assertEquals(1, controller.state.value.goalEvents.size)
        assertEquals("Spring Gran Fondo", controller.state.value.goalEvents.first().name)

        // Moving an entry can be undone from the message.
        controller.handleIntent(PlanIntent.RescheduleEntry("iv_plan_1", "2026-12-30"))
        controller.handleIntent(assertNotNull(controller.state.value.notice?.undo))
        assertEquals("2026-12-23", repo.planEntries().first { it.id == "iv_plan_1" }.day)

        // A .gpx is a route to ride, kept with its points.
        val gpx = """<gpx><trk><name>Hill</name><trkseg>""" + (0..20).joinToString("") {
            """<trkpt lat="${52.0 + it * 0.001}" lon="4.9"><ele>${it * 2}</ele></trkpt>"""
        } + "</trkseg></trk></gpx>"
        assertNotNull(controller.importWorkoutFile("hill.gpx", gpx.encodeToByteArray()))
        val route = controller.state.value.libraryWorkouts.single()
        assertEquals(LibraryKind.ROUTES, controller.state.value.libraryKind)
        assertTrue(route.isRoute && route.workout.points!!.size > 10 && route.workout.points!!.all { it.positionLat != null }, "$route")
        assertTrue(controller.state.value.allWorkouts.none { it.isRoute })

        // Hiding and rating an activity from the day window.
        repo.saveSummary(RideSummary(id = "own_9", day = today, sport = "running", duration = 3600.0))
        controller.refresh()
        controller.handleIntent(PlanIntent.RateRide("own_9", 7))
        assertEquals(7, controller.state.value.ridesByDay.getValue(today).single().rating)
        controller.handleIntent(PlanIntent.SetRideHidden("own_9", true))
        assertNull(controller.state.value.ridesByDay[today])
        controller.handleIntent(assertNotNull(controller.state.value.notice?.undo))
        controller.handleIntent(PlanIntent.DeleteRide("own_9"))
        assertTrue(repo.ownSummaries().none { it.id == "own_9" })
    }

    suspend fun runProgressControllerTest(store: DaftStore) = runTest {
        val repo = RoomTrainingHistoryRepository(store)
        val kv = RoomKeyValueStore(store)
        val today = "2026-12-20"

        // Cycling ride with strong 2..20 min hyperbolic power curve (CP ~ 260 W, W' ~ 20 kJ)
        val cycling1 = RideSummary(
            id = "cyc_1",
            day = "2026-12-10",
            start = 1_796_880_000_000L,
            name = "CP Test Ride",
            sport = "cycling",
            duration = 3600.0,
            tss = 90.0,
            ftp = 200.0,
            zoneSeconds = listOf(600.0, 1200.0, 600.0, 600.0, 400.0, 150.0, 50.0),
            best = mapOf(
                5 to 850.0,
                60 to 500.0,
                120 to 427.0, // 260 + 20000/120 = 426.7
                300 to 327.0, // 260 + 20000/300 = 326.7
                720 to 288.0, // 260 + 20000/720 = 287.8
                1200 to 277.0, // 260 + 20000/1200 = 276.7
            ),
        )
        // Non-cycling running ride (should count for PMC, NOT for cycling power curve!)
        val running1 = RideSummary(
            id = "run_1",
            day = "2026-12-18",
            start = 1_797_570_000_000L,
            name = "Tempo Run",
            sport = "run",
            duration = 3000.0,
            tss = 80.0,
            distance = 10_000.0,
            best = mapOf(120 to 999.0, 1200 to 999.0), // deliberately absurd power on run to prove filtering
            bestEfforts = mapOf(5000 to 1320.0, 10_000 to 2760.0),
        )
        repo.saveSummary(cycling1)
        repo.saveSummary(running1)
        // Only heart rate, no power and no TSS: its load comes from the threshold heart rate
        repo.saveSummary(RideSummary(id = "hr_1", day = today, start = 1_797_740_000_000L, sport = "cycling", duration = 3600.0, avgHr = 150.0))
        kv.putString("daft.rider.lthr", "165")

        // Seed existing Garmin wellness day using canonical Wellness.wellnessRecordId
        repo.upsertWellnessDay(
            WellnessDay(
                id = fit.daft.training.history.Wellness.wellnessRecordId("default", today),
                rider = "default",
                day = today,
                hrv = 55.0,
                rhr = 52.0,
                sleepSeconds = 25_200.0,
                source = "garmin",
                fieldSources = mapOf("hrv" to "garmin", "rhr" to "garmin", "sleepSeconds" to "garmin"),
            ),
        )

        var athleteChanged = 0
        val controller = ProgressController(
            scope = backgroundScope,
            repo = repo,
            kvStore = kv,
            todayProvider = { today },
            initialFtp = 200.0,
            initialWprime = 20_000.0,
            clockMs = { 1_797_750_000_000L },
            onAthleteChanged = { athleteChanged++ },
        )
        controller.refresh()

        val st = controller.state.value
        // PMC includes BOTH cycling (90 TSS) and running (80 TSS)
        assertTrue(st.currentCtl > 3.0, "Expected all-sport CTL > 3.0, got ${st.currentCtl}")
        assertTrue((st.cycling.volume.last().totals.sports["cycling"]?.tss ?: 0.0) > 50.0, "A heart-rate-only ride must count in the weekly load")
        assertEquals(7, st.healthSmoothDays, "90 days of health data show a 7-day average")
        assertEquals(today, st.healthPoints.last().day, "Health ends today, without the form forecast")
        controller.handleIntent(ProgressIntent.SetHealthRange(ProgressRange.Y1))
        assertEquals(365, controller.state.value.healthPoints.size)
        assertEquals(14, controller.state.value.healthSmoothDays)
        assertEquals(st.pmcPoints.size, controller.state.value.pmcPoints.size, "The form graph keeps its own range")
        assertTrue(st.pmcPoints.any { it.isForecast }, "PMC should include 28-day forecast")

        // Cycling-only power curve MUST ignore the 999 W running entry
        val curve = assertNotNull(st.cycling.curves["90d:all"])
        assertEquals(427.0, curve.recent.watts[curve.windows.indexOf(120)], "Power curve must be cycling-only")
        assertEquals("ready", st.night?.readiness)
        assertEquals(52.0, st.night?.restingHr)
        // what the watch doesn't give has no tile
        assertNull(st.night?.vo2max)
        assertNull(st.night?.skinTempDelta)
        assertEquals(emptyList(), st.night?.stages)
        // a scale in the week before, and a night with stages
        fun day(back: Int, w: WellnessDay) = fit.daft.domain.date.LocalDates.addDays(today, -back).let { w.copy(id = fit.daft.training.history.Wellness.wellnessRecordId("default", it), rider = "default", day = it) }
        repo.upsertWellnessDay(day(40, WellnessDay(day = today, bodyFat = 19.0, source = "healthconnect")))
        repo.upsertWellnessDay(day(3, WellnessDay(day = today, bodyFat = 18.0, source = "healthconnect")))
        val seeded = repo.wellnessDays("default").first { it.day == today }
        val staged = seeded.copy(sleepDeep = 5_000.0, sleepLight = 15_000.0, spo2 = 96.0)
        // stages of another source than the night's sleep stay out
        repo.upsertWellnessDay(staged.copy(fieldSources = seeded.fieldSources + ("sleepLight" to "healthconnect")))
        controller.refresh()
        assertEquals(emptyList(), controller.state.value.night?.stages)
        repo.upsertWellnessDay(staged.copy(fieldSources = seeded.fieldSources + ("sleepLight" to "garmin")))
        controller.refresh()
        controller.state.value.night.let { n ->
            assertEquals(18.0 to -1.0, n?.bodyFat?.value to n?.bodyFat?.change)
            assertEquals(listOf(5_000.0, 0.0, 15_000.0), n?.stages)
            assertEquals(96.0, n?.spo2)
        }

        // The fitted CP and W' are offered for W'bal; taking them never touches the FTP
        val store = RiderModelStore(kv)
        val fitted = assertNotNull(st.riderModel).fitted
        assertTrue(abs(fitted.cp!! - 260.0) <= 2.0)
        assertTrue(st.riderModel!!.offer, "Expected an offer when the fitted CP (~260 W) is above the FTP of 200 W")
        assertNull(store.inUse())
        controller.handleIntent(ProgressIntent.SetModel(st.modelSettings.copy(use = RiderModel.CpParams(fitted.cp!!.toDouble(), fitted.wprime!!.toDouble()))))
        assertEquals(fitted.cp!!.toDouble(), store.inUse()?.cp)
        assertEquals(1, athleteChanged)
        controller.state.value.let {
            assertFalse(it.riderModel!!.offer)
            assertEquals("accepted", it.riderModel!!.source)
            assertEquals(200.0, it.cycling.ftp)
        }
        controller.handleIntent(ProgressIntent.SetModel(st.modelSettings.copy(mode = "auto", use = null)))
        assertEquals(fitted.wprime!!.toDouble(), store.inUse()?.wprime)
        controller.handleIntent(ProgressIntent.SetModel(st.modelSettings))
        assertNull(store.inUse())

        // Manual wellness entry overrides hrv & adds weight while preserving Garmin rhr & sleepSeconds
        controller.handleIntent(
            ProgressIntent.SaveManualWellness(
                ManualWellnessInput(day = today, hrv = 68.0, weightKg = 73.5),
            ),
        )
        val merged = repo.wellnessDays("default").first { it.day == today }
        assertEquals(68.0, merged.hrv)
        assertEquals("manual", merged.fieldSources["hrv"])
        assertEquals(73.5, merged.weight)
        assertEquals("manual", merged.fieldSources["weight"])
        assertEquals(52.0, merged.rhr, "Untouched Garmin RHR must be preserved")
        assertEquals("garmin", merged.fieldSources["rhr"])
        assertEquals(25_200.0, merged.sleepSeconds, "Untouched Garmin sleep must be preserved")
    }
}
