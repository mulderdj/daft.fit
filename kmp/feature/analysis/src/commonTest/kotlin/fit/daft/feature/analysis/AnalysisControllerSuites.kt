package fit.daft.feature.analysis

import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitCrc
import fit.daft.fit.FitEventInput
import fit.daft.fit.FitLapInput
import fit.daft.fit.FitWorkoutInput
import fit.daft.fit.FitWorkoutIntervalInput
import fit.daft.fit.FitWorkoutStepInput
import fit.daft.fit.LocalActivity
import fit.daft.storage.db.DaftStore
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.fit.CropRide
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Summary
import fit.daft.training.history.RunPower
import fit.daft.training.model.AiNote
import fit.daft.training.model.Bike
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shared Room-backed controller test suite executed identically on
 * Desktop (`BundledSQLiteDriver`) and Android Robolectric (`AndroidSQLiteDriver`, SDK 35).
 */
object AnalysisControllerSuites {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val tz = TimeZone.UTC
    private const val BASE_START_MS = 1_766_000_000_000L // 2025-12-17T19:33:20Z

    private class FakeKvStore(initial: Map<String, String> = emptyMap()) : KeyValueStore {
        private val map = initial.toMutableMap()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    /** Builds a 360 s outdoor cycling FIT with GPS, laps, workout, climb, power, HR, cadence, SmO2, CoreTemp. */
    private fun buildCyclingFitBytes(durationSec: Int = 360, ftp: Double = 250.0): ByteArray {
        val records = ArrayList<FitActivityItem>(durationSec)
        var alt = 100.0
        var dist = 0.0
        for (t in 0 until durationSec) {
            val isWork = t in 60..179 || t in 210..329
            val power = if (isWork) 280.0 else 150.0
            val hr = if (isWork) 168.0 + (t % 5) else 132.0
            val cad = if (isWork) 92.0 else 80.0
            val speed = if (t in 100..260) 4.8 else 8.5
            dist += speed
            // Steady 6.5% climb between t = 100..260 (> 500 m, > 25 m gain, > 3% grade)
            if (t in 100..260) alt += 0.35
            val lat = 45.0000 + t * 0.00005
            val lon = 6.0000 + sin(t * 0.01) * 0.0005
            records.add(
                FitActivityItem.Record(
                    timestamp = BASE_START_MS + t * 1000L,
                    positionLat = lat,
                    positionLong = lon,
                    altitude = alt,
                    grade = if (t in 100..260) 6.5 else 0.0,
                    heartRate = hr,
                    cadence = cad,
                    power = power,
                    speed = speed,
                    distance = dist,
                    saturatedHemoglobinPercent = 65.0 + (t % 7),
                    coreTemperature = 37.8 + (t * 0.001),
                ),
            )
        }
        val laps = listOf(
            FitLapInput(startTime = BASE_START_MS, timestamp = BASE_START_MS + 60_000L, lapTrigger = "manual"),
            FitLapInput(startTime = BASE_START_MS + 60_000L, timestamp = BASE_START_MS + 180_000L, lapTrigger = "manual"),
            FitLapInput(startTime = BASE_START_MS + 180_000L, timestamp = BASE_START_MS + 210_000L, lapTrigger = "manual"),
            FitLapInput(startTime = BASE_START_MS + 210_000L, timestamp = BASE_START_MS + 330_000L, lapTrigger = "manual"),
            FitLapInput(startTime = BASE_START_MS + 330_000L, timestamp = BASE_START_MS + (durationSec - 1) * 1000L, lapTrigger = "manual"),
        )
        val events = listOf(
            FitEventInput(timestamp = BASE_START_MS, event = "timer", eventType = "start", startTime = BASE_START_MS),
            FitEventInput(timestamp = BASE_START_MS + (durationSec - 1) * 1000L, event = "timer", eventType = "stop_all"),
        )
        val workout = FitWorkoutInput(
            name = "Threshold 2x2",
            intervals = listOf(
                FitWorkoutIntervalInput(duration = 60.0, steps = listOf(FitWorkoutStepInput(duration = 60.0, power = 150.0))),
                FitWorkoutIntervalInput(duration = 120.0, steps = listOf(FitWorkoutStepInput(duration = 120.0, power = 280.0))),
                FitWorkoutIntervalInput(duration = 30.0, steps = listOf(FitWorkoutStepInput(duration = 30.0, power = 150.0))),
                FitWorkoutIntervalInput(duration = 120.0, steps = listOf(FitWorkoutStepInput(duration = 120.0, power = 280.0))),
                FitWorkoutIntervalInput(duration = 30.0, steps = listOf(FitWorkoutStepInput(duration = 30.0, power = 150.0))),
            ),
        )
        return LocalActivity.encode(
            FitActivityInput(
                records = records,
                laps = laps,
                events = events,
                ftp = ftp,
                workout = workout,
                workoutRan = true,
                sport = "cycling",
                subSport = "road",
                fallbackNowMs = BASE_START_MS + (durationSec - 1) * 1000L,
            ),
        )
    }

