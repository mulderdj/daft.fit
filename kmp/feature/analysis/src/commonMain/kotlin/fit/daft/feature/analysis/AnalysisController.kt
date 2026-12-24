package fit.daft.feature.analysis

import fit.daft.training.model.LapRange
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import fit.daft.training.history.RiderModelStore
import fit.daft.training.history.Gear
import fit.daft.storage.db.RoomTrainingHistoryRepository
import kotlinx.serialization.json.JsonElement
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.storage.backup.TaggedValue
import fit.daft.storage.backup.BackupTaggedJson
import fit.daft.fit.FitCrc
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.Intervals
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.analysis.RunCards
import fit.daft.training.analysis.RunInsights
import fit.daft.training.fit.CropRide
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Merge
import fit.daft.training.history.LoadSources
import fit.daft.training.history.RunPower
import fit.daft.training.history.RiderModel
import fit.daft.training.history.Summary
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.storage.db.DaftStore
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartMath
import fit.daft.ui.charts.ChartViewportState
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.IntervalHighlightBand
import fit.daft.ui.charts.PowerDurationPoint
import fit.daft.ui.charts.RideAnalysisSample
import fit.daft.ui.charts.RideSeriesToggles
import fit.daft.ui.maps.MapProjection
import fit.daft.ui.charts.ChartXMode
import fit.daft.ui.maps.RouteMapPoint
import fit.daft.ui.maps.RouteTrack
import fit.daft.ui.maps.RouteTrackPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.max
import kotlin.math.min

/**
 * Unidirectional controller for `:feature:analysis` (`<ride-page>`).
 *
 * Strictly delegates all physiological/statistical metrics to `:core:training`'s
 * [RideAnalysis], [RunAnalysis], and [Summary] (which reuse `:core:domain`'s `SessionStats`).
 * Keeps raw `.fit` bytes outside [AnalysisUiState] for clean structural equality.
 */
