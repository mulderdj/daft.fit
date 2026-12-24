package fit.daft.training

import fit.daft.training.analysis.Climbs
import fit.daft.training.analysis.GpsKalman
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.Intervals
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RideWorkout
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.analysis.RunInsights
import fit.daft.training.analysis.RunIntervals
import fit.daft.training.fit.CropRide
import fit.daft.training.fit.EventRouteCodec
import fit.daft.training.fit.FitRecords
import fit.daft.training.fit.FitWorkout
import fit.daft.training.history.Gear
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Load
import fit.daft.training.history.LoadSources
import fit.daft.training.history.Merge
import fit.daft.training.history.PersonalBests
import fit.daft.training.history.Plan
import fit.daft.training.history.Progress
import fit.daft.training.history.Readiness
import fit.daft.training.history.RiderModel
import fit.daft.training.history.RunningProgress
import fit.daft.training.history.Season
import fit.daft.training.history.Summary
import fit.daft.training.history.ThresholdHistory
import fit.daft.training.history.Wellness
import fit.daft.training.model.TrainingStrings
import fit.daft.training.model.Bike
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.RunningDynamics
import fit.daft.training.model.Shoe
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import fit.daft.training.model.ThresholdValues
import fit.daft.training.model.TrackCoord
import fit.daft.training.model.WellnessDay
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class TrainingGoldenParityTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val root: JsonObject by lazy {
        json.parseToJsonElement(loadTrainingFixtureText("training-and-analysis.json")).jsonObject
    }

    private fun assertClose(expected: Double, actual: Double, tol: Double = 1e-9, label: String = "") {
        assertTrue(
            abs(expected - actual) <= tol,
            "Mismatch${if (label.isNotEmpty()) " [$label]" else ""}: expected=$expected, actual=$actual, diff=${abs(expected - actual)}",
        )
    }

    private fun JsonElement?.dblOrNull(): Double? =
        if (this == null || this is JsonNull) null else jsonPrimitive.doubleOrNull

    private fun JsonElement?.intOrNull(): Int? =
        if (this == null || this is JsonNull) null else jsonPrimitive.intOrNull

    private fun JsonElement?.strOrNull(): String? =
        if (this == null || this is JsonNull) null else jsonPrimitive.content

    private fun parseSample(obj: JsonObject): RideSample = RideSample(
        power = obj["power"].dblOrNull(),
        heartRate = obj["heartRate"].dblOrNull(),
        cadence = obj["cadence"].dblOrNull(),
        speed = obj["speed"].dblOrNull(),
        distance = obj["distance"].dblOrNull(),
        altitude = obj["altitude"].dblOrNull(),
        grade = obj["grade"].dblOrNull(),
        lat = obj["lat"].dblOrNull(),
        lon = obj["lon"].dblOrNull(),
        target = obj["target"].dblOrNull(),
        stanceTime = obj["stanceTime"].dblOrNull(),
        verticalOscillation = obj["verticalOscillation"].dblOrNull(),
        stepLength = obj["stepLength"].dblOrNull(),
        verticalRatio = obj["verticalRatio"].dblOrNull(),
        stanceTimeBalance = obj["stanceTimeBalance"].dblOrNull(),
        leftRightBalance = obj["leftRightBalance"].dblOrNull(),
        smo2 = obj["smo2"].dblOrNull(),
        thb = obj["thb"].dblOrNull(),
        coreTemperature = obj["coreTemperature"].dblOrNull(),
        temperature = obj["temperature"].dblOrNull(),
        respirationRate = obj["respirationRate"].dblOrNull(),
    )

    private fun parseSummary(obj: JsonObject): RideSummary {
        val bestMap = (obj["best"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
            val sec = k.toIntOrNull() ?: return@mapNotNull null
            val w = v.dblOrNull() ?: return@mapNotNull null
            sec to w
        }?.toMap().orEmpty()
        val bestGap = (obj["bestGap"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
            val sec = k.toIntOrNull() ?: return@mapNotNull null
            val w = v.dblOrNull() ?: return@mapNotNull null
            sec to w
        }?.toMap().orEmpty()
        val bestEfforts = (obj["bestEfforts"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
            val m = k.toIntOrNull() ?: return@mapNotNull null
            val t = v.dblOrNull() ?: return@mapNotNull null
            m to t
        }?.toMap().orEmpty()
        val bestRunPower = (obj["bestRunPower"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
            val sec = k.toIntOrNull() ?: return@mapNotNull null
            val w = v.dblOrNull() ?: return@mapNotNull null
            sec to w
        }?.toMap().orEmpty()
        val dynObj = obj["dynamics"] as? JsonObject
        val dyn = dynObj?.let {
            RunningDynamics(
                cadence = it["cadence"].dblOrNull(),
                stanceTime = it["stanceTime"].dblOrNull(),
                verticalOscillation = it["verticalOscillation"].dblOrNull(),
                stepLength = it["stepLength"].dblOrNull(),
                verticalRatio = it["verticalRatio"].dblOrNull(),
                stanceTimeBalance = it["stanceTimeBalance"].dblOrNull(),
            )
        }
        return RideSummary(
            id = obj["id"]!!.jsonPrimitive.content,
            day = obj["day"].strOrNull().orEmpty(),
            start = obj["start"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long ?: 0L,
            name = obj["name"].strOrNull(),
            workoutId = obj["workoutId"].strOrNull(),
            sport = obj["sport"].strOrNull() ?: "cycling",
            subSport = obj["subSport"].strOrNull(),
            source = obj["source"].strOrNull(),
            onPhone = obj["onPhone"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false,
            hasFit = obj["hasFit"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull,
            auukiRideId = obj["auukiRideId"].strOrNull(),
            hidden = obj["hidden"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false,
            duration = obj["duration"].dblOrNull() ?: 0.0,
            movingTime = obj["movingTime"].dblOrNull(),
            movingSeconds = obj["movingSeconds"].intOrNull(),
            distance = obj["distance"].dblOrNull(),
            elevationGain = obj["elevationGain"].dblOrNull(),
            avgPower = obj["avgPower"].dblOrNull(),
            maxPower = obj["maxPower"].dblOrNull(),
            np = obj["np"].dblOrNull(),
            intensity = obj["intensity"].dblOrNull(),
            vi = obj["vi"].dblOrNull(),
            tss = obj["tss"].dblOrNull(),
            kj = obj["kj"].dblOrNull(),
            avgHr = obj["avgHr"].dblOrNull(),
            maxHr = obj["maxHr"].dblOrNull(),
            avgCadence = obj["avgCadence"].dblOrNull(),
            avgSpeed = obj["avgSpeed"].dblOrNull(),
            ef = obj["ef"].dblOrNull(),
            decoupling = obj["decoupling"].dblOrNull(),
            ftp = obj["ftp"].dblOrNull(),
            weight = obj["weight"].dblOrNull(),
            lthr = obj["lthr"].intOrNull(),
            runningPace = obj["runningPace"].intOrNull(),
            gapSpeed = obj["gapSpeed"].dblOrNull(),
            ngp = obj["ngp"].dblOrNull(),
            runDecoupling = obj["runDecoupling"].dblOrNull(),
            best = bestMap,
            bestGap = bestGap,
            bestEfforts = bestEfforts,
            bestRunPower = bestRunPower,
            runPowerDevice = obj["runPowerDevice"].strOrNull(),
            dynamics = dyn,
        )
    }

    private fun parseWorkout(obj: JsonObject): SimpleWorkout {
        val metaObj = obj["meta"]?.jsonObject
        val ivs = obj["intervals"]?.jsonArray?.map { ivEl ->
            val iv = ivEl.jsonObject
            val steps = iv["steps"]?.jsonArray?.map { stEl ->
                val st = stEl.jsonObject
                SimpleWorkoutStep(
                    duration = st["duration"]!!.jsonPrimitive.double,
                    power = st["power"].dblOrNull(),
                    powerStart = st["powerStart"].dblOrNull(),
                    powerEnd = st["powerEnd"].dblOrNull(),
                    cadence = st["cadence"].dblOrNull(),
                    ramp = st["ramp"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false,
                    name = st["name"].strOrNull(),
                )
            }.orEmpty()
            SimpleWorkoutInterval(
                duration = iv["duration"].dblOrNull(),
                steps = steps,
            )
        }.orEmpty()
        return SimpleWorkout(
            meta = SimpleWorkoutMeta(
                name = metaObj?.get("name").strOrNull() ?: "Workout",
                description = metaObj?.get("description").strOrNull().orEmpty(),
            ),
            intervals = ivs,
        )
    }

    private fun parsePlan(arr: JsonArray): List<PlanEntry> = arr.map { el ->
        val obj = el.jsonObject
        val evObj = obj["event"] as? JsonObject
        PlanEntry(
            id = obj["id"]!!.jsonPrimitive.content,
            day = obj["day"]!!.jsonPrimitive.content,
            kind = obj["kind"].strOrNull(),
            workout = (obj["workout"] as? JsonObject)?.let { parseWorkout(it) },
            event = evObj?.let {
                GoalEventData(
                    name = it["name"]!!.jsonPrimitive.content,
                    priority = it["priority"]!!.jsonPrimitive.content,
                    eventType = it["eventType"].strOrNull(),
                    targetDurationS = it["targetDurationS"].intOrNull(),
                    targetTss = it["targetTss"].intOrNull(),
                    notes = it["notes"].strOrNull(),
                )
            },
            rideId = obj["rideId"].strOrNull(),
            deleted = obj["deleted"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }

    private fun parseWellness(obj: JsonObject): WellnessDay = WellnessDay(
        id = obj["id"].strOrNull(),
        rider = obj["rider"].strOrNull() ?: "default",
        day = obj["day"].strOrNull().orEmpty(),
        hrv = obj["hrv"].dblOrNull(),
        rhr = obj["rhr"].dblOrNull(),
        restingHR = obj["restingHR"].dblOrNull(),
        sleepSeconds = obj["sleepSeconds"].dblOrNull(),
        sleep = obj["sleep"].dblOrNull(),
        sleepScore = obj["sleepScore"].dblOrNull(),
        bodyBattery = obj["bodyBattery"].dblOrNull(),
        stress = obj["stress"].dblOrNull(),
        weight = obj["weight"].dblOrNull(),
    )

    // 1. fitRecords
    @Test
    fun section01_fitRecords() {
        val sec = root["fitRecords"]!!.jsonObject
        val recs = sec["inputRecords"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            FitRecords.FitRecordInput(
                timestampMs = o["timestamp"]!!.jsonPrimitive.long,
                power = o["power"].dblOrNull(),
                heartRate = o["heart_rate"].dblOrNull(),
                cadence = o["cadence"].dblOrNull(),
                speed = o["speed"].dblOrNull(),
                distance = o["distance"].dblOrNull(),
                altitude = o["altitude"].dblOrNull(),
                temperature = o["temperature"].dblOrNull(),
                leftRightBalance = o["left_right_balance"].dblOrNull(),
                stanceTime = o["stance_time"].dblOrNull(),
                verticalOscillation = o["vertical_oscillation"].dblOrNull(),
                stepLength = o["step_length"].dblOrNull(),
                verticalRatio = o["vertical_ratio"].dblOrNull(),
                stanceTimeBalance = o["stance_time_balance"].dblOrNull(),
                smo2 = o["saturated_hemoglobin_percent"].dblOrNull(),
                thb = o["total_hemoglobin_conc"].dblOrNull(),
                coreTemperature = o["core_temperature"].dblOrNull(),
                respirationRate = o["respiration_rate"].dblOrNull(),
            )
        }
        val evs = sec["inputEvents"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            FitRecords.FitEventInput(o["timestamp"]!!.jsonPrimitive.long, o["event"]!!.jsonPrimitive.content, o["event_type"]!!.jsonPrimitive.content)
        }
        val laps = sec["inputLaps"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            FitRecords.FitLapInput(o["start_time"]?.jsonPrimitive?.long, o["timestamp"]!!.jsonPrimitive.long)
        }
        val out = FitRecords.samplesFromRecords(recs, evs, laps)
        val exp = sec["samplesFromRecords"]!!.jsonObject
        assertEquals(exp["samples"]!!.jsonArray.size, out.samples.size)
        assertEquals(exp["start"]!!.jsonPrimitive.long, out.start)
        assertEquals(exp["pauses"]!!.jsonArray.size, out.pauses.size)
        assertEquals(exp["laps"]!!.jsonArray.size, out.laps.size)

        // Missing telemetry at last sample stays null (never 0)
        assertNull(out.samples.last().power)
        assertNull(out.samples.last().heartRate)
        assertNull(out.samples.last().cadence)

        // fitRoundtrip.fit decode parity
        val fitBytes = loadTrainingFixtureBytes("fit-roundtrip.fit")
        val read = FitRecords.readRide(fitBytes)
        val expWk = sec["fitRoundtripWorkout"]!!.jsonObject
        assertNotNull(read.workout)
        assertEquals(expWk["meta"]!!.jsonObject["name"]!!.jsonPrimitive.content, read.workout.meta.name)
        assertEquals(expWk["intervals"]!!.jsonArray.size, read.workout.intervals.size)

        val fitSamples = FitRecords.fitToSamples(fitBytes)
        val expSamples = sec["fitRoundtripSamples"]!!.jsonObject
        assertEquals(expSamples["samples"]!!.jsonArray.size, fitSamples.samples.size)
        assertEquals(expSamples["start"]!!.jsonPrimitive.long, fitSamples.start)

        // subSport mapping cases
        for (el in sec["subSportCases"]!!.jsonArray) {
            val c = el.jsonObject
            val inp = c["input"]!!.jsonObject
            val expected = c["result"].strOrNull()
            val actual = FitRecords.fitSubSportOf(inp["sport"].strOrNull(), inp["sub_sport"].strOrNull())
            assertEquals(expected, actual, "fitSubSportOf(${inp["sport"]}, ${inp["sub_sport"]})")
        }
    }

    // 2. fitWorkout
    @Test
    fun section02_fitWorkout() {
        val sec = root["fitWorkout"]!!.jsonObject
        val bytes = Base64.decode(sec["fitBase64"]!!.jsonPrimitive.content)
        val ftp = sec["ftp"]!!.jsonPrimitive.double
        val exp = sec["workout"]!!.jsonObject
        val actual = FitWorkout.workoutFromFit(bytes, ftp)
        assertNotNull(actual)
        assertEquals(exp["meta"]!!.jsonObject["name"]!!.jsonPrimitive.content, actual.meta.name)
        assertEquals(exp["intervals"]!!.jsonArray.size, actual.intervals.size)
        assertTrue(actual.fromFile)
    }

    // 3. analysisRide
    @Test
    fun section03_analysisRide() {
        val sec = root["analysisRide"]!!.jsonObject
        val ftp = sec["ftp"]!!.jsonPrimitive.double
        val weight = sec["weight"]!!.jsonPrimitive.double
        val wprime = sec["wprime"]!!.jsonPrimitive.double
        val cp = sec["cp"]!!.jsonPrimitive.double
        val lthr = sec["lthr"]!!.jsonPrimitive.double
        val samples = sec["samples"]!!.jsonArray.map { parseSample(it.jsonObject) }
        val pauses = sec["pauses"]!!.jsonArray.map {
            val o = it.jsonObject
            PauseRange(o["start"]!!.jsonPrimitive.int, o["end"]!!.jsonPrimitive.int)
        }
        val laps = sec["laps"]!!.jsonArray.map {
            val o = it.jsonObject
            LapRange(o["start"]!!.jsonPrimitive.int, o["end"]!!.jsonPrimitive.int)
        }
        val workout = parseWorkout(sec["plannedWorkout"]!!.jsonObject)

        val res = RideAnalysis.analyseRide(
            samples = samples,
            pauses = pauses,
            laps = laps,
            workout = workout,
            ftp = ftp,
            weight = weight,
            wprime = wprime,
            cp = cp,
            lthr = lthr,
        )
        val exp = sec["analysis"]!!.jsonObject
        assertEquals(exp["hasPower"]!!.jsonPrimitive.boolean, res.hasPower)
        assertEquals(exp["hasHr"]!!.jsonPrimitive.boolean, res.hasHr)
        assertEquals(exp["activeSeconds"]!!.jsonPrimitive.int, res.activeSeconds)
        assertEquals(exp["np"].intOrNull(), res.np)
        assertEquals(exp["avgHr"].intOrNull(), res.avgHr)
        assertNotNull(res.wbal)
        assertEquals(exp["wbal"]!!.jsonObject["min"]!!.jsonPrimitive.int, res.wbal.min)
        assertEquals(exp["wbal"]!!.jsonObject["matches"]!!.jsonArray.size, res.wbal.matches.size)
        assertNotNull(res.powerZones)
        assertEquals(exp["powerZones"]!!.jsonArray.size, res.powerZones.size)
        exp["powerZones"]!!.jsonArray.forEachIndexed { i, z ->
            assertEquals(z.jsonObject["seconds"]!!.jsonPrimitive.int, res.powerZones[i].seconds, "powerZone[$i]")
        }

        // detectIntervals
        val det = Intervals.detectIntervals(samples, ftp, pauses)
        val expDet = sec["detectedIntervals"]!!.jsonArray
        assertEquals(expDet.size, det.size)
        expDet.forEachIndexed { i, el ->
            assertEquals(el.jsonObject["kind"]!!.jsonPrimitive.content, det[i].kind)
        }

        // plannedVsActual
        val fromSteps = Intervals.intervalsFromSteps(workout, samples, ftp, pauses, laps)
        val pva = RideAnalysis.plannedVsActual(fromSteps, samples)
        assertEquals(sec["plannedVsActual"]!!.jsonArray.size, pva.size)

        // rideWorkout lookup
        val wk = RideWorkout.rideWorkout(
            RideSummary(id = "sum-1", day = "2026-04-10", workoutId = "wk-1"),
            entries = listOf(PlanEntry(id = "pe-1", day = "2026-04-10", rideId = "sum-1", workout = workout)),
        )
        assertEquals(workout.meta.name, wk?.meta?.name)

        // Climbs
        val climbSamples = sec["climbSamples"]!!.jsonArray.map { parseSample(it.jsonObject) }
        val climbs = Climbs.detectClimbs(climbSamples)
        assertEquals(sec["climbs"]!!.jsonArray.size, climbs.size)
        if (climbs.isNotEmpty()) {
            val ec = sec["climbs"]!!.jsonArray[0].jsonObject
            assertEquals(ec["category"].strOrNull(), climbs[0].category)
        }
        for (el in sec["categoryChecks"]!!.jsonArray) {
            val c = el.jsonObject
            assertEquals(
                c["result"].strOrNull(),
                Climbs.categoryOf(c["lengthM"]!!.jsonPrimitive.double, c["gradePct"]!!.jsonPrimitive.double),
            )
        }
    }

    // 4. analysisRun
    @Test
    fun section04_analysisRun() {
        val sec = root["analysisRun"]!!.jsonObject
        for (el in sec["gapFactors"]!!.jsonArray) {
            val c = el.jsonObject
            assertClose(
                c["factor"]!!.jsonPrimitive.double,
                RunAnalysis.gapFactor(c["grade"]!!.jsonPrimitive.double),
                label = "gapFactor(${c["grade"]})",
            )
        }
        val samples = sec["inputSamples"]!!.jsonArray.map { parseSample(it.jsonObject) }
        val thrSpeed = 1000.0 / sec["thresholdPace"]!!.jsonPrimitive.double
        val res = RunAnalysis.analyseRun(samples, pauses = emptyList(), thresholdSpeed = thrSpeed)
        val exp = sec["analysis"]!!.jsonObject
        assertEquals(exp["movingSeconds"]!!.jsonPrimitive.int, res.movingSeconds)
        assertEquals(exp["distance"]!!.jsonPrimitive.int, res.distance)
        assertClose(exp["ngp"]!!.jsonPrimitive.double, res.ngp!!, tol = 1e-9, label = "run.ngp")
        assertNotNull(res.rtss)
        assertEquals(exp["splits"]!!.jsonArray.size, res.splits.size)
        assertEquals(exp["mileSplits"]!!.jsonArray.size, res.mileSplits.size)

        // run-intervals
        val detected = RunIntervals.detectRunIntervals(res.series.gap, emptyList(), samples.map { it.heartRate }, res.series.speed)
        assertTrue(detected.isNotEmpty(), "Expected detected run intervals")
        val sets = RunIntervals.groupSets(detected, samples)
        assertEquals(sec["groupedSets"]!!.jsonArray.size, sets.size)

        val laps = sec["laps"]!!.jsonArray.map {
            val o = it.jsonObject
            LapRange(o["start"]!!.jsonPrimitive.int, o["end"]!!.jsonPrimitive.int)
        }
        val classified = RunIntervals.classifyLaps(RunIntervals.pressedLaps(laps, samples), res.series.gap)
        assertEquals(sec["classifiedLaps"]!!.jsonArray.size, classified.size)

        // run-insights
        val curve = RunInsights.runPaceCurve(res)
        assertTrue(curve.isNotEmpty())
        val dyn = RunInsights.dynamicsByGrade(samples, res)
        assertEquals(3, dyn.size)
        val thirds = RunInsights.thirds(samples, res)
        assertEquals(3, thirds.size)
    }

    // 5. gpsKalman
    @Test
    fun section05_gpsKalman() {
        val sec = root["gpsKalman"]!!.jsonObject
        val refLat = sec["refLat"]!!.jsonPrimitive.double
        val refLon = sec["refLon"]!!.jsonPrimitive.double
        val inp = sec["enuInput"]!!.jsonObject
        val enu = GpsKalman.latLonToEnu(inp["lat"]!!.jsonPrimitive.double, inp["lon"]!!.jsonPrimitive.double, refLat, refLon)
        val expEnu = sec["enuPoint"]!!.jsonObject
        assertClose(expEnu["x"]!!.jsonPrimitive.double, enu.x, label = "enu.x")
        assertClose(expEnu["y"]!!.jsonPrimitive.double, enu.y, label = "enu.y")
        val rt = GpsKalman.enuToLatLon(enu.x, enu.y, refLat, refLon)
        val expRt = sec["roundtripLatLon"]!!.jsonObject
        assertClose(expRt["lat"]!!.jsonPrimitive.double, rt.lat, label = "rt.lat")
        assertClose(expRt["lon"]!!.jsonPrimitive.double, rt.lon, label = "rt.lon")

        val noisy = sec["noisySeries"]!!.jsonArray.map { it.dblOrNull() }
        val despiked = GpsKalman.despikeHampel(noisy, halfWindow = 2, minDelta = 8.0, thresholdSigma = 3.0)
        val expDespiked = sec["despiked"]!!.jsonArray
        assertEquals(expDespiked.size, despiked.size)
        expDespiked.forEachIndexed { i, el ->
            val e = el.dblOrNull()
            val a = despiked[i]
            if (e == null) assertNull(a) else assertClose(e, a!!, label = "despiked[$i]")
        }

        val rts = GpsKalman.smoothScalarRTS(noisy, dt = 1.0, hampel = true, hampelHalf = 2, hampelMinDelta = 8.0, hampelSigma = 3.0, processNoise = 0.04, measNoise = 1.2)
        val expRts = sec["rtsSmoothed"]!!.jsonArray
        assertEquals(expRts.size, rts.size)
        expRts.forEachIndexed { i, el ->
            val e = el.dblOrNull()
            val a = rts[i]
            if (e == null) assertNull(a) else assertClose(e, a!!, label = "rts[$i]")
        }

        val trackPts = sec["trackPts"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            GpsKalman.TrackInputPoint(o["tMs"]!!.jsonPrimitive.long, o["lat"]!!.jsonPrimitive.double, o["lon"]!!.jsonPrimitive.double)
        }
        val smoothed = GpsKalman.smoothTrack2DKF(trackPts)
        val expTrack = sec["smoothedTrack"]!!.jsonArray
        assertEquals(expTrack.size, smoothed.size)
        expTrack.forEachIndexed { i, el ->
            val o = el.jsonObject
            assertClose(o["lat"]!!.jsonPrimitive.double, smoothed[i].lat, label = "track[$i].lat")
            assertClose(o["lon"]!!.jsonPrimitive.double, smoothed[i].lon, label = "track[$i].lon")
            assertClose(o["speed"]!!.jsonPrimitive.double, smoothed[i].speed, label = "track[$i].speed")
            assertClose(o["distance"]!!.jsonPrimitive.double, smoothed[i].distance, label = "track[$i].distance")
        }
    }

    // 6. analysisInsights
    @Test
    fun section06_analysisInsights() {
        val sec = root["analysisInsights"]!!.jsonObject
        val r = Insights.pearson(
            listOf(
                Insights.XYPoint(1.0, 2.0),
                Insights.XYPoint(2.0, 4.0),
                Insights.XYPoint(3.0, 6.0),
                Insights.XYPoint(4.0, 8.0),
            ),
        )
        assertClose(sec["pearsonCheck"]!!.jsonPrimitive.double, r!!, label = "pearson")
        assertEquals(sec["weekOfCheck"]!!.jsonPrimitive.content, Insights.weekOf("2026-04-10"))
    }

    // 7. trainingMerge
    @Test
    fun section07_trainingMerge() {
        val sec = root["trainingMerge"]!!.jsonObject
        val own = sec["own"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val ext = sec["external"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val merged = Merge.mergeRides(own, ext)
        val exp = sec["merged"]!!.jsonArray
        assertEquals(exp.size, merged.size, "Merged ride count mismatch")
        assertEquals(
            exp.map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet(),
            merged.map { it.id }.toSet(),
            "Merged ride winner IDs mismatch",
        )
        assertEquals(
            sec["countableCheck"]!!.jsonArray.size,
            Merge.countable(merged + RideSummary(id = "hidden-1", day = "2026-04-05", hidden = true)).size,
        )
        assertTrue(Merge.isCycling(RideSummary(id = "a", day = "2026-04-05", sport = "cycling")))
        assertTrue(!Merge.isCycling(RideSummary(id = "b", day = "2026-04-05", sport = "running")))
    }

    // 8. trainingLoad
    @Test
    fun section08_trainingLoad() {
        val sec = root["trainingLoad"]!!.jsonObject
        val cases = sec["loadCases"]!!.jsonArray
        val results = sec["loadResults"]!!.jsonArray
        cases.forEachIndexed { i, el ->
            val c = el.jsonObject
            val summary = parseSummary(c["summary"]!!.jsonObject)
            val opts = c["opts"]!!.jsonObject
            val thObj = opts["thresholds"] as? JsonObject
            val thresholds = ThresholdValues(
                ftp = thObj?.get("ftp").dblOrNull(),
                cycling = thObj?.get("cycling").dblOrNull(),
                running = thObj?.get("running").dblOrNull(),
                runningPace = thObj?.get("runningPace").dblOrNull(),
            )
            val actual = LoadSources.effectiveLoad(
                summary = summary,
                rating = opts["rating"].intOrNull(),
                thresholds = thresholds,
                restingHr = opts["restingHr"].dblOrNull(),
            )
            val exp = results[i].jsonObject["result"]!!.jsonObject
            assertEquals(exp["loadSource"]!!.jsonPrimitive.content, actual.loadSource, "loadSource[${c["label"]}]")
            assertClose(exp["tss"]!!.jsonPrimitive.double, actual.tss, label = "tss[${c["label"]}]")
        }

        val rhr = LoadSources.restingHrOn(
            "2026-04-05",
            mapOf(
                "2026-04-03" to WellnessDay(day = "2026-04-03", rhr = 51.0),
                "2026-04-05" to WellnessDay(day = "2026-04-05", restingHR = 54.0),
            ),
        )
        assertClose(sec["restingHrTest"]!!.jsonPrimitive.double, rhr!!, label = "restingHrOn")

        val pmcSummaries = sec["pmcSummaries"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val tssMap = Load.dailyTss(pmcSummaries)
        val pmc = Load.pmc(tssMap, "2026-03-20", "2026-04-05")
        val expPmc = sec["pmc"]!!.jsonArray
        assertEquals(expPmc.size, pmc.size)
        expPmc.forEachIndexed { i, el ->
            val o = el.jsonObject
            assertEquals(o["day"]!!.jsonPrimitive.content, pmc[i].day)
            assertClose(o["ctl"]!!.jsonPrimitive.double, pmc[i].ctl, label = "pmc[$i].ctl")
            assertClose(o["atl"]!!.jsonPrimitive.double, pmc[i].atl, label = "pmc[$i].atl")
            assertClose(o["tsb"]!!.jsonPrimitive.double, pmc[i].tsb, label = "pmc[$i].tsb")
        }

        val pmcPlan = parsePlan(sec["pmcPlan"]!!.jsonArray)
        val plannedByDay = pmcPlan.filter { it.workout != null }
            .groupBy { it.day }
            .mapValues { (_, list) -> list.sumOf { Plan.plannedTss(it.workout, 250.0) ?: 0.0 } }
        val forecast = Load.forecast(pmc.last(), plannedByDay, "2026-04-05", 28)
        val expForecast = sec["forecast"]!!.jsonArray
        assertEquals(expForecast.size, forecast.size)
        assertClose(expForecast.last().jsonObject["ctl"]!!.jsonPrimitive.double, forecast.last().ctl, tol = 1e-9, label = "forecast.last.ctl")

        fun checkGoal(e: JsonObject, a: Load.GoalProjection, label: String) {
            assertEquals(e["goal"]!!.jsonObject["id"]!!.jsonPrimitive.content, a.goal.id, label)
            assertEquals(e["daysToGoal"]!!.jsonPrimitive.int, a.daysToGoal, label)
            for ((key, row) in listOf("projected" to a.projected, "withoutTaper" to a.withoutTaper, "withIdealTaper" to a.withIdealTaper)) {
                val r = e[key]!!.jsonObject
                assertClose(r["ctl"]!!.jsonPrimitive.double, row.ctl, tol = 1e-9, label = "$label $key ctl")
                assertClose(r["tsb"]!!.jsonPrimitive.double, row.tsb, tol = 1e-9, label = "$label $key tsb")
            }
            assertEquals(e["taperGain"]!!.jsonPrimitive.int, a.taperGain, label)
            assertEquals(e["assumedUnplanned"]!!.jsonPrimitive.content.toBoolean(), a.assumedUnplanned, label)
            assertEquals(e["status"]!!.jsonPrimitive.content, a.advice.status, label)
            assertEquals(e["level"]!!.jsonPrimitive.content, a.advice.level, label)
            assertEquals(e["guidance"]!!.jsonPrimitive.content, Load.guidanceText(a.advice.guidance, TrainingStrings::get), label)
        }
        val race = Load.raceForecast("2026-04-05", pmc.last(), plannedByDay, pmcPlan)!!
        checkGoal(sec["raceForecast"]!!.jsonObject, race.primary, "race")
        checkGoal(sec["raceForecast"]!!.jsonObject["tuneUp"]!!.jsonObject, race.tuneUp!!, "tune-up")
        sec["raceForecastCases"]!!.jsonArray.forEachIndexed { i, el ->
            val c = el.jsonObject
            val now = c["now"]!!.jsonObject.let { n ->
                Load.PmcRow("2026-04-05", 0.0, n["ctl"]!!.jsonPrimitive.double, n["atl"]!!.jsonPrimitive.double, n["tsb"]!!.jsonPrimitive.double)
            }
            val planned = c["planned"]!!.jsonObject.mapValues { it.value.jsonPrimitive.double }
            val actual = Load.raceForecast("2026-04-05", now, planned, parsePlan(c["plan"]!!.jsonArray))
            val expected = c["result"] as? JsonObject
            assertEquals(expected == null, actual == null, "case $i")
            if (expected == null) return@forEachIndexed
            checkGoal(expected, actual!!.primary, "case $i")
            assertEquals(expected["forecastByDay"]!!.jsonObject.keys, actual.primary.forecastByDay.keys, "case $i days")
            for ((d, v) in expected["forecastByDay"]!!.jsonObject) assertClose(v.jsonPrimitive.double, actual.primary.forecastByDay[d]!!, tol = 1e-9, label = "case $i $d")
            val tuneUp = expected["tuneUp"] as? JsonObject
            assertEquals(tuneUp == null, actual.tuneUp == null, "case $i tune-up")
            if (tuneUp != null) checkGoal(tuneUp, actual.tuneUp!!, "case $i tune-up")
        }
        for (el in sec["taperFactors"]!!.jsonArray) {
            val o = el.jsonObject
            for (p in listOf("A", "B", "C")) assertEquals(o[p]!!.jsonPrimitive.double, Load.taperFactor(o["days"]!!.jsonPrimitive.int, p))
        }
        val ramp = Load.rampRate(pmc)
        assertClose(sec["rampRate"]!!.jsonPrimitive.double, ramp!!, tol = 1e-9, label = "rampRate")
        val rampStatus = Load.rampStatus(ramp)!!
        assertEquals(sec["rampStatus"]!!.jsonObject["level"]!!.jsonPrimitive.content, rampStatus.level)
        assertEquals(sec["rampStatus"]!!.jsonObject["text"]!!.jsonPrimitive.content, TrainingStrings.get(rampStatus.key, mapOf("r" to rampStatus.rate)))

        assertClose(sec["plannedTssCheck"]!!.jsonPrimitive.double, Plan.plannedTss(pmcPlan[1].workout, 250.0)!!, tol = 1e-9, label = "plannedTssCheck")

        assertEquals(Summary.SUMMARY_VERSION, sec["summaryVersion"]!!.jsonPrimitive.int)
        for (el in sec["formLabels"]!!.jsonArray) {
            val o = el.jsonObject
            assertEquals(o["label"]!!.jsonPrimitive.content, Load.formLabel(o["tsb"]!!.jsonPrimitive.double))
        }
        for (el in sec["planStatuses"]!!.jsonArray) {
            val o = el.jsonObject
            val entry = pmcPlan.first { it.id == o["id"]!!.jsonPrimitive.content }
            assertEquals(o["status"]!!.jsonPrimitive.content, Plan.planStatus(entry, "2026-04-07"))
        }
        val matched = Plan.matchRide(RideSummary(id = "m1", day = "2026-04-06", duration = 3600.0), pmcPlan)
        assertEquals(sec["matchRideCheck"]!!.jsonPrimitive.content, matched?.id)
        val auto = Plan.autoSelectWorkout(pmcPlan, "2026-04-06", "stopped", null)
        assertEquals(sec["autoSelectCheck"]!!.jsonObject["meta"]!!.jsonObject["name"]!!.jsonPrimitive.content, auto?.meta?.name)
    }

    // 9. riderModel
    @Test
    fun section09_riderModel() {
        val sec = root["riderModel"]!!.jsonObject
        val summaries = sec["summaries"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val today = sec["today"]!!.jsonPrimitive.content
        val mmp = RiderModel.meanMaximal(summaries, today)
        val fit = RiderModel.fitCp(mmp)
        val expFit = sec["fitCp"]!!.jsonObject
        assertEquals(expFit["ok"]!!.jsonPrimitive.boolean, fit.ok)
        assertEquals(expFit["cp"]!!.jsonPrimitive.int, fit.cp)
        assertEquals(expFit["wprime"]!!.jsonPrimitive.int, fit.wprime)
        assertClose(expFit["r2"]!!.jsonPrimitive.double, fit.r2!!, label = "riderModel.r2")
        assertEquals(expFit["points"]!!.jsonArray.size, fit.points.size)
        assertEquals(
            sec["offerCheck"] != null && sec["offerCheck"] !is JsonNull,
            RiderModel.offer(RiderModel.CpParams(270.0, 21500.0), RiderModel.CpParams(260.0, 20000.0)),
        )
    }

    // 10. readinessAndSeason
    @Test
    fun section10_readinessAndSeason() {
        val sec = root["readinessAndSeason"]!!.jsonObject
        val days = sec["wellnessDays"]!!.jsonArray.map { parseWellness(it.jsonObject) }
        val pmcSummaries = root["trainingLoad"]!!.jsonObject["pmcSummaries"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val pmcPlan = parsePlan(root["trainingLoad"]!!.jsonObject["pmcPlan"]!!.jsonArray)

        val rd = Readiness.readiness("2026-04-05", days, pmcSummaries)
        val expRd = sec["readiness"]!!.jsonObject
        assertEquals(expRd["state"]!!.jsonPrimitive.content, rd.state)
        assertEquals(expRd["basis"]!!.jsonPrimitive.content, rd.basis)

        val rdNoNight = Readiness.readiness("2026-04-06", days, pmcSummaries)
        assertEquals(sec["readinessNoNight"]!!.jsonObject["basis"]!!.jsonPrimitive.content, rdNoNight.basis)

        val phase = Season.phaseForWeekFromPlan(pmcPlan, "2026-04-07")
        val expPhase = sec["phaseForWeek"]!!.jsonObject
        assertEquals(expPhase["week"]!!.jsonPrimitive.content, phase.week)
        assertEquals(expPhase["phase"].strOrNull(), phase.phase)
        assertEquals(expPhase["miniTaper"]!!.jsonPrimitive.boolean, phase.miniTaper)

        val phases = Season.weeklyPhasesFromPlan(pmcPlan, "2026-03-30", "2026-04-20")
        assertEquals(sec["weeklyPhases"]!!.jsonArray.size, phases.size)

        val expRoute = sec["eventRoute"]!!.jsonObject
        val route = EventRouteCodec.routeForEvent(
            listOf(
                TrackCoord(48.8566, 2.3522, 35.0),
                TrackCoord(48.8600, 2.3600, 48.0),
                TrackCoord(48.8650, 2.3700, 62.0),
                TrackCoord(48.8700, 2.3800, 55.0),
            ),
            name = "Paris Loop",
            distanceM = 3200.0,
            climbM = 27.0,
        )!!
        assertEquals(expRoute["polyline"]!!.jsonPrimitive.content, route.polyline)
        assertEquals(expRoute["distanceM"]!!.jsonPrimitive.int, route.distanceM)
        assertEquals(expRoute["climbM"]!!.jsonPrimitive.int, route.climbM)
        assertEquals(sec["eventRoutePoints"]!!.jsonArray.size, EventRouteCodec.eventRoutePoints(route).size)

        for (el in sec["eventTypeLabels"]!!.jsonArray) {
            val o = el.jsonObject
            assertEquals(o["label"]!!.jsonPrimitive.content, Season.eventTypeLabel(o["key"]!!.jsonPrimitive.content))
        }
    }

    // 11. runningTraining
    @Test
    fun section11_runningTraining() {
        val sec = root["runningTraining"]!!.jsonObject
        val runSummaries = sec["runSummaries"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val today = sec["today"]!!.jsonPrimitive.content

        val csPoints = listOf(
            RunningProgress.SpeedPoint(180, 4.5),
            RunningProgress.SpeedPoint(300, 4.2),
            RunningProgress.SpeedPoint(600, 3.9),
            RunningProgress.SpeedPoint(1200, 3.7),
        )
        val cs = RunningProgress.criticalSpeed(csPoints)!!
        val expCs = sec["criticalSpeed"]!!.jsonObject
        assertClose(expCs["cs"]!!.jsonPrimitive.double, cs.cs, label = "cs")
        assertEquals(expCs["dprime"]!!.jsonPrimitive.int, cs.dprime)
        assertEquals(expCs["pace"]!!.jsonPrimitive.int, cs.pace)

        val runCp = RunningProgress.runningCp(runSummaries, today)
        val expRunCp = sec["runningCp"]!!.jsonObject
        assertEquals(expRunCp["cp"]!!.jsonPrimitive.int, runCp.cp)
        assertEquals(expRunCp["wprime"]!!.jsonPrimitive.int, runCp.wprime)
        assertEquals(expRunCp["device"].strOrNull(), runCp.device)

        val vdot = RunningProgress.vdot(5000.0, 1200.0)!!
        assertClose(sec["vdot5k"]!!.jsonPrimitive.double, vdot, label = "vdot5k")
        assertEquals(sec["raceTime10k"]!!.jsonPrimitive.int, RunningProgress.raceTime(vdot, 10_000.0))

        val shape = RunningProgress.marathonShape(runSummaries, today, 49.8)!!
        val expShape = sec["marathonShape"]!!.jsonObject
        assertClose(expShape["shape"]!!.jsonPrimitive.double, shape.shape, label = "shape")
        assertClose(expShape["weeklyKm"]!!.jsonPrimitive.double, shape.weeklyKm, label = "weeklyKm")

        val thPace = RunningProgress.estimateThresholdPace(runSummaries, 165.0, today)!!
        val expTh = sec["thresholdPace"]!!.jsonObject
        assertEquals(expTh["pace"]!!.jsonPrimitive.int, thPace.pace)
        assertClose(expTh["speed"]!!.jsonPrimitive.double, thPace.speed, label = "thPace.speed")
        assertClose(expTh["r2"]!!.jsonPrimitive.double, thPace.r2, label = "thPace.r2")

        for (el in sec["parsePaceChecks"]!!.jsonArray) {
            val o = el.jsonObject
            assertEquals(o["result"].intOrNull(), RunningProgress.parsePace(o["input"]!!.jsonPrimitive.content))
        }
        for (el in sec["formBands"]!!.jsonArray) {
            val o = el.jsonObject
            assertEquals(
                o["band"].strOrNull(),
                RunningProgress.formBand(o["metric"]!!.jsonPrimitive.content, o["value"]!!.jsonPrimitive.double),
            )
        }

        val spikes = RunningProgress.spikes(runSummaries, today, 60)
        assertClose(sec["spikes"]!!.jsonObject["longest30"]!!.jsonPrimitive.double, spikes.longest30, label = "longest30")

        val cons = RunningProgress.consistency(runSummaries, today, 8)
        assertEquals(sec["consistency"]!!.jsonObject["weeksRun"]!!.jsonPrimitive.int, cons.weeksRun)
        assertEquals(sec["consistency"]!!.jsonObject["streak"]!!.jsonPrimitive.int, cons.streak)

        val rmSummaries = root["riderModel"]!!.jsonObject["summaries"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val pmcSummaries = root["trainingLoad"]!!.jsonObject["pmcSummaries"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val all = rmSummaries + runSummaries + pmcSummaries
        val pbRun = PersonalBests.pbOverview(all, sport = "run", today = today, days = 30)
        assertEquals(sec["pbRun"]!!.jsonObject["any"]!!.jsonPrimitive.boolean, pbRun.any)
        val pbRide = PersonalBests.pbOverview(all, sport = "ride", today = today, days = 42)
        assertEquals(sec["pbRide"]!!.jsonObject["any"]!!.jsonPrimitive.boolean, pbRide.any)
        assertEquals(sec["weeklyVolume"]!!.jsonArray.size, Progress.weeklyVolume(all, today, 4).size)
        assertEquals(sec["ftpEstimates"]!!.jsonArray.size, Progress.ftpEstimates(all, today, 4).size)
    }

    // 12. ridePreviewAndCrop
    @Test
    fun section12_ridePreviewAndCrop() {
        val sec = root["ridePreviewAndCrop"]!!.jsonObject
        val origBytes = Base64.decode(sec["originalFitBase64"]!!.jsonPrimitive.content)
        val fromMs = sec["cropFromMs"]!!.jsonPrimitive.long
        val toMs = sec["cropToMs"]!!.jsonPrimitive.long

        val cropped = CropRide.cropFit(origBytes, fromMs, toMs)
        val croppedSamples = FitRecords.fitToSamples(cropped)
        assertEquals(sec["croppedSampleCount"]!!.jsonPrimitive.int, croppedSamples.samples.size)
        assertEquals(sec["croppedStart"]!!.jsonPrimitive.long, croppedSamples.start)
        assertClose(sec["croppedFirstPower"]!!.jsonPrimitive.double, croppedSamples.samples.first().power!!, label = "crop.firstPower")
        assertClose(sec["croppedLastPower"]!!.jsonPrimitive.double, croppedSamples.samples.last().power!!, label = "crop.lastPower")
        assertNotNull(CropRide.cropTimeline(origBytes))
    }

    // 13. gearAndWellness
    @Test
    fun section13_gearAndWellness() {
        val sec = root["gearAndWellness"]!!.jsonObject
        val rides = sec["gearRides"]!!.jsonArray.map { parseSummary(it.jsonObject) }
        val b1 = Gear.newBike("b1", "Road Bike", "road", "2026-01-01", 1000.0, 1500.0, "2026-01-01")
        val b2 = Gear.newBike("b2", "Trainer", "indoor", "2026-01-01", 500.0, 1000.0, "2026-01-01")
        var bikes = listOf(b1, b2)
        val d1 = Gear.withDefaultBike(bikes, "b1", "2026-01-01").associateBy { it.id }
        bikes = bikes.map { d1[it.id] ?: it }
        val d2 = Gear.withDefaultBike(bikes, "b2", "2026-01-01").associateBy { it.id }
        bikes = bikes.map { d2[it.id] ?: it }
        val bTotals = Gear.bikeTotals(bikes, rides)
        sec["bikeTotals"]!!.jsonArray.forEachIndexed { i, el ->
            val o = el.jsonObject
            assertClose(o["km"]!!.jsonPrimitive.double, bTotals[i].km, label = "bike[$i].km")
            assertEquals(o["rides"]!!.jsonPrimitive.int, bTotals[i].rides)
        }

        val s1 = Gear.newShoe("s1", "Daily Trainer", "Nike", 500_000.0, 700_000.0, isDefault = true, olderRuns = true, today = "2026-01-01")
        val sTotals = Gear.shoeTotals(listOf(s1), rides)
        assertEquals(sec["shoeTotals"]!!.jsonArray[0].jsonObject["metres"]!!.jsonPrimitive.int, sTotals[0].metres)

        val norm = Wellness.normalizeWellnessMetrics(WellnessDay(day = "2026-04-05", hrv = 62.0, restingHR = 51.0, sleep = 7.5, bodyBattery = 82.0))
        val expNorm = sec["wellnessNormalized"]!!.jsonObject
        assertClose(expNorm["sleepSeconds"]!!.jsonPrimitive.double, norm.sleepSeconds!!, label = "wellness.sleepSeconds")
        assertClose(expNorm["restingHr"]!!.jsonPrimitive.double, norm.rhr!!, label = "wellness.rhr")

        val m1 = Wellness.mergeWellnessRecord(null, "default", "2026-04-05", "intervals", WellnessDay(day = "2026-04-05", hrv = 55.0, restingHR = 54.0, sleep = 6.5), 1000L)
        val m2 = Wellness.mergeWellnessRecord(m1, "default", "2026-04-05", "garmin", WellnessDay(day = "2026-04-05", hrv = 60.0, bodyBattery = 78.0), 2000L)
        val m3 = Wellness.mergeWellnessRecord(m2, "default", "2026-04-05", "manual", WellnessDay(day = "2026-04-05", restingHR = 50.0), 3000L)
        val m4 = Wellness.mergeWellnessRecord(m3, "default", "2026-04-05", "intervals", WellnessDay(day = "2026-04-05", restingHR = 99.0, hrv = 99.0, weight = 71.5), 4000L)
        val expFinal = sec["wellnessMergeSteps"]!!.jsonArray.last().jsonObject
        assertClose(expFinal["hrv"]!!.jsonPrimitive.double, m4.hrv!!, label = "wellness.hrv")
        assertClose(expFinal["restingHr"]!!.jsonPrimitive.double, m4.rhr!!, label = "wellness.rhr")
        assertClose(expFinal["weight"]!!.jsonPrimitive.double, m4.weight!!, label = "wellness.weight")
    }

    // 14. thresholdHistory
    @Test
    fun section14_thresholdHistory() {
        val sec = root["thresholdHistory"]!!.jsonObject
        val mem = HashMap<String, String>()
        val store = object : KeyValueStore {
            override fun getString(key: String): String? = mem[key]
            override fun putString(key: String, value: String) { mem[key] = value }
        }
        val th = ThresholdHistory(store = store, todayProvider = { "2026-04-10" })
        val seeded = th.seed(
            listOf(
                RideSummary(id = "r1", day = "2026-01-10", start = 100L, sport = "cycling", ftp = 240.0, lthr = 165),
                RideSummary(id = "r2", day = "2026-02-15", start = 200L, sport = "cycling", ftp = 250.0, lthr = 166),
                RideSummary(id = "r3", day = "2026-03-01", start = 300L, sport = "running", lthr = 172, runningPace = 260),
            ),
            ThresholdValues(ftp = 255.0, cycling = 166.0, running = 172.0, runningPace = 255.0),
        )
        assertEquals(sec["seededNow"]!!.jsonPrimitive.boolean, seeded)
        val recorded = th.record(ThresholdValues(ftp = 260.0, runningPace = 250.0), "2026-04-05")
        assertEquals(sec["recordedNow"]!!.jsonPrimitive.boolean, recorded)
        assertEquals(sec["entries"]!!.jsonArray.size, th.list().size)

        for (el in sec["queries"]!!.jsonArray) {
            val q = el.jsonObject
            val day = q["day"]!!.jsonPrimitive.content
            val v = q["values"]!!.jsonObject
            val actual = th.on(day)
            assertEquals(v["ftp"].dblOrNull(), actual.ftp, "ftp on $day")
            assertEquals(v["cycling"].dblOrNull(), actual.cycling, "cycling on $day")
            assertEquals(v["running"].dblOrNull(), actual.running, "running on $day")
            assertEquals(v["runningPace"].dblOrNull(), actual.runningPace, "runningPace on $day")
        }
    }
}