    /** Builds a 1,500 s outdoor running FIT with GPS, elevation, speed, HR, cadence. */
    private fun buildRunningFitBytes(durationSec: Int = 900): ByteArray {
        val records = ArrayList<FitActivityItem>(durationSec)
        var alt = 250.0
        var dist = 0.0
        for (t in 0 until durationSec) {
            val isFast = (t % 300) in 120..210
            val speed = if (isFast) 3.8 else 3.1
            dist += speed
            if (t in 200..450) alt += 0.12
            val lat = 48.8500 + t * 0.00003
            val lon = 2.3500 + t * 0.00002
            records.add(
                FitActivityItem.Record(
                    timestamp = BASE_START_MS + t * 1000L,
                    positionLat = lat,
                    positionLong = lon,
                    altitude = alt,
                    heartRate = if (isFast) 172.0 else 148.0,
                    cadence = if (isFast) 92.0 else 86.0,
                    speed = speed,
                    distance = dist,
                    power = if (isFast) 380.0 else 318.0,
                ),
            )
        }
        val events = listOf(
            FitEventInput(timestamp = BASE_START_MS, event = "timer", eventType = "start", startTime = BASE_START_MS),
            FitEventInput(timestamp = BASE_START_MS + (durationSec - 1) * 1000L, event = "timer", eventType = "stop_all"),
        )
        return LocalActivity.encode(
            FitActivityInput(
                records = records,
                laps = listOf(FitLapInput(startTime = BASE_START_MS, timestamp = BASE_START_MS + (durationSec - 1) * 1000L)),
                events = events,
                ftp = 250.0,
                sport = "running",
                subSport = "street",
                fallbackNowMs = BASE_START_MS + (durationSec - 1) * 1000L,
            ),
        )
    }

    private suspend fun seedBikeAndShoe(store: DaftStore) {
        val bike = Bike(id = "bike_1", name = "Road Aero", isDefault = true)
        val bike2 = Bike(id = "bike_2", name = "Gravel Rig")
        val shoe = Shoe(id = "shoe_1", name = "Tempo Racer", isDefault = true)
        store.put(DaftStore.STORE_BIKES, json.encodeToJsonElement(bike).jsonObject)
        store.put(DaftStore.STORE_BIKES, json.encodeToJsonElement(bike2).jsonObject)
        store.put(DaftStore.STORE_SHOES, json.encodeToJsonElement(shoe).jsonObject)
    }

    private suspend fun seedOwnRide(
        store: DaftStore,
        id: String,
        fitBytes: ByteArray,
        name: String,
        aiNotes: List<AiNote> = emptyList(),
        bikeId: String? = null,
        shoeId: String? = null,
        ftp: Double = 250.0,
    ): RideSummary {
        val decoded = FitRecords.readRide(fitBytes)
        val base = Summary.rideSummary(
            samples = decoded.samples,
            id = id,
            start = decoded.start ?: BASE_START_MS,
            name = name,
            ftp = ftp,
            weight = 75.0,
            distance = decoded.distance,
            sport = decoded.sport ?: "cycling",
            subSport = decoded.subSport,
            timeZone = tz,
        ).copy(
            hasFit = true,
            aiNotes = aiNotes,
            bikeId = bikeId,
            shoeId = shoeId,
        )
        val actObj = JsonObject(
            mapOf(
                "id" to JsonPrimitive(id),
                "name" to JsonPrimitive(name),
                "createdAt" to JsonPrimitive(base.start),
                "size" to JsonPrimitive(fitBytes.size.toLong()),
            ),
        )
        store.put(DaftStore.STORE_ACTIVITY, actObj, fitBlob = fitBytes)
        store.put(DaftStore.STORE_RIDE_SUMMARIES, json.encodeToJsonElement(base).jsonObject)
        return base
    }