class AnalysisController(
    private val store: DaftStore,
    private val kv: KeyValueStore,
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    /** The messages in the rider's language. */
    var text: (key: String, params: Map<String, Any?>) -> String = { key, params -> DaftStrings.t(key, params) }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    private val _state = MutableStateFlow(AnalysisUiState())
    val state: StateFlow<AnalysisUiState> = _state.asStateFlow()

    val cursorState: ChartCursorState = ChartCursorState()
    val viewportState: ChartViewportState = ChartViewportState()

    private val history = RoomTrainingHistoryRepository(store)

    /** The rider chose other gear for a ride: its totals and the Feed count again. */
    var onGearChanged: suspend () -> Unit = {}

    /**
     * Gets the .fit of a Garmin or intervals.icu activity that was imported without it,
     * when the rider opens it (the Capacitor app's ensureRideFile). Set by the app.
     */
    var fileFetcher: (suspend (rideId: String) -> RideFileResult)? = null
    private val fetchTried = mutableSetOf<String>()
    /** Why a file could not be fetched, shown again when the rider reopens the activity. */
    private val fetchProblems = mutableMapOf<String, String>()

    private var rawFitBytes: ByteArray? = null
    /** The page's analysis for another choice of intervals; null without a file. */
    private var analyse: ((Intervals.IntervalChoice?) -> RideAnalysis.RideAnalysisResult)? = null
    private var cachedDecoded: FitRecords.DecodedRideRecords? = null
    private var cachedTimeline: CropRide.CropTimeline? = null
    private var cachedLthr: Double? = null

    fun exportFitPayload(): Pair<String, ByteArray>? {
        val bytes = rawFitBytes ?: return null
        val name = _state.value.exportFileName.ifBlank { "${_state.value.rideId.ifBlank { "ride" }}.fit" }
        return name to bytes.copyOf()
    }

    fun currentSegmentBounds(): Pair<Int, Int> {
        val s = _state.value
        s.selectedRange?.let { return it.startIndex to it.endIndex }
        if (s.crop.isOpen && s.samples.size >= 2) {
            val lo = s.crop.startSec.coerceIn(0, s.samples.size - 2)
            val hi = s.crop.endSec.coerceIn(lo + 1, s.samples.size - 1)
            return lo to hi
        }
        return 0 to s.samples.lastIndex.coerceAtLeast(0)
    }

    suspend fun handle(intent: AnalysisIntent) {
        when (intent) {
            is AnalysisIntent.Load -> load(intent.rideId)
            is AnalysisIntent.ToggleSeries -> _state.update { it.copy(seriesToggles = intent.transform(it.seriesToggles)) }
            AnalysisIntent.ToggleMapCollapsed -> _state.update { it.copy(mapCollapsed = !it.mapCollapsed) }
            is AnalysisIntent.SetChartX -> {
                kv.putString(CHART_X_KV_KEY, intent.mode.name)
                _state.update { it.copy(chartX = intent.mode) }
            }
            AnalysisIntent.ToggleChartCombine -> _state.update { it.copy(chartCombined = !it.chartCombined) }
            is AnalysisIntent.SelectIntervalMode -> selectIntervalMode(intent.mode)
            AnalysisIntent.ToggleIntervalEditing -> _state.update { it.copy(editingIntervals = !it.editingIntervals, markedStart = null) }
            is AnalysisIntent.RemoveInterval -> removeInterval(intent.index)
            is AnalysisIntent.TapChart -> tapChart(intent.sample)
            is AnalysisIntent.RemoveAiNote -> removeAiNote(intent.noteId)
            is AnalysisIntent.ToggleIntervalExpanded -> toggleIntervalExpanded(intent.index)
            is AnalysisIntent.SelectClimb -> selectClimb(intent.index)
            AnalysisIntent.ClearRangeSelection -> clearRangeSelection()
            is AnalysisIntent.FocusRange -> {
                val n = _state.value.samples.size
                focusRangeInternal(intent.start, intent.end, n)
                _state.update {
                    it.copy(selectedClimbIndex = null, expandedIntervalIndex = null, selectedRange = MapProjection.clampSegmentHandles(intent.start, intent.end - 1, n))
                }
            }
            is AnalysisIntent.SetRpe -> saveRatings(rpe = intent.rpe, feelRating = _state.value.feelRating)
            is AnalysisIntent.SetFeelRating -> saveRatings(rpe = _state.value.rpe, feelRating = intent.rating)
            is AnalysisIntent.SaveRiderNotes -> saveRiderNotes(intent.notes)
            is AnalysisIntent.AssignBike -> assignGear(bikeId = intent.bikeId, updateBike = true)
            is AnalysisIntent.AssignShoe -> assignGear(shoeId = intent.shoeId, updateBike = false)
            AnalysisIntent.OpenCropDialog -> openCropDialog()
            AnalysisIntent.DismissCropDialog -> _state.update { it.copy(crop = CropPreviewState()) }
            is AnalysisIntent.UpdateCropBounds -> updateCropBounds(intent.startSec, intent.endSec)
            AnalysisIntent.RequestCropConfirm -> requestCropConfirm()
            AnalysisIntent.CancelCropConfirm -> _state.update { it.copy(crop = it.crop.copy(confirmingOverwrite = false)) }
            AnalysisIntent.ConfirmApplyCrop -> applyCrop()
            AnalysisIntent.UndoCrop -> undoCrop()
            AnalysisIntent.DeleteCurrentRide -> deleteCurrentRide()
            AnalysisIntent.DismissStatus -> _state.update { it.copy(statusMessage = null) }
        }
    }

    /**
     * Gets the activity file from the services that hold a copy (Capacitor: ensureRideFile):
     * Garmin's first, else intervals.icu's. [sources] are the ride's own id and the ids merged into it.
     */
    private suspend fun fetchMissingFile(rideId: String, sources: List<String>) {
        val fetch = fileFetcher ?: return
        if (!fetchTried.add(rideId)) return
        var problem: String? = null
        for (id in sources) {
            val result = runCatching { fetch(id) }.getOrElse { RideFileResult(stored = false, problem = it.message) }
            if (_state.value.rideId != rideId) return
            if (result.stored) {
                load(rideId)
                return
            }
            problem = result.problem ?: problem
        }
        problem?.let { fetchProblems[rideId] = it }
        _state.update { it.copy(statusMessage = problem?.let { p -> text("kmp.file.problem", mapOf("why" to p)) }) }
    }

    /**
     * The ride's own id first, then the ids of the service copies merged into it (Merge.mergeRides),
     * and every other ride of the merged history (own rides and Garmin / intervals.icu copies), for records and curves.
     */
    private suspend fun relatedAndHistory(rideId: String, own: List<RideSummary>): Pair<List<String>, List<RideSummary>> {
        val external = store.getAll(DaftStore.STORE_EXTERNAL_RIDES).mapNotNull { runCatching { decodeSummary(it) }.getOrNull() }
        val all = runCatching { Merge.mergeRides(own, external) }.getOrDefault(own)
        val merged = all.firstOrNull { it.id == rideId || rideId in it.mergedIds }
        val related = if (merged == null) listOf(rideId) else (listOf(rideId, merged.id) + merged.mergedIds).distinct()
        return related to all.filter { it.id !in related && it.mergedIds.none { m -> m in related } }
    }

    suspend fun load(rideId: String) {
        _state.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                rideId = rideId,
                expandedIntervalIndex = null,
                selectedClimbIndex = null,
                selectedRange = null,
                crop = CropPreviewState(),
                deleted = false,
            )
        }
        cursorState.clear()
        viewportState.reset()
        rawFitBytes = null
        cachedDecoded = null
        analyse = null
        cachedTimeline = null

        try {
            val ownObj = store.get(DaftStore.STORE_RIDE_SUMMARIES, rideId)
            val isExternal = ownObj == null
            val summaryObj = ownObj ?: store.get(DaftStore.STORE_EXTERNAL_RIDES, rideId)
            if (summaryObj == null) {
                _state.value = AnalysisUiState(
                    isLoading = false,
                    rideId = rideId,
                    errorMessage = "Ride not found",
                )
                return
            }

            val summary = decodeSummary(summaryObj)
            val ownSummaries = store.getAll(DaftStore.STORE_RIDE_SUMMARIES).mapNotNull { runCatching { decodeSummary(it) }.getOrNull() }
            // Garmin and intervals.icu keep their .fit under their own id: this ride's, or a copy merged into it.
            val (related, allSummaries) = relatedAndHistory(rideId, ownSummaries)

            val bikes = history.bikes()
            val shoes = history.shoes()
            val chosenBike = chosenGear(RoomTrainingHistoryRepository.BIKE, rideId, summary)
            val chosenShoe = chosenGear(RoomTrainingHistoryRepository.SHOE, rideId, summary)
            val defaultBike = Gear.bikeOf(summary, bikes)?.name
            val defaultShoe = Gear.shoeOf(summary, shoes)?.name

            val ratingObj = store.get(DaftStore.STORE_RIDE_RATINGS, rideId)
            val savedRpe = ratingObj?.get("rpe")?.jsonPrimitive?.intOrNull ?: summary.rpe
            val savedFeel = ratingObj?.get("rating")?.jsonPrimitive?.intOrNull ?: summary.rating

            val intervalObj = store.get(DaftStore.STORE_RIDE_INTERVALS, rideId)
            val savedChoice = intervalChoiceOf(intervalObj?.get("choice"))

            val kvFtp = kv.getString(FTP_KV_KEY)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val kvWeight = kv.getString(WEIGHT_KV_KEY)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val kvWprime = kv.getString(WPRIME_KV_KEY)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val kvLthr = kv.getString(LTHR_KV_KEY)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val kvRunPace = kv.getString(RUNNING_PACE_KV_KEY)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

            val ftp = summary.ftp?.takeIf { it > 0.0 } ?: kvFtp ?: DEFAULT_FTP_W
            val weightKg = summary.weight?.takeIf { it > 0.0 } ?: kvWeight ?: DEFAULT_WEIGHT_KG
            // The CP and W′ the rider lets W′bal use (Progress, CP and W′), else the FTP and the typed W′.
            val inUse = RiderModelStore(kv).inUse()
            val wprime = inUse?.wprime ?: kvWprime ?: DEFAULT_WPRIME_J
            // Garmin's threshold for the sport when the rider set none, as the web app (heart rate zones need one).
            val garminLthr = kv.getString(GARMIN_LTHR_KV_KEY)?.let { raw ->
                runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    ?.get(if (RunAnalysis.isRunSport(summary.sport)) "running" else "cycling")
                    ?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            }
            // A run uses the rider's own running threshold first.
            val kvLthrRun = if (RunAnalysis.isRunSport(summary.sport)) {
                kv.getString(LTHR_RUNNING_KV_KEY)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            } else {
                null
            }
            val lthr = summary.lthr?.takeIf { it > 0 }?.toDouble() ?: kvLthrRun ?: kvLthr ?: garminLthr
            val thresholdPaceSec = summary.runningPace?.takeIf { it > 0 }?.toDouble() ?: kvRunPace
            val thresholdSpeed = thresholdPaceSec?.takeIf { it > 0.0 }?.let { 1000.0 / it }
            cachedLthr = lthr

            rawFitBytes = related.firstNotNullOfOrNull { id -> store.getActivityFitBlob(id)?.takeIf { it.isNotEmpty() } }
            val fileSources = related.filter { it.startsWith("garmin-") } + related.filter { it.startsWith("icu-") }

            val exportFileName = "${summary.day}-${safeFileSlug(summary.name ?: rideId)}.fit"

            val decoded = rawFitBytes?.let { bytes ->
                runCatching { FitRecords.readRide(bytes) }.getOrNull()
            }
            cachedDecoded = decoded
            cachedTimeline = rawFitBytes?.let { bytes -> CropRide.cropTimeline(bytes) }

            val isRun = RunAnalysis.isRunSport(decoded?.sport ?: summary.sport)

            // 90-day cycling MMP curve & optional CP model
            val curve90Day = if (!isRun) build90DayCurve(allSummaries, summary.day) else emptyList()
            val curveAllTime = if (!isRun) build90DayCurve(allSummaries, summary.day, days = 1_000_000) else emptyList()
            val cpModel = if (!isRun) {
                val fitted = RiderModel.fitCp(RiderModel.meanMaximal(allSummaries, summary.day, days = 90))
                if (fitted.ok && fitted.cp != null && fitted.wprime != null) {
                    CpModelOverlay(cpWatts = fitted.cp!!.toDouble(), wPrimeJoules = fitted.wprime!!.toDouble())
                } else {
                    null
                }
            } else {
                null
            }

            if (decoded == null || decoded.samples.isEmpty()) {
                val rideCurve = if (!isRun) {
                    summary.best.entries
                        .filter { it.key in 5..3600 && it.value.isFinite() && it.value > 0.0 }
                        .sortedBy { it.key }
                        .map { PowerDurationPoint(it.key, it.value) }
                } else {
                    emptyList()
                }
                _state.value = AnalysisUiState(
                    isLoading = false,
                    rideId = rideId,
                    isExternal = isExternal,
                    summary = summary,
                    hasSamples = false,
                    hasGps = false,
                    hasRawFit = rawFitBytes != null,
                    isRun = isRun,
                    canCrop = false,
                    ftp = ftp,
                    weightKg = weightKg,
                    rideCurve = rideCurve,
                    curve90Day = curve90Day,
                curveAllTime = curveAllTime,
                    cpModel = cpModel,
                    intervalChoice = IntervalMode.fromWire(savedChoice?.mode),
                    rpe = savedRpe,
                    feelRating = savedFeel,
                    riderNotes = summary.notes.orEmpty(),
                    aiNotes = summary.aiNotes,
                    bikes = bikes,
                    shoes = shoes,
                    assignedBikeId = chosenBike,
                    defaultBike = defaultBike,
                    assignedShoeId = chosenShoe,
                    defaultShoe = defaultShoe,
                    exportFileName = exportFileName,
                    statusMessage = when {
                        rawFitBytes != null -> null
                        // Nothing to ask (a Strava copy on intervals.icu, or an import without its file): say so.
                        fileSources.isEmpty() -> text("kmp.file.none", emptyMap())
                        fileFetcher == null -> null
                        rideId !in fetchTried -> text("kmp.file.getting", emptyMap())
                        else -> fetchProblems[rideId]?.let { text("kmp.file.problem", mapOf("why" to it)) }
                    },
                )
                if (fileSources.isNotEmpty() && rawFitBytes == null) fetchMissingFile(rideId, fileSources)
                return
            }

            val chartX = chartXMode()
            val analysed = analysed(
                rideId, summary, decoded, allSummaries, savedChoice, ftp, weightKg, wprime, cp = inUse?.cp, lthr, thresholdSpeed,
                chartX, curve90Day, curveAllTime, cpModel, if (isRun) runPowerThreshold(summary, allSummaries, lthr) else null,
            )
            val canCrop = !isExternal && rawFitBytes != null &&
                decoded.samples.size >= CropRide.CROP_MIN_S &&
                (cachedTimeline?.durationS ?: 0) >= CropRide.CROP_MIN_S

            _state.value = analysed.copy(
                isExternal = isExternal,
                hasRawFit = rawFitBytes != null,
                canCrop = canCrop,
                canUndoCrop = !isExternal && store.get(DaftStore.STORE_ACTIVITY, rideId)?.get(DaftStore.FIELD_ORIGINAL) != null,
                rpe = savedRpe,
                feelRating = savedFeel,
                riderNotes = summary.notes.orEmpty(),
                aiNotes = summary.aiNotes,
                bikes = bikes,
                shoes = shoes,
                assignedBikeId = chosenBike,
                defaultBike = defaultBike,
                assignedShoeId = chosenShoe,
                defaultShoe = defaultShoe,
                exportFileName = exportFileName,
            )
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    isLoading = false,
                    errorMessage = t.message ?: text("views.analysisFailed", emptyMap()),
                )
            }
        }
    }

    /** The rider's own running threshold power, else the one their runs up to this one point to. */
    private suspend fun runPowerThreshold(run: RideSummary, others: List<RideSummary>, lthr: Double?): RunPower.Threshold? {
        kv.getString(RunPower.KEY)?.toIntOrNull()?.takeIf { it in RunPower.RANGE }?.let { return RunPower.Threshold(it, RunPower.Source.TYPED) }
        val wellness = history.wellnessDays().associateBy { it.day }
        return RunPower.estimate(others + run, lthr, { LoadSources.restingHrOn(it, wellness) }, run.day, run.runPowerDevice)
    }

    /** What the page shows of an activity's file. Without [ftp] (0) or [lthr], nothing that rests on them. */
    private fun analysed(
        rideId: String,
        summary: RideSummary,
        decoded: FitRecords.DecodedRideRecords,
        history: List<RideSummary>,
        savedChoice: Intervals.IntervalChoice?,
        ftp: Double,
        weightKg: Double,
        wprime: Double,
        cp: Double?,
        lthr: Double?,
        thresholdSpeed: Double?,
        chartX: ChartXMode,
        curve90Day: List<PowerDurationPoint>,
        curveAllTime: List<PowerDurationPoint>,
        cpModel: CpModelOverlay?,
        runPower: RunPower.Threshold? = null,
    ): AnalysisUiState {
        val isRun = RunAnalysis.isRunSport(decoded.sport ?: summary.sport)
        val samples = decoded.samples
        val runAnalysis = if (isRun) {
            RunAnalysis.analyseRun(
                samples = samples,
                pauses = decoded.pauses,
                thresholdSpeed = thresholdSpeed,
            )
        } else {
            null
        }

        val analyse = { choice: Intervals.IntervalChoice? -> RideAnalysis.analyseRide(
            samples = samples,
            pauses = decoded.pauses,
            laps = decoded.laps,
            workout = decoded.workout,
            ftp = ftp,
            weight = weightKg,
            wprime = wprime,
            cp = cp,
            lthr = lthr,
            summaries = history,
            day = summary.day,
            id = rideId,
            gap = runAnalysis?.series?.gap,
            choice = choice,
        ).let { if (isRun) RunCards.withPace(it, samples) else it }.let {
            // Zones and W′ from a guessed threshold would say something about the rider that nobody knows.
            it.copy(
                powerZones = it.powerZones.takeIf { ftp > 0.0 },
                wbal = it.wbal.takeIf { ftp > 0.0 },
                hrZones = it.hrZones.takeIf { lthr != null },
            )
        }.let {
            // The FTP is the bike's: against it a run's power (a watch's or a pod's) reads as anaerobic all the way.
            // So a run's zones come from its own threshold, and it has no W′ or best powers, as in the web app.
            if (isRun) it.copy(wbal = null, powerZones = runPower?.let { t -> RunPower.zones(samples, decoded.pauses, t.watts) }, bests = emptyList(), durability = emptyList(), decoupling = null, ef = null) else it
        } }
        this.analyse = analyse
        val rideAnalysis = analyse(savedChoice)

        val routePoints = buildRoutePoints(samples, ftp, isRun)
        val hasGps = routePoints.size >= 2
        val routeTrack = if (hasGps) buildRouteTrack(samples, ftp, isRun, runAnalysis?.series?.speed) else null
        val elevations = samples.map { it.altitude }
        val hasSmo2 = samples.any { it.smo2 != null }
        val hasCoreTemp = samples.any { it.coreTemperature != null }
        val hasTarget = ftp > 0.0 && samples.any { it.target != null }
        val hasCadence = samples.any { (it.cadence ?: 0.0) > 0.0 }
        val hasHr = samples.any { (it.heartRate ?: 0.0) > 0.0 }

        val chartSamples = samples.mapIndexed { idx, s ->
            RideAnalysisSample(
                power = s.power,
                targetPower = s.target,
                heartRate = s.heartRate,
                cadence = s.cadence,
                speedMps = runAnalysis?.series?.speed?.getOrNull(idx) ?: s.speed,
                elevationM = runAnalysis?.series?.altitude?.getOrNull(idx) ?: s.altitude,
                wbalJ = rideAnalysis.wbal?.series?.getOrNull(idx)?.toDouble(),
                smo2Pct = s.smo2,
                coreTempC = s.coreTemperature,
                gapSpeedMps = runAnalysis?.series?.gap?.getOrNull(idx),
                distanceM = s.distance,
            )
        }

        val intervalBands = buildIntervalBands(rideAnalysis.intervals, samples.size)
        val climbBands = rideAnalysis.climbs.map { IntervalHighlightBand(it.climb.start, it.climb.end) }
        val rideCurve = if (!isRun) {
            rideAnalysis.bests
                .filter { it.seconds in 5..3600 && it.watts > 0 }
                .sortedBy { it.seconds }
                .map { PowerDurationPoint(it.seconds, it.watts.toDouble()) }
        } else {
            // A run's power curve (a watch's or a pod's power), on its own: no 90-day line, as the web app.
            val pts = runAnalysis?.bestRunPower.orEmpty().entries
                .filter { it.key in 5..3600 && it.value.isFinite() && it.value > 0.0 }
                .sortedBy { it.key }
            if (pts.size >= 3) pts.map { PowerDurationPoint(it.key, it.value) } else emptyList()
        }.let(::carryLongerBests)

        val defaultToggles = if (isRun) {
            RideSeriesToggles(
                power = false,
                target = false,
                heartRate = hasHr,
                cadence = false,
                speed = true,
                elevation = elevations.any { it != null },
                wbal = false,
                smo2 = false,
                coreTemp = false,
                gap = true,
            )
        } else {
            RideSeriesToggles(
                power = rideAnalysis.hasPower,
                target = hasTarget,
                heartRate = hasHr,
                cadence = false,
                speed = false,
                elevation = elevations.any { it != null },
                wbal = false,
                smo2 = false,
                coreTemp = false,
                gap = false,
            )
        }

        return AnalysisUiState(
            isLoading = false,
            rideId = rideId,
            summary = summary,
            hasSamples = true,
            hasGps = hasGps,
            isRun = isRun,
            ftp = ftp,
            weightKg = weightKg,
            rideAnalysis = rideAnalysis,
            runAnalysis = runAnalysis,
            runPowerThreshold = runPower,
            runRepSets = rideAnalysis.sets,
            runPaceCurve = if (runAnalysis != null) RunInsights.runPaceCurve(runAnalysis, history, summary.day, rideId) else emptyList(),
            runDynamicsByGrade = if (runAnalysis != null) RunInsights.dynamicsByGrade(samples, runAnalysis, decoded.pauses) else emptyList(),
            runThirds = if (runAnalysis != null) RunInsights.thirds(samples, runAnalysis, decoded.pauses) else emptyList(),
            runCurve = runAnalysis?.let { RunCards.paceCurve(samples, it, history, summary.day, rideId, decoded.pauses) },
            runGrade = runAnalysis?.let { RunCards.dynamicsByGrade(samples, it, decoded.pauses) },
            runThirdsRows = runAnalysis?.let { RunCards.thirds(samples, it, decoded.pauses) }.orEmpty(),
            cyclingEfforts = if (!isRun) Insights.efforts(rideAnalysis, ftp) else emptyList(),
            cyclingReps = if (!isRun) Insights.reps(rideAnalysis, ftp) else emptyList(),
            // As the web app, runs get these too: heart rate recovery between reps, and power against heart rate (run power).
            cyclingHrRecovery = if (hasHr) Insights.hrRecovery(samples, rideAnalysis, ftp, decoded.pauses) else emptyList(),
            powerHr = if (hasHr) Insights.powerHr(samples, decoded.pauses) else emptyList(),
            samples = samples,
            chartSamples = chartSamples,
            intervalBands = intervalBands,
            climbBands = climbBands,
            chartX = chartX,
            routePoints = routePoints,
            routeTrack = routeTrack,
            elevations = elevations,
            rideCurve = rideCurve,
            curve90Day = curve90Day,
            curveAllTime = curveAllTime,
            cpModel = cpModel,
            seriesToggles = defaultToggles,
            hasSmo2 = hasSmo2,
            hasCoreTemp = hasCoreTemp,
            hasTarget = hasTarget,
            hasCadence = hasCadence,
            hasHr = hasHr,
            intervalChoice = IntervalMode.fromWire(savedChoice?.mode),
            activeIntervalSource = rideAnalysis.intervalSource,
        )
    }

    private fun chartXMode(): ChartXMode = kv.getString(CHART_X_KV_KEY)?.let { n -> ChartXMode.entries.firstOrNull { it.name == n } } ?: ChartXMode.TIME

    /**
     * A ride someone shared: its file with the thresholds they shared, never this rider's own, and
     * nothing compared with this rider's history. False when the file can't be read.
     */
    fun showShared(ride: SharedRide, bytes: ByteArray): Boolean {
        cursorState.clear()
        viewportState.reset()
        rawFitBytes = null
        cachedDecoded = null
        analyse = null
        cachedTimeline = null
        val decoded = runCatching { FitRecords.readRide(bytes) }.getOrNull()?.takeIf { it.samples.isNotEmpty() }
        if (decoded == null) {
            _state.value = AnalysisUiState(isLoading = false, rideId = ride.id, errorMessage = "The ride file could not be read")
            return false
        }
        val summary = RideSummary(id = ride.id, day = ride.day, start = ride.startMs, sport = ride.sport, name = ride.name)
        _state.value = analysed(
            ride.id, summary, decoded, emptyList(), null, ride.ftp ?: 0.0, 0.0, ride.wprime ?: DEFAULT_WPRIME_J,
            ride.cp, ride.lthr, ride.runPaceSecPerKm?.let { 1000.0 / it }, chartXMode(), emptyList(), emptyList(), null,
        ).copy(readOnly = true)
        return true
    }

    private suspend fun selectIntervalMode(mode: IntervalMode) = chooseIntervals(
        when (mode) {
            IntervalMode.AUTO -> null
            // Starts from what is there.
            IntervalMode.MINE -> Intervals.IntervalChoice(mode.wireValue, marked())
            else -> Intervals.IntervalChoice(mode.wireValue)
        },
    )

    /** The intervals as they are now (the work ones, else the laps): where "My own" starts from. */
    private fun marked(): List<LapRange> {
        val list = _state.value.rideAnalysis?.intervals.orEmpty().map { it.interval }
        return list.filter { it.kind == "work" }.ifEmpty { list.filter { it.kind == "lap" } }.mapNotNull { iv ->
            val a = iv.start ?: return@mapNotNull null
            val b = iv.end ?: return@mapNotNull null
            if (b > a) LapRange(a, b) else null
        }
    }

    /** Keeps the rider's choice (null: automatic) as the web app does, and finds the intervals again. */
    private suspend fun chooseIntervals(choice: Intervals.IntervalChoice?) {
        val rideId = _state.value.rideId
        val updated = (analyse ?: return)(choice)
        if (rideId.isBlank() || _state.value.readOnly) return
        store.put(
            DaftStore.STORE_RIDE_INTERVALS,
            buildJsonObject {
                put("id", rideId)
                put("choice", choice?.toJson() ?: JsonNull)
            },
        )
        _state.update {
            it.copy(
                intervalChoice = IntervalMode.fromWire(choice?.mode),
                markedStart = null,
                activeIntervalSource = updated.intervalSource,
                rideAnalysis = updated,
                runRepSets = updated.sets,
                cyclingEfforts = if (!it.isRun) Insights.efforts(updated, it.ftp) else emptyList(),
                cyclingReps = if (!it.isRun) Insights.reps(updated, it.ftp) else emptyList(),
                intervalBands = buildIntervalBands(updated.intervals, it.samples.size),
                expandedIntervalIndex = null,
                selectedRange = null,
            )
        }
        viewportState.reset()
    }

    private suspend fun removeInterval(index: Int) {
        val iv = _state.value.rideAnalysis?.intervals?.getOrNull(index)?.interval ?: return
        chooseIntervals(Intervals.IntervalChoice(IntervalMode.MINE.wireValue, marked().filter { it.start != iv.start || it.end != iv.end }))
    }

    private suspend fun tapChart(sample: Int) {
        val cur = _state.value
        if (cur.editingIntervals && cur.intervalChoice == IntervalMode.MINE) {
            val first = cur.markedStart
            _state.update { it.copy(markedStart = if (first == null) sample else null) }
            if (first == null) return
            val start = minOf(first, sample)
            val end = maxOf(first, sample) + 1
            if (end - start >= MIN_MARKED_S) chooseIntervals(Intervals.IntervalChoice(IntervalMode.MINE.wireValue, marked() + LapRange(start, end)))
            return
        }
        val i = cur.rideAnalysis?.intervals?.indexOfFirst { sample >= (it.interval.start ?: Int.MAX_VALUE) && sample < (it.interval.end ?: 0) } ?: -1
        val c = if (i >= 0) -1 else cur.rideAnalysis?.climbs?.indexOfFirst { sample >= it.climb.start && sample < it.climb.end } ?: -1
        if (i < 0 && c < 0) return
        _state.update {
            it.copy(expandedIntervalIndex = i.takeIf { i >= 0 }, selectedClimbIndex = c.takeIf { c >= 0 }, selectedRange = null, chartTaps = it.chartTaps + 1)
        }
    }

    private suspend fun removeAiNote(noteId: String) {
        val cur = _state.value
        val storeName = if (cur.isExternal) DaftStore.STORE_EXTERNAL_RIDES else DaftStore.STORE_RIDE_SUMMARIES
        store.change(storeName, cur.rideId) { existing ->
            val base = existing?.let { decodeSummary(it) } ?: return@change null
            encodeSummary(base.copy(aiNotes = base.aiNotes.filter { it.id != noteId }))
        }
        _state.update { st ->
            val left = st.aiNotes.filter { it.id != noteId }
            st.copy(aiNotes = left, summary = st.summary?.copy(aiNotes = left))
        }
    }

    private fun toggleIntervalExpanded(index: Int) {
        val cur = _state.value
        val iv = cur.rideAnalysis?.intervals?.getOrNull(index)?.interval ?: return
        if (cur.expandedIntervalIndex == index) {
            clearRangeSelection()
            return
        }
        val start = iv.start ?: return
        val end = iv.end ?: return
        focusRangeInternal(start, end, cur.samples.size)
        _state.update {
            it.copy(
                expandedIntervalIndex = index,
                selectedClimbIndex = null,
                selectedRange = MapProjection.clampSegmentHandles(start, end - 1, it.samples.size),
            )
        }
    }

    private fun selectClimb(index: Int) {
        val cur = _state.value
        val climb = cur.rideAnalysis?.climbs?.getOrNull(index)?.climb ?: return
        if (cur.selectedClimbIndex == index) {
            clearRangeSelection()
            return
        }
        focusRangeInternal(climb.start, climb.end, cur.samples.size)
        _state.update {
            it.copy(
                selectedClimbIndex = index,
                expandedIntervalIndex = null,
                selectedRange = MapProjection.clampSegmentHandles(climb.start, climb.end - 1, it.samples.size),
            )
        }
    }

    /** Public helper to focus/zoom an arbitrary sample index range with clamping. */
    fun focusRange(startIndex: Int, endIndex: Int) {
        val count = _state.value.samples.size
        if (count <= 0) return
        val clampedStart = startIndex.coerceIn(0, count - 1)
        val clampedEnd = endIndex.coerceIn(clampedStart + 1, count)
        focusRangeInternal(clampedStart, clampedEnd, count)
        _state.update {
            it.copy(
                selectedRange = MapProjection.clampSegmentHandles(clampedStart, clampedEnd - 1, count),
            )
        }
    }

    private fun focusRangeInternal(startIndex: Int, endIndex: Int, sampleCount: Int) {
        if (sampleCount <= 0) return
        val s = startIndex.coerceIn(0, sampleCount - 1)
        val e = endIndex.coerceIn(s + 1, sampleCount)
        viewportState.focusRange(s, e, sampleCount)
        cursorState.setFromIndex(s, sampleCount)
    }

    private fun clearRangeSelection() {
        viewportState.reset()
        _state.update {
            it.copy(
                expandedIntervalIndex = null,
                selectedClimbIndex = null,
                selectedRange = null,
            )
        }
    }

    private suspend fun saveRatings(rpe: Int?, feelRating: Int?) {
        val cur = _state.value
        val rideId = cur.rideId
        if (rideId.isBlank()) return
        val clampedRpe = rpe?.coerceIn(1, 10)
        val clampedFeel = feelRating?.coerceIn(1, 5)

        history.putRating(rideId, mapOf("rpe" to JsonPrimitive(clampedRpe), "rating" to JsonPrimitive(clampedFeel)))

        val storeName = if (cur.isExternal) DaftStore.STORE_EXTERNAL_RIDES else DaftStore.STORE_RIDE_SUMMARIES
        var updatedSummary: RideSummary? = null
        store.change(storeName, rideId) { existing ->
            val base = existing?.let { decodeSummary(it) } ?: cur.summary ?: return@change null
            val next = base.copy(rpe = clampedRpe, rating = clampedFeel)
            updatedSummary = next
            encodeSummary(next)
        }

        _state.update {
            it.copy(
                rpe = clampedRpe,
                feelRating = clampedFeel,
                summary = updatedSummary ?: it.summary?.copy(rpe = clampedRpe, rating = clampedFeel),
                statusMessage = text("kmp.analysis.ratingSaved", emptyMap()),
            )
        }
    }

    private suspend fun saveRiderNotes(notes: String) {
        val cur = _state.value
        val rideId = cur.rideId
        if (rideId.isBlank()) return
        val normalized = notes.trim().ifEmpty { null }
        val storeName = if (cur.isExternal) DaftStore.STORE_EXTERNAL_RIDES else DaftStore.STORE_RIDE_SUMMARIES
        var updatedSummary: RideSummary? = null
        store.change(storeName, rideId) { existing ->
            val base = existing?.let { decodeSummary(it) } ?: cur.summary ?: return@change null
            // Preserve base.aiNotes strictly untouched when updating rider notes.
            val next = base.copy(notes = normalized)
            updatedSummary = next
            encodeSummary(next)
        }

        _state.update {
            it.copy(
                riderNotes = normalized.orEmpty(),
                summary = updatedSummary ?: it.summary?.copy(notes = normalized),
                aiNotes = updatedSummary?.aiNotes ?: it.aiNotes,
                statusMessage = text("rnotes.saved", emptyMap()),
            )
        }
    }

    /** The gear chosen for the ride or for a copy merged into it: an id, `none`, or null for the default of the day. */
    private suspend fun chosenGear(kind: String, rideId: String, summary: RideSummary?): String? {
        val chosen = history.chosenGear(kind)
        return (listOf(rideId) + summary?.mergedIds.orEmpty()).firstNotNullOfOrNull { chosen[it] }
    }

    private suspend fun assignGear(bikeId: String? = null, shoeId: String? = null, updateBike: Boolean) {
        val cur = _state.value
        val rideId = cur.rideId
        if (rideId.isBlank()) return
        val kind = if (updateBike) RoomTrainingHistoryRepository.BIKE else RoomTrainingHistoryRepository.SHOE
        val value = if (updateBike) bikeId else shoeId
        // Back to the default: a choice made on a merged copy goes too.
        val ids = if (value == null) listOf(rideId) + cur.summary?.mergedIds.orEmpty() else listOf(rideId)
        ids.distinct().forEach { history.putRating(it, mapOf(kind to JsonPrimitive(value))) }
        _state.update {
            it.copy(
                assignedBikeId = if (updateBike) bikeId else it.assignedBikeId,
                assignedShoeId = if (!updateBike) shoeId else it.assignedShoeId,
                statusMessage = "Gear updated",
            )
        }
        onGearChanged()
    }

    private fun openCropDialog() {
        val cur = _state.value
        val timeline = cachedTimeline
        if (!cur.canCrop || timeline == null || timeline.durationS < CropRide.CROP_MIN_S) {
            _state.update { it.copy(statusMessage = "Cropping requires a raw FIT file of at least ${CropRide.CROP_MIN_S} s") }
            return
        }
        val total = timeline.durationS
        val previewDist = computePreviewDistance(cur.samples, 0, total)
        _state.update {
            it.copy(
                crop = CropPreviewState(
                    isOpen = true,
                    totalDurationSec = total,
                    startSec = 0,
                    endSec = total,
                    minDurationSec = CropRide.CROP_MIN_S,
                    previewDurationSec = total,
                    previewDistanceM = previewDist,
                    validationError = null,
                    confirmingOverwrite = false,
                ),
            )
        }
    }

    private fun updateCropBounds(startSec: Int, endSec: Int) {
        val cur = _state.value
        val total = cur.crop.totalDurationSec.coerceAtLeast(0)
        val clampedStart = startSec.coerceIn(0, total)
        val clampedEnd = endSec.coerceIn(clampedStart, total)
        val kept = clampedEnd - clampedStart
        val validationError = if (kept < CropRide.CROP_MIN_S) {
            "Keep at least ${CropRide.CROP_MIN_S} seconds of the activity"
        } else {
            null
        }
        val previewDist = computePreviewDistance(cur.samples, clampedStart, clampedEnd)
        _state.update {
            it.copy(
                crop = it.crop.copy(
                    startSec = clampedStart,
                    endSec = clampedEnd,
                    previewDurationSec = kept,
                    previewDistanceM = previewDist,
                    validationError = validationError,
                    confirmingOverwrite = false,
                ),
            )
        }
    }

    private fun requestCropConfirm() {
        val crop = _state.value.crop
        if (!crop.isOpen) return
        val kept = crop.endSec - crop.startSec
        if (kept < CropRide.CROP_MIN_S) {
            _state.update {
                it.copy(
                    crop = it.crop.copy(
                        validationError = "Keep at least ${CropRide.CROP_MIN_S} seconds of the activity",
                        confirmingOverwrite = false,
                    ),
                )
            }
            return
        }
        _state.update {
            it.copy(crop = it.crop.copy(validationError = null, confirmingOverwrite = true))
        }
    }

    private suspend fun applyCrop() {
        val cur = _state.value
        val crop = cur.crop
        val fitBytes = rawFitBytes
        val timeline = cachedTimeline
        val prevSummary = cur.summary
        if (fitBytes == null || timeline == null || prevSummary == null || cur.isExternal) {
            _state.update { it.copy(crop = it.crop.copy(validationError = "No raw FIT file available", confirmingOverwrite = false)) }
            return
        }

        val kept = crop.endSec - crop.startSec
        if (kept < CropRide.CROP_MIN_S) {
            _state.update {
                it.copy(
                    crop = it.crop.copy(
                        validationError = "Keep at least ${CropRide.CROP_MIN_S} seconds of the activity",
                        confirmingOverwrite = false,
                    ),
                )
            }
            return
        }

        _state.update { it.copy(crop = it.crop.copy(isApplying = true)) }
        try {
            val fromMs = timeline.startMs + crop.startSec.toLong() * 1000L
            val toMs = min(timeline.endMs, timeline.startMs + crop.endSec.toLong() * 1000L)
            val croppedBytes = CropRide.cropFit(fitBytes, fromMs, toMs)
            if (!FitCrc.checkIntegrity(croppedBytes)) {
                throw IllegalStateException("Cropped FIT file failed integrity check")
            }

            // The recording stays with the activity, so the crop can be undone. A second crop keeps the first one's.
            val kept0 = store.get(DaftStore.STORE_ACTIVITY, prevSummary.id)
            val original = kept0?.get(DaftStore.FIELD_ORIGINAL)
                ?: BackupTaggedJson.encodeTag(TaggedValue.BlobValue("application/octet-stream", fitBytes))
            saveFile(
                prevSummary,
                croppedBytes,
                fromMs,
                kept0.orEmpty() + mapOf(
                    DaftStore.FIELD_ORIGINAL to original,
                    DaftStore.FIELD_CROPPED to JsonObject(mapOf("fromMs" to JsonPrimitive(fromMs), "toMs" to JsonPrimitive(toMs))),
                ),
            )

            load(prevSummary.id)
            _state.update { it.copy(statusMessage = text("rcrop.saved", emptyMap())) }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    crop = it.crop.copy(
                        isApplying = false,
                        confirmingOverwrite = false,
                        validationError = t.message ?: text("views.analysisFailed", emptyMap()),
                    ),
                )
            }
        }
    }

    /** Writes [bytes] as the activity's file, with a summary read from it and the rider's own notes and gear kept. */
    private suspend fun saveFile(prevSummary: RideSummary, bytes: ByteArray, startMs: Long, record: Map<String, JsonElement>) {
        val cur = _state.value
        val decoded = FitRecords.readRide(bytes)
        val baseRecomputed = Summary.rideSummary(
            samples = decoded.samples,
            id = prevSummary.id,
            start = decoded.start ?: startMs,
            name = prevSummary.name,
            workoutId = prevSummary.workoutId,
            ftp = cur.ftp,
            weight = cur.weightKg,
            distance = decoded.distance,
            sport = decoded.sport ?: prevSummary.sport,
            subSport = decoded.subSport ?: prevSummary.subSport,
            lthr = prevSummary.lthr ?: cachedLthr?.toInt(),
            runningPace = prevSummary.runningPace,
            timeZone = timeZone,
        )

        val runExtra = if (RunAnalysis.isRunSport(baseRecomputed.sport)) {
            val thrSpd = prevSummary.runningPace?.takeIf { it > 0 }?.let { 1000.0 / it }
            RunAnalysis.analyseRun(decoded.samples, decoded.pauses, thrSpd)
        } else {
            null
        }

        val nextSummary = baseRecomputed.copy(
            source = prevSummary.source,
            onPhone = prevSummary.onPhone,
            hasFit = true,
            auukiRideId = prevSummary.auukiRideId,
            mergedIds = prevSummary.mergedIds,
            hidden = prevSummary.hidden,
            rating = prevSummary.rating,
            rpe = prevSummary.rpe,
            notes = prevSummary.notes,
            aiNotes = prevSummary.aiNotes,
            bikeId = prevSummary.bikeId,
            shoeId = prevSummary.shoeId,
            gapSpeed = runExtra?.gapSpeed ?: baseRecomputed.gapSpeed,
            ngp = runExtra?.ngp ?: baseRecomputed.ngp,
            runDecoupling = runExtra?.decoupling ?: baseRecomputed.runDecoupling,
            bestGap = runExtra?.bestGap ?: baseRecomputed.bestGap,
            bestPace = runExtra?.bestPace ?: baseRecomputed.bestPace,
            bestRunPower = runExtra?.bestRunPower ?: baseRecomputed.bestRunPower,
            dynamics = runExtra?.dynamics ?: baseRecomputed.dynamics,
            elevationGain = runExtra?.gain?.toDouble() ?: baseRecomputed.elevationGain,
            avgSpeed = runExtra?.avgSpeed ?: baseRecomputed.avgSpeed,
        )

        store.saveCroppedActivityAtomically(
            activityRecord = JsonObject(
                record + mapOf(
                    "id" to JsonPrimitive(prevSummary.id),
                    "name" to JsonPrimitive(prevSummary.name ?: cur.exportFileName),
                    "createdAt" to JsonPrimitive(decoded.start ?: startMs),
                    "size" to JsonPrimitive(bytes.size.toLong()),
                ),
            ),
            fitBlob = bytes,
            summaryRecord = encodeSummary(nextSummary),
            clearIntervalsId = prevSummary.id,
        )
    }

    /** The activity as it was recorded, before any crop. */
    private suspend fun undoCrop() {
        val summary = _state.value.summary ?: return
        try {
            val original = store.getActivityOriginal(summary.id) ?: return
            val record = store.get(DaftStore.STORE_ACTIVITY, summary.id).orEmpty() - DaftStore.FIELD_ORIGINAL - DaftStore.FIELD_CROPPED
            saveFile(summary, original, summary.start, record)
            load(summary.id)
            _state.update { it.copy(statusMessage = DaftStrings.t("rcrop.undone")) }
        } catch (t: Throwable) {
            _state.update { it.copy(statusMessage = t.message ?: "Could not undo the crop") }
        }
    }

    private suspend fun deleteCurrentRide() {
        val cur = _state.value
        val rideId = cur.rideId
        if (rideId.isBlank()) return
        val summary = cur.summary
        if (cur.isExternal) {
            store.deleteExternalRideAndIgnoreAtomically(
                idsToIgnore = summary?.mergedIds.orEmpty(),
                externalRideId = rideId,
                ignoredAt = summary?.start ?: 0L,
            )
        } else {
            store.deleteOwnRideAtomically(
                id = rideId,
                ignoredExternalIds = summary?.mergedIds.orEmpty(),
                ignoredAt = summary?.start ?: 0L,
            )
        }
        rawFitBytes = null
        cachedDecoded = null
        analyse = null
        cachedTimeline = null
        _state.update { it.copy(deleted = true, statusMessage = text("rpg.deleted", mapOf("kind" to text(if (it.isRun) "rpg.noun.run" else "rpg.noun.ride", emptyMap()).replaceFirstChar { c -> c.uppercase() }))) }
    }

    /** The GPS track with what was measured at each point, for the Route map's colouring and zoom view. */
    private fun buildRouteTrack(samples: List<RideSample>, ftp: Double, isRun: Boolean, runSpeed: List<Double?>?): RouteTrack {
        val pts = ArrayList<RouteTrackPoint>()
        samples.forEachIndexed { i, s ->
            val lat = s.lat ?: return@forEachIndexed
            val lon = s.lon ?: return@forEachIndexed
            if (!lat.isFinite() || !lon.isFinite()) return@forEachIndexed
            pts.add(RouteTrackPoint(lat, lon, s.distance, s.altitude, if (isRun) null else s.power, s.heartRate, runSpeed?.getOrNull(i) ?: s.speed, s.cadence, sampleIndex = i))
        }
        return RouteTrack(pts, ftp.takeIf { it > 0 && !isRun }, isRun)
    }

    private fun buildRoutePoints(samples: List<RideSample>, ftp: Double, isRun: Boolean): List<RouteMapPoint> {
        val out = ArrayList<RouteMapPoint>()
        for (s in samples) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue
            if (!lat.isFinite() || !lon.isFinite()) continue
            val colorArgb = if (!isRun && ftp > 0.0 && s.power != null && s.power!!.isFinite()) {
                ZONE_COLORS_ARGB[ChartMath.powerZoneFor(s.power!!, ftp).coerceIn(1, 7) - 1]
            } else {
                null
            }
            out.add(RouteMapPoint(latitude = lat, longitude = lon, colorArgb = colorArgb))
        }
        return out
    }

    private fun buildIntervalBands(
        intervals: List<RideAnalysis.AnalysedInterval>,
        sampleCount: Int,
    ): List<IntervalHighlightBand> {
        if (sampleCount <= 0) return emptyList()
        return intervals.mapNotNull { ai ->
            val iv = ai.interval
            if (iv.kind != "work") return@mapNotNull null
            val s = iv.start ?: return@mapNotNull null
            val e = iv.end ?: return@mapNotNull null
            val cs = s.coerceIn(0, sampleCount - 1)
            val ce = e.coerceIn(cs + 1, sampleCount)
            IntervalHighlightBand(
                startIndex = cs,
                endIndex = ce,
                label = iv.rep?.let { "Int $it" },
            )
        }
    }

    /** A best over a longer time counts for every shorter time too (stops between reps), as the web app. */
    private fun carryLongerBests(points: List<PowerDurationPoint>): List<PowerDurationPoint> {
        var carry = Double.NEGATIVE_INFINITY
        return points.asReversed().map { p ->
            if (p.watts >= carry) { carry = p.watts; p } else p.copy(watts = carry)
        }.asReversed()
    }

    private fun build90DayCurve(summaries: List<RideSummary>, today: String, days: Int = 90): List<PowerDurationPoint> {
        val mmp = RiderModel.meanMaximal(summaries, today, days = days)
        return mmp.entries
            .filter { it.key in 5..3600 && it.value != null && it.value!!.watts > 0.0 }
            .sortedBy { it.key }
            .map { PowerDurationPoint(it.key, it.value!!.watts) }
    }

    private fun computePreviewDistance(samples: List<RideSample>, startSec: Int, endSec: Int): Double? {
        if (samples.isEmpty()) return null
        val sIdx = startSec.coerceIn(0, samples.lastIndex)
        val eIdx = endSec.coerceIn(sIdx, samples.lastIndex)
        val d0 = (sIdx..eIdx).firstNotNullOfOrNull { samples[it].distance?.takeIf { v -> v.isFinite() } } ?: return null
        val d1 = (eIdx downTo sIdx).firstNotNullOfOrNull { samples[it].distance?.takeIf { v -> v.isFinite() } } ?: return null
        return max(0.0, d1 - d0)
    }

    private fun decodeSummary(obj: JsonObject): RideSummary =
        json.decodeFromJsonElement(RideSummary.serializer(), obj)

    private fun encodeSummary(summary: RideSummary): JsonObject =
        json.encodeToJsonElement(summary).jsonObject

    private fun safeFileSlug(raw: String): String =
        raw.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "ride" }

    companion object {
        /** Seconds: a shorter marked interval is a slip of the finger. */
        private const val MIN_MARKED_S = 5
        const val DEFAULT_FTP_W: Double = 250.0
        const val DEFAULT_WEIGHT_KG: Double = 75.0
        const val DEFAULT_WPRIME_J: Double = 20_000.0

        const val FTP_KV_KEY: String = "daft.rider.ftp"
        const val WPRIME_KV_KEY: String = "daft.rider.wprime"
        const val WEIGHT_KV_KEY: String = "daft.rider.weight"
        const val LTHR_KV_KEY: String = "daft.rider.lthr"
        const val LTHR_RUNNING_KV_KEY: String = "daft.rider.lthrRunning"
        /** Written by Garmin sync (GarminConnector.GARMIN_LTHR_KV_KEY): {"cycling":bpm,"running":bpm}. */
        const val GARMIN_LTHR_KV_KEY: String = "daft.rider.garminLthr"
        const val RUNNING_PACE_KV_KEY: String = "daft.rider.runningPace"

        // Matches dark zone palette hues from DaftTokens for non-Composable route coloring.
        /** The activity chart's Time | Dist choice, as Capacitor's 'ride-chart:x'. */
        const val CHART_X_KV_KEY = "daft.analysis.chartX"

        private val ZONE_COLORS_ARGB = longArrayOf(
            0xFF94A3B8L, // Z1
            0xFF38BDF8L, // Z2
            0xFF22C55EL, // Z3
            0xFFFACC15L, // Z4
            0xFFFB923CL, // Z5
            0xFFEF4444L, // Z6
            0xFFA855F7L, // Z7
        )
    }
}

/** What [AnalysisController.fileFetcher] got: the file is stored, or why not (null: nothing to say). */
data class RideFileResult(val stored: Boolean, val problem: String? = null)

/** What the store holds for a ride: the web app's `{mode, intervals}`, or the plain mode this app wrote before. */
private fun intervalChoiceOf(kept: JsonElement?): Intervals.IntervalChoice? {
    val obj = kept as? JsonObject
    val mode = IntervalMode.fromWire(((obj?.get("mode") ?: kept) as? JsonPrimitive)?.contentOrNull)
    if (mode == IntervalMode.AUTO) return null
    val own = (obj?.get("intervals") as? JsonArray).orEmpty().mapNotNull { iv ->
        val o = iv as? JsonObject ?: return@mapNotNull null
        val a = (o["start"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val b = (o["end"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        LapRange(a, b)
    }
    return Intervals.IntervalChoice(mode.wireValue, own)
}

private fun Intervals.IntervalChoice.toJson(): JsonObject = buildJsonObject {
    put("mode", mode)
    if (mode == IntervalMode.MINE.wireValue) {
        put("intervals", JsonArray(intervals.map { buildJsonObject { put("start", it.start); put("end", it.end) } }))
    }
}
