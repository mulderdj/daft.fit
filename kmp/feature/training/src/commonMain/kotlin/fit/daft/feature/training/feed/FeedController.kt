package fit.daft.feature.training.feed

import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.training.model.Sports
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.history.Gear
import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitCrc
import fit.daft.fit.LocalActivity
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.fit.FitImport
import fit.daft.training.fit.FitRecords
import fit.daft.training.fit.TrackActivity
import fit.daft.training.history.CountedRides
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Progress
import fit.daft.training.history.Season
import fit.daft.training.analysis.Insights
import fit.daft.training.history.Readiness
import fit.daft.training.history.RidePreview
import fit.daft.training.history.RiderThresholds
import fit.daft.training.history.Summary
import fit.daft.training.history.Wellness
import fit.daft.training.model.RideSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Unidirectional controller for the Training Feed screen:
 * - Readiness banner (`Readiness.readiness`) + today's planned workout
 * - Deduplicated feed (`Merge.mergeRides`) respecting `hiddenRides` & `ignoredExternalIds`
 * - Ride preview sparklines/routes, load source badges, gear tags
 * - Hide/unhide, atomic delete (recording external IDs in `ignoredExternalIds`), and `.fit`/`.gpx`/`.tcx` import
 */
class FeedController(
    private val scope: CoroutineScope,
    private val store: DaftStore,
    private val repo: RoomTrainingHistoryRepository,
    private val kvStore: KeyValueStore,
    private val todayProvider: () -> String,
    private val ftpProvider: () -> Double = { 250.0 },
    private val weightProvider: () -> Double = { 75.0 },
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    private val clockMs: () -> Long = { 0L },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
) {
    /** The messages in the rider's language. */
    var text: (key: String, params: Map<String, Any?>) -> String = { key, params -> DaftStrings.t(key, params) }

    private val thresholds = RiderThresholds(kvStore, todayProvider)
    private val previewCache = HashMap<String, RidePreview.RidePreviewData>()

    private val _state = MutableStateFlow(FeedUiState(today = todayProvider()))
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    private var cachedAllItems: List<FeedRideItem> = emptyList()

    fun dispatch(intent: FeedIntent) {
        scope.launch { handleIntent(intent) }
    }

    suspend fun handleIntent(intent: FeedIntent) {
        when (intent) {
            FeedIntent.Refresh -> refresh()
            is FeedIntent.SetSportFilter -> {
                _state.update { it.copy(sportFilter = intent.filter) }
                applyFilters()
            }
            is FeedIntent.SetSearchQuery -> {
                _state.update { it.copy(searchQuery = intent.query) }
                applyFilters()
            }
            FeedIntent.ToggleShowHidden -> {
                _state.update { it.copy(showHidden = !it.showHidden) }
                applyFilters()
            }
            is FeedIntent.HideRide -> {
                repo.setRideHidden(intent.id, intent.hidden)
                refresh()
            }
            is FeedIntent.DeleteRide -> deleteRide(intent.item)
            is FeedIntent.ImportActivityFile -> importActivityFile(intent.fileName, intent.bytes)
            FeedIntent.DismissMessage -> _state.update { it.copy(imported = null, errorMessage = null) }
        }
    }

    /** Next up as in Capacitor: the next 3 planned workouts from today, then the next goal event. */
    private fun nextUpRows(plan: List<fit.daft.training.model.PlanEntry>, today: String, ftp: Double): List<FeedNextUp> {
        val next = plan
            .filter { !it.deleted && !Season.isGoalEvent(it) && it.day >= today && Plan.planStatus(it, today) == "planned" }
            .sortedBy { it.day }
            .take(3)
            .map { e ->
                FeedNextUp(
                    day = e.day,
                    title = e.workout?.meta?.name,
                    tss = e.workout?.let { w -> Plan.plannedTss(w, ftp)?.roundToInt() },
                )
            }
        val goal = runCatching { Season.goalEventsFromPlan(plan) }.getOrDefault(emptyList())
            .filter { it.day >= today }
            .minByOrNull { it.day }
        return if (goal != null) next + FeedNextUp(goal.day, goal.name, goalPriority = goal.priority) else next
    }

    suspend fun refresh() {
        val today = todayProvider()
        val ftp = ftpProvider()
        _state.update { it.copy(loading = true, today = today) }
        try {
            val own = repo.ownSummaries()
            val ignored = repo.ignoredExternalIds()
            val hiddenIds = repo.hiddenRideIds()
            val external = repo.externalRides().filterNot { it.id in ignored }
            val plan = repo.planEntries()
            val wellness = repo.wellnessDays()
            val bikes = repo.bikes()
            val shoes = repo.shoes()
            val chosenBikes = repo.chosenGear(RoomTrainingHistoryRepository.BIKE)
            val chosenShoes = repo.chosenGear(RoomTrainingHistoryRepository.SHOE)

            val ownIds = own.map { it.id }.toSet()
            val merged = Merge.mergeRides(own, external)
                .sortedWith(compareByDescending<RideSummary> { it.day }.thenByDescending { it.start })

            val wellnessByDay = wellness.associateBy { it.day }
            // Every ride by its effective load, as Progress counts it (Capacitor: history.summaries)
            val counted = CountedRides.withLoad(merged, repo.rideRatings(), thresholds.byDay(ftp), wellnessByDay)
            val visibleForReadiness = counted.filterNot { it.id in hiddenIds || it.hidden }
            val verdict = Readiness.readiness(today = today, days = wellness, summaries = visibleForReadiness)
            val todayPlanned = plan.firstOrNull { !it.deleted && it.day == today && it.workout != null && Plan.planStatus(it, today) == "planned" }
            val week = Progress.weekCompare(visibleForReadiness, today)
            val weekNotes = runCatching {
                Insights.weeklySummary(visibleForReadiness, plan, today, if (ftp > 0.0) ftp else 250.0).items
            }.getOrDefault(emptyList())
            val nextUp = nextUpRows(plan, today, ftp)

            val items = merged.zip(counted) { s, load ->
                val isHidden = s.id in hiddenIds || s.hidden
                val isExternal = s.id !in ownIds && !s.source.isNullOrEmpty() && s.source != "fit"
                val preview = previewCache[s.id] ?: loadPreviewIfAvailable(s.id)?.also { previewCache[s.id] = it }
                val gear = when {
                    RunAnalysis.isRunSport(s.sport) -> Gear.shoeOf(s, shoes, chosenShoes)?.name
                    Sports.familyOf(s) == "cycling" -> Gear.bikeOf(s, bikes, chosenBikes)?.name
                    else -> null
                }
                FeedRideItem(
                    summary = s.copy(hidden = isHidden),
                    effectiveTss = load.tss ?: 0.0,
                    loadSource = load.loadSource.orEmpty(),
                    isExternal = isExternal,
                    isHidden = isHidden,
                    preview = preview,
                    gearLabel = gear,
                )
            }

            cachedAllItems = items
            _state.update {
                it.copy(
                    loading = false,
                    readiness = verdict,
                    hasWellness = wellness.isNotEmpty(),
                    todayHard = Readiness.isHard(todayPlanned?.workout, ftp),
                    todayPlanned = todayPlanned,
                    week = week,
                    weekNotes = weekNotes,
                    nextUp = nextUp,
                    totalCount = items.size,
                    errorMessage = null,
                )
            }
            applyFilters()
        } catch (t: Throwable) {
            _state.update { it.copy(loading = false, errorMessage = text("kmp.load.failed", mapOf("why" to t.message))) }
        }
    }

    private fun applyFilters() {
        val st = _state.value
        val q = st.searchQuery.trim().lowercase()
        val filtered = cachedAllItems.filter { item ->
            if (!st.showHidden && item.isHidden) return@filter false
            val matchesSport = when (st.sportFilter) {
                FeedSportFilter.ALL -> true
                FeedSportFilter.CYCLING -> Merge.isCycling(item.summary)
                FeedSportFilter.RUNNING -> item.summary.sport.lowercase().contains("run")
                FeedSportFilter.OTHER -> !Merge.isCycling(item.summary) && !item.summary.sport.lowercase().contains("run")
            }
            if (!matchesSport) return@filter false
            if (q.isEmpty()) return@filter true
            val hay = buildString {
                append(item.summary.name.orEmpty()).append(' ')
                append(item.summary.sport).append(' ')
                append(item.summary.day).append(' ')
                append(item.gearLabel.orEmpty())
            }.lowercase()
            hay.contains(q)
        }
        _state.update { it.copy(rides = filtered) }
    }

    suspend fun deleteRide(item: FeedRideItem) {
        val now = clockMs()
        if (item.isExternal) {
            store.deleteExternalRideAndIgnoreAtomically(
                idsToIgnore = item.summary.mergedIds,
                externalRideId = item.summary.id,
                ignoredAt = now,
            )
        } else {
            store.deleteOwnRideAtomically(
                id = item.summary.id,
                ignoredExternalIds = item.summary.mergedIds,
                ignoredAt = now,
            )
        }
        previewCache.remove(item.summary.id)
        refresh()
    }

    suspend fun importActivityFile(fileName: String, bytes: ByteArray): FitImport.ImportResult =
        importActivityFiles(listOf(suspend { fileName to bytes }))

    /** Reads the files one by one (each is only opened when its turn comes), and says how far it is. */
    suspend fun importActivityFiles(files: List<suspend () -> Pair<String, ByteArray>?>): FitImport.ImportResult {
        val starts = (repo.ownSummaries() + repo.externalRides()).map { it.start }.filter { it > 0L }.toMutableList()
        var result = FitImport.ImportResult()
        try {
            files.forEachIndexed { i, open ->
                _state.update { it.copy(importing = i to files.size, imported = null) }
                val (name, bytes) = open() ?: return@forEachIndexed
                val one = when (name.substringAfterLast('.', "").lowercase()) {
                    "fit" -> importFitBytes(name, bytes, starts)
                    "gpx", "tcx" -> importTrackText(name, bytes.decodeToString(), starts)
                    else -> FitImport.ImportResult(unreadable = listOf(name))
                }
                one.added.forEach { id -> id.removePrefix("imp_").toLongOrNull()?.let(starts::add) }
                result += one
            }
        } finally {
            _state.update { it.copy(importing = null) }
        }
        refresh()
        _state.update { it.copy(imported = result) }
        return result
    }

    private suspend fun importFitBytes(
        fileName: String,
        bytes: ByteArray,
        existingStarts: List<Long>,
    ): FitImport.ImportResult {
        if (bytes.isEmpty() || !FitCrc.checkIntegrity(bytes)) {
            return FitImport.ImportResult(unreadable = listOf(fileName))
        }
        val decoded = runCatching { FitRecords.readRide(bytes) }.getOrNull()
            ?: return FitImport.ImportResult(unreadable = listOf(fileName))
        if (decoded.samples.isEmpty()) {
            return FitImport.ImportResult(unreadable = listOf(fileName))
        }
        val startMs = decoded.start ?: clockMs()
        if (FitImport.isDuplicateStart(startMs, existingStarts)) {
            return FitImport.ImportResult(skipped = listOf(fileName))
        }
        val name = FitImport.workoutName(bytes) ?: FitImport.baseName(fileName)
        val id = "imp_$startMs"
        val summary = Summary.rideSummary(
            samples = decoded.samples,
            id = id,
            start = startMs,
            name = name,
            ftp = decoded.ftp ?: ftpProvider(),
            weight = weightProvider(),
            distance = decoded.distance,
            sport = decoded.sport ?: "cycling",
            subSport = decoded.subSport,
            timeZone = timeZone,
        ).copy(hasFit = true, onPhone = true)

        val activityRecord = buildJsonObject {
            put("id", id)
            put("name", name)
            put("createdAt", startMs)
            put("size", bytes.size.toLong())
        }
        val summaryJson = json.encodeToJsonElement(RideSummary.serializer(), summary).jsonObject
        store.put(DaftStore.STORE_ACTIVITY, activityRecord, fitBlob = bytes)
        store.put(DaftStore.STORE_RIDE_SUMMARIES, summaryJson)
        previewCache[id] = RidePreview.ridePreview(decoded.samples)
        return FitImport.ImportResult(added = listOf(id))
    }

    private suspend fun importTrackText(
        fileName: String,
        text: String,
        existingStarts: List<Long>,
    ): FitImport.ImportResult {
        val track = TrackActivity.activityFromTrack(text, fileName)
            ?: return FitImport.ImportResult(unreadable = listOf(fileName))
        if (track.samples.isEmpty()) {
            return FitImport.ImportResult(unreadable = listOf(fileName))
        }
        if (FitImport.isDuplicateStart(track.start, existingStarts)) {
            return FitImport.ImportResult(skipped = listOf(fileName))
        }
        val name = FitImport.baseName(fileName)
        val id = "imp_${track.start}"
        val sport = track.sport ?: "cycling"
        val fitRecords = track.samples.mapIndexed { i, s ->
            FitActivityItem.Record(
                timestamp = track.start + i * 1_000L,
                positionLat = s.lat,
                positionLong = s.lon,
                altitude = s.altitude,
                heartRate = s.heartRate,
                cadence = s.cadence,
                power = s.power,
                speed = s.speed,
                distance = s.distance,
            )
        }
        val fitBytes = LocalActivity.encode(
            FitActivityInput(
                records = fitRecords,
                ftp = ftpProvider(),
                sport = sport,
                fallbackNowMs = track.start,
            ),
        )
        val summary = Summary.rideSummary(
            samples = track.samples,
            id = id,
            start = track.start,
            name = name,
            ftp = ftpProvider(),
            weight = weightProvider(),
            distance = track.distance,
            sport = sport,
            timeZone = timeZone,
        ).copy(hasFit = true, onPhone = true)

        val activityRecord = buildJsonObject {
            put("id", id)
            put("name", name)
            put("createdAt", track.start)
            put("size", fitBytes.size.toLong())
        }
        val summaryJson = json.encodeToJsonElement(RideSummary.serializer(), summary).jsonObject
        store.put(DaftStore.STORE_ACTIVITY, activityRecord, fitBlob = fitBytes)
        store.put(DaftStore.STORE_RIDE_SUMMARIES, summaryJson)
        previewCache[id] = RidePreview.ridePreview(track.samples)
        return FitImport.ImportResult(added = listOf(id))
    }

    private suspend fun loadPreviewIfAvailable(id: String): RidePreview.RidePreviewData? {
        val blob = runCatching { store.getActivityFitBlob(id) }.getOrNull() ?: return null
        if (blob.isEmpty()) return null
        return runCatching {
            val ride = FitRecords.readRide(blob)
            if (ride.samples.isEmpty()) null else RidePreview.ridePreview(ride.samples)
        }.getOrNull()
    }
}