    suspend fun runCyclingAnalysisAndIntervalChoiceTest(store: DaftStore) {
        seedBikeAndShoe(store)
        val bytes = buildCyclingFitBytes()
        seedOwnRide(store, "ride_cycle_1", bytes, "Alpine Threshold")
        val kv = FakeKvStore(mapOf(AnalysisController.FTP_KV_KEY to "250"))

        val controller = AnalysisController(store, kv, tz)
        controller.load("ride_cycle_1")
        val s = controller.state.value

        assertFalse(s.isLoading)
        assertNull(s.errorMessage)
        assertTrue(s.hasSamples)
        assertTrue(s.hasGps)
        assertTrue(s.hasRawFit)
        assertFalse(s.isRun)
        assertTrue(s.canCrop)
        assertTrue(s.hasSmo2)
        assertTrue(s.hasCoreTemp)
        val analysis = assertNotNull(s.rideAnalysis)
        assertTrue(analysis.hasPower)
        assertTrue(analysis.climbs.isNotEmpty(), "Expected climb detection on 6.5% hill")
        assertTrue(analysis.intervals.isNotEmpty(), "Expected intervals")

        // Verify parity against direct RideAnalysis.analyseRide call
        val decoded = FitRecords.readRide(bytes)
        val direct = RideAnalysis.analyseRide(
            samples = decoded.samples,
            pauses = decoded.pauses,
            laps = decoded.laps,
            workout = decoded.workout,
            ftp = 250.0,
            weight = 75.0,
        )
        assertEquals(direct.np, analysis.np)
        assertEquals(direct.powerZones?.map { it.seconds }, analysis.powerZones?.map { it.seconds })

        // Verify switching & persisting interval mode across reload
        controller.handle(AnalysisIntent.SelectIntervalMode(IntervalMode.LAPS))
        assertEquals(IntervalMode.LAPS, controller.state.value.intervalChoice)
        assertEquals("laps", controller.state.value.activeIntervalSource)

        val reloaded = AnalysisController(store, kv, tz)
        reloaded.load("ride_cycle_1")
        assertEquals(IntervalMode.LAPS, reloaded.state.value.intervalChoice)
        assertEquals("laps", reloaded.state.value.activeIntervalSource)

        // Your own: from what is there, two taps on the chart add one, × takes one away. Kept as the web app keeps it.
        reloaded.handle(AnalysisIntent.SelectIntervalMode(IntervalMode.NONE))
        assertTrue(reloaded.state.value.rideAnalysis!!.intervals.isEmpty())
        reloaded.handle(AnalysisIntent.SelectIntervalMode(IntervalMode.MINE))
        reloaded.handle(AnalysisIntent.ToggleIntervalEditing)
        reloaded.handle(AnalysisIntent.TapChart(60))
        assertEquals(60, reloaded.state.value.markedStart)
        reloaded.handle(AnalysisIntent.TapChart(20))
        reloaded.handle(AnalysisIntent.TapChart(100))
        reloaded.handle(AnalysisIntent.TapChart(102))
        assertEquals(listOf(20 to 61), reloaded.state.value.rideAnalysis!!.intervals.map { it.interval.start to it.interval.end }, "2 s is a slip, not an interval")
        assertEquals(
            """{"mode":"mine","intervals":[{"start":20,"end":61}]}""",
            store.get(DaftStore.STORE_RIDE_INTERVALS, "ride_cycle_1")!!["choice"].toString(),
        )
        reloaded.handle(AnalysisIntent.ToggleIntervalEditing)
        reloaded.handle(AnalysisIntent.TapChart(30))
        assertEquals(0, reloaded.state.value.expandedIntervalIndex, "a tap on the chart opens the interval there")
        controller.load("ride_cycle_1")
        assertEquals(IntervalMode.MINE, controller.state.value.intervalChoice)
        assertEquals(1, controller.state.value.rideAnalysis!!.intervals.size)
        controller.handle(AnalysisIntent.RemoveInterval(0))
        assertTrue(controller.state.value.rideAnalysis!!.intervals.isEmpty())
        controller.handle(AnalysisIntent.SelectIntervalMode(IntervalMode.AUTO))
        assertEquals(analysis.intervalSource, controller.state.value.activeIntervalSource)
    }

    suspend fun runRunningAnalysisTest(store: DaftStore) {
        seedBikeAndShoe(store)
        val bytes = buildRunningFitBytes()
        seedOwnRide(store, "ride_run_1", bytes, "River Tempo Run", shoeId = "shoe_1")
        val kv = FakeKvStore(mapOf(AnalysisController.RUNNING_PACE_KV_KEY to "250", AnalysisController.FTP_KV_KEY to "250"))

        val controller = AnalysisController(store, kv, tz)
        controller.load("ride_run_1")
        val s = controller.state.value

        assertFalse(s.isLoading)
        assertNull(s.errorMessage)
        assertTrue(s.isRun)
        assertTrue(s.hasSamples)
        assertTrue(s.hasGps)
        val run = assertNotNull(s.runAnalysis)
        assertNotNull(run.pace)
        assertNotNull(run.avgPower)
        // The watch's power isn't measured against the bike's FTP.
        val cards = assertNotNull(s.rideAnalysis)
        assertNull(cards.powerZones)
        assertTrue(cards.bests.isEmpty())
        assertNull(s.runPowerThreshold)
        // With a running threshold power of one's own, it is measured against that.
        val typed = AnalysisController(store, FakeKvStore(mapOf(RunPower.KEY to "300", AnalysisController.FTP_KV_KEY to "150")), tz)
        typed.load("ride_run_1")
        assertEquals(RunPower.Threshold(300, RunPower.Source.TYPED), typed.state.value.runPowerThreshold)
        assertEquals(5, assertNotNull(typed.state.value.rideAnalysis?.powerZones).size)
        assertNotNull(run.gapPace)
        assertTrue(run.splits.isNotEmpty(), "Expected km splits")
        assertTrue(s.runThirds.size == 3, "Expected thirds summary")
        assertTrue(s.runDynamicsByGrade.isNotEmpty(), "Expected dynamics by grade")
        assertTrue(s.seriesToggles.gap, "GAP toggle should default ON for runs")
        assertEquals("shoe_1", s.assignedShoeId)
    }

    suspend fun runAtomicCropTest(store: DaftStore) {
        seedBikeAndShoe(store)
        val bytes = buildCyclingFitBytes(durationSec = 360)
        val initialNotes = listOf(AiNote(id = "ai-1", at = BASE_START_MS, text = "Consistent pacing."))
        seedOwnRide(
            store,
            "ride_crop_1",
            bytes,
            "Crop Me",
            aiNotes = initialNotes,
            bikeId = "bike_1",
        )
        // Seed a stale interval choice row so we verify atomic invalidation on crop
        store.put(
            DaftStore.STORE_RIDE_INTERVALS,
            JsonObject(mapOf("id" to JsonPrimitive("ride_crop_1"), "choice" to JsonPrimitive("laps"))),
        )
        val kv = FakeKvStore()
        val controller = AnalysisController(store, kv, tz)
        controller.load("ride_crop_1")
        controller.handle(AnalysisIntent.SaveRiderNotes("Pre-crop note"))
        controller.handle(AnalysisIntent.SetRpe(7))

        // Attempt invalid crop < 60 s (10..50 = 40 s)
        controller.handle(AnalysisIntent.OpenCropDialog)
        assertTrue(controller.state.value.crop.isOpen)
        controller.handle(AnalysisIntent.UpdateCropBounds(10, 50))
        assertNotNull(controller.state.value.crop.validationError)
        assertFalse(controller.state.value.crop.isValid)
        controller.handle(AnalysisIntent.ConfirmApplyCrop)
        // Verify Room was NOT modified
        val unchangedBlob = store.getActivityFitBlob("ride_crop_1")
        assertEquals(bytes.size, unchangedBlob?.size)
        assertNotNull(store.get(DaftStore.STORE_RIDE_INTERVALS, "ride_crop_1"))

        // Apply valid crop 60..240 (180 s)
        controller.handle(AnalysisIntent.UpdateCropBounds(60, 240))
        assertNull(controller.state.value.crop.validationError)
        assertTrue(controller.state.value.crop.isValid)
        controller.handle(AnalysisIntent.RequestCropConfirm)
        assertTrue(controller.state.value.crop.confirmingOverwrite)
        controller.handle(AnalysisIntent.ConfirmApplyCrop)

        val croppedBlob = assertNotNull(store.getActivityFitBlob("ride_crop_1"))
        assertTrue(FitCrc.checkIntegrity(croppedBlob), "Cropped FIT must pass CRC-16 integrity")
        assertTrue(croppedBlob.size < bytes.size, "Cropped FIT should be smaller")

        val after = controller.state.value
        assertFalse(after.crop.isOpen)
        val newDur = after.summary!!.duration
        assertTrue(abs(newDur - 181.0) <= 2.0, "Expected ~181 s cropped duration, got $newDur")
        assertNull(store.get(DaftStore.STORE_RIDE_INTERVALS, "ride_crop_1"), "Cached intervals must be cleared on crop")
        assertEquals("Pre-crop note", after.riderNotes)
        assertEquals(initialNotes, after.aiNotes)
        assertEquals("bike_1", after.assignedBikeId)
        assertEquals(7, after.rpe)
        assertTrue(CropRide.CROP_MIN_S == 60)

        // A second crop still goes back to the first recording, and the rider's own notes and gear stay.
        assertTrue(after.canUndoCrop)
        controller.handle(AnalysisIntent.OpenCropDialog)
        controller.handle(AnalysisIntent.UpdateCropBounds(0, 90))
        controller.handle(AnalysisIntent.RequestCropConfirm)
        controller.handle(AnalysisIntent.ConfirmApplyCrop)
        assertTrue(store.getActivityFitBlob("ride_crop_1")!!.size < croppedBlob.size)
        controller.handle(AnalysisIntent.UndoCrop)
        assertTrue(bytes.contentEquals(store.getActivityFitBlob("ride_crop_1")!!), "Undo brings the recording back")
        val whole = controller.state.value
        assertFalse(whole.canUndoCrop)
        assertTrue(whole.summary!!.duration > newDur)
        assertEquals("Pre-crop note", whole.riderNotes)
        assertEquals("bike_1", whole.assignedBikeId)
    }

    suspend fun runRatingsNotesAndGearPreserveAiNotesTest(store: DaftStore) {
        seedBikeAndShoe(store)
        val aiNotes = listOf(
            AiNote(id = "ai-10", at = BASE_START_MS, text = "Strong threshold execution."),
            AiNote(id = "ai-11", at = BASE_START_MS + 1000L, text = "Low aerobic decoupling."),
        )
        val bytes = buildCyclingFitBytes()
        seedOwnRide(store, "ride_notes_1", bytes, "Notes Test", aiNotes = aiNotes, bikeId = "bike_1")
        val kv = FakeKvStore()
        val controller = AnalysisController(store, kv, tz)
        controller.load("ride_notes_1")

        controller.handle(AnalysisIntent.SetRpe(8))
        controller.handle(AnalysisIntent.SetFeelRating(4))
        controller.handle(AnalysisIntent.SaveRiderNotes("Felt great on the final climb."))
        controller.handle(AnalysisIntent.AssignBike("bike_2"))

        val reloaded = AnalysisController(store, kv, tz)
        reloaded.load("ride_notes_1")
        val s = reloaded.state.value
        assertEquals(8, s.rpe)
        assertEquals(4, s.feelRating)
        assertEquals("Felt great on the final climb.", s.riderNotes)
        assertEquals(aiNotes, s.aiNotes, "Saving rider notes must never erase or modify AI notes")
        assertEquals("bike_2", s.assignedBikeId)
        reloaded.handle(AnalysisIntent.RemoveAiNote("ai-10"))
        reloaded.load("ride_notes_1")
        assertEquals(listOf("ai-11"), reloaded.state.value.aiNotes.map { it.id })
        assertEquals("bike_2", RoomTrainingHistoryRepository(store).chosenGear(RoomTrainingHistoryRepository.BIKE)["ride_notes_1"])

        // Shoe reassignment test on a running summary
        val runSummary = RideSummary(
            id = "run_gear_1",
            day = "2025-12-18",
            start = BASE_START_MS + 86_400_000L,
            name = "Shoe Check",
            sport = "running",
            duration = 1800.0,
            distance = 6000.0,
        )
        store.put(DaftStore.STORE_RIDE_SUMMARIES, json.encodeToJsonElement(runSummary).jsonObject)
        reloaded.load("run_gear_1")
        reloaded.handle(AnalysisIntent.AssignShoe("shoe_1"))
        val checkRun = AnalysisController(store, kv, tz)
        checkRun.load("run_gear_1")
        assertEquals("shoe_1", checkRun.state.value.assignedShoeId)
    }

    /**
     * A Garmin activity keeps its .fit under its own id: the page must show it (it used to read
     * the file only for own rides). One imported without it gets the file when opened.
     */
    suspend fun runExternalRideFileTest(store: DaftStore) {
        val bytes = buildCyclingFitBytes()
        // Stored like GarminConnector does: summary in externalRides, file in activity.
        val own = seedOwnRide(store, "garmin-1", bytes, "Garmin ride")
        store.remove(DaftStore.STORE_RIDE_SUMMARIES, "garmin-1")
        store.put(DaftStore.STORE_EXTERNAL_RIDES, json.encodeToJsonElement(own.copy(source = "garmin")).jsonObject)
        val controller = AnalysisController(store, FakeKvStore(), tz)
        controller.load("garmin-1")
        assertTrue(controller.state.value.isExternal)
        assertTrue(controller.state.value.hasSamples, "A Garmin ride with its .fit stored must show map and charts")
        assertTrue(controller.state.value.hasGps)

        // Imported without its file: opening it asks for the file once, then shows it.
        store.put(DaftStore.STORE_EXTERNAL_RIDES, json.encodeToJsonElement(own.copy(id = "garmin-2", start = own.start + 86_400_000L, source = "garmin", hasFit = false)).jsonObject)
        var asked = 0
        controller.fileFetcher = { id ->
            asked += 1
            store.put(DaftStore.STORE_ACTIVITY, JsonObject(mapOf("id" to JsonPrimitive(id))), fitBlob = bytes)
            RideFileResult(stored = true)
        }
        controller.load("garmin-2")
        assertEquals(1, asked)
        assertTrue(controller.state.value.hasSamples)

        // A file Garmin doesn't have: one ask, then the reason on the page.
        store.put(DaftStore.STORE_EXTERNAL_RIDES, json.encodeToJsonElement(own.copy(id = "garmin-3", start = own.start + 2 * 86_400_000L, source = "garmin", hasFit = false)).jsonObject)
        controller.fileFetcher = { asked += 1; RideFileResult(stored = false, problem = "Garmin sent no file (HTTP 404)") }
        controller.load("garmin-3")
        controller.load("garmin-3")
        assertEquals(2, asked)
        assertFalse(controller.state.value.hasSamples)
        assertEquals("No activity file: Garmin sent no file (HTTP 404)", controller.state.value.statusMessage)

        // An intervals.icu copy merged with a Garmin copy: Garmin's file first, then intervals.icu's.
        val day5 = own.start + 5 * 86_400_000L
        store.put(DaftStore.STORE_EXTERNAL_RIDES, json.encodeToJsonElement(own.copy(id = "icu-9", start = day5, source = "intervals", hasFit = false)).jsonObject)
        store.put(DaftStore.STORE_EXTERNAL_RIDES, json.encodeToJsonElement(own.copy(id = "garmin-9", start = day5, source = "garmin", hasFit = false)).jsonObject)
        val tried = mutableListOf<String>()
        controller.fileFetcher = { id ->
            tried += id
            if (id.startsWith("icu-")) {
                store.put(DaftStore.STORE_ACTIVITY, JsonObject(mapOf("id" to JsonPrimitive(id))), fitBlob = bytes)
                RideFileResult(stored = true)
            } else {
                RideFileResult(stored = false, problem = "Garmin sent no file (HTTP 404)")
            }
        }
        controller.load("icu-9")
        assertEquals(listOf("garmin-9", "icu-9"), tried)
        assertTrue(controller.state.value.hasSamples, "The file of a merged copy shows on the ride")
        // Opened by the other copy's id: the stored file is found, nothing is asked again.
        controller.load("garmin-9")
        assertEquals(2, tried.size)
        assertTrue(controller.state.value.hasSamples)

        // No threshold of the rider's own: Garmin's threshold for the sport gives the heart rate zones.
        assertNull(controller.state.value.rideAnalysis?.hrZones)
        val withGarmin = AnalysisController(
            store,
            FakeKvStore(mapOf(AnalysisController.GARMIN_LTHR_KV_KEY to """{"cycling":165,"running":175}""")),
            tz,
        )
        withGarmin.load("garmin-1")
        assertEquals(5, withGarmin.state.value.rideAnalysis?.hrZones?.size)
    }

    suspend fun runSummaryOnlyRideTest(store: DaftStore) {
        seedBikeAndShoe(store)
        val summary = RideSummary(
            id = "ride_summary_only",
            day = "2025-12-16",
            start = BASE_START_MS - 86_400_000L,
            name = "Trimmed Ride",
            sport = "cycling",
            duration = 3600.0,
            avgPower = 210.0,
            np = 225.0,
            tss = 68.0,
            kj = 756.0,
            best = mapOf(5 to 680.0, 60 to 410.0, 300 to 310.0, 1200 to 260.0),
            aiNotes = listOf(AiNote("ai-trim", BASE_START_MS, "Summary-only AI note.")),
        )
        store.put(DaftStore.STORE_RIDE_SUMMARIES, json.encodeToJsonElement(summary).jsonObject)

        val controller = AnalysisController(store, FakeKvStore(), tz)
        controller.load("ride_summary_only")
        val s = controller.state.value

        assertFalse(s.isLoading)
        assertNull(s.errorMessage)
        assertFalse(s.hasSamples)
        assertFalse(s.hasGps)
        assertFalse(s.hasRawFit)
        assertFalse(s.canCrop)
        assertTrue(s.rideCurve.isNotEmpty())
        assertEquals("Summary-only AI note.", s.aiNotes.single().text)

        controller.handle(AnalysisIntent.OpenCropDialog)
        assertFalse(controller.state.value.crop.isOpen)
        controller.handle(AnalysisIntent.SaveRiderNotes("Still editable without FIT blob"))
        assertEquals("Still editable without FIT blob", controller.state.value.riderNotes)
    }

    suspend fun runCursorSyncAndZoomClampingTest(store: DaftStore) {
        seedBikeAndShoe(store)
        val bytes = buildCyclingFitBytes(durationSec = 360)
        seedOwnRide(store, "ride_zoom_1", bytes, "Zoom Sync Ride")

        val controller = AnalysisController(store, FakeKvStore(), tz)
        controller.load("ride_zoom_1")
        val n = controller.state.value.samples.size
        assertTrue(n > 100)

        // Toggle interval 1 (work rep)
        controller.handle(AnalysisIntent.ToggleIntervalExpanded(1))
        assertEquals(1, controller.state.value.expandedIntervalIndex)
        assertTrue(controller.viewportState.zoom > 1.0f, "Expected viewport to zoom into interval")
        val vis = controller.viewportState.visibleRange(n)
        assertTrue(vis.first >= 0 && vis.last < n, "Visible range must stay inside 0 until n")
        assertNotNull(controller.cursorState.activeIndex)
        assertNotNull(controller.state.value.selectedRange)

        // Out-of-bounds focusRange clamps safely
        controller.focusRange(-50, n + 200)
        val clampedRange = assertNotNull(controller.state.value.selectedRange)
        assertEquals(0, clampedRange.startIndex)
        assertEquals(n - 1, clampedRange.endIndex)
        assertEquals(1.0f, controller.viewportState.zoom)

        // Partial range clamps end cleanly
        controller.focusRange(50, n + 500)
        val partial = assertNotNull(controller.state.value.selectedRange)
        assertEquals(50, partial.startIndex)
        assertEquals(n - 1, partial.endIndex)
        assertTrue(controller.viewportState.zoom > 1.0f)

        controller.handle(AnalysisIntent.ClearRangeSelection)
        assertEquals(1.0f, controller.viewportState.zoom)
        assertNull(controller.state.value.selectedRange)
        assertNull(controller.state.value.expandedIntervalIndex)
    }
}
