package fit.daft.feature.training.plan

import fit.daft.domain.tests.FitnessTests
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.charts.CourseProfilePoint
import fit.daft.training.model.ThresholdValues
import fit.daft.training.history.RiderThresholds
import fit.daft.training.history.CountedRides
import fit.daft.domain.date.LocalDates
import fit.daft.domain.model.Workout
import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.RunWorkouts
import fit.daft.domain.workouts.isRun
import fit.daft.domain.workouts.runMeters
import fit.daft.domain.workouts.timedFor
import fit.daft.domain.workouts.WorkoutFormats
import fit.daft.feature.training.TrainingConverters
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.fit.FitWorkout
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Season
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Unidirectional controller for Plan (Calendar with goal events, Workout Library with routes).
 * Preserves local-time `YYYY-MM-DD` keys via `LocalDates` and preserves `origin == "intervals"`.
 */
class PlanController(
    private val scope: CoroutineScope,
    private val store: DaftStore,
    private val repo: RoomTrainingHistoryRepository,
    private val todayProvider: () -> String,
    private val ftpProvider: () -> Double = { 250.0 },
    private val clockMs: () -> Long = { 0L },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
    /** For the load of activities without power, as Feed and Progress count it. */
    private val thresholds: RiderThresholds? = null,
    /** An activity was hidden, shown, rated or deleted from the day window. */
    private val onRidesChanged: suspend () -> Unit = {},
    /** The rider's own workouts and routes with the built-in ones, for Ride's picker. */
    private val onLibraryChanged: (List<Workout>) -> Unit = {},
) {
    /** The messages in the rider's language. */
    var text: (key: String, params: Map<String, Any?>) -> String = { key, params -> DaftStrings.t(key, params) }

    /** The rider's running threshold pace, seconds per km: how long a run's step by distance takes. */
    var thresholdPace: () -> Double? = { null }

    /** The built-in workouts and the fitness tests. The runs are last: the rides' ids are their places in the list. */
    private fun builtIns(): List<Workout> =
        BuiltInWorkouts.all() + FitnessTests.protocols(text) + (RunWorkouts.all() + FitnessTests.runThreshold(text)).map { it.timedFor(thresholdPace()) }
    private val _state = MutableStateFlow(
        PlanUiState(
            today = todayProvider(),
            anchor = todayProvider(),
        ),
    )
    val state: StateFlow<PlanUiState> = _state.asStateFlow()

    private var cachedPlan: List<PlanEntry> = emptyList()
    private var cachedRides: List<RideSummary> = emptyList()
    private var ownIds: Set<String> = emptySet()
    private var cachedAllLibrary: List<LibraryWorkoutItem> = emptyList()
    private var seqCounter: Int = 0

    fun dispatch(intent: PlanIntent) {
        scope.launch { handleIntent(intent) }
    }

    suspend fun handleIntent(intent: PlanIntent) {
        when (intent) {
            PlanIntent.Refresh -> refresh()
            is PlanIntent.SelectTab -> _state.update { it.copy(activeTab = intent.tab) }
            is PlanIntent.JumpToDay -> _state.update { it.copy(anchor = intent.day, anchorJumps = it.anchorJumps + 1) }
            is PlanIntent.ScrolledTo -> _state.update { it.copy(anchor = intent.day) }
            is PlanIntent.OpenMonth -> _state.update {
                it.copy(anchor = firstWeekDayOf(intent.monthStart), anchorJumps = it.anchorJumps + 1, calendarMode = CalendarMode.DAYS)
            }
            is PlanIntent.SetCalendarMode -> _state.update { it.copy(calendarMode = intent.mode, anchorJumps = it.anchorJumps + 1) }
            is PlanIntent.SelectDay -> selectDay(intent.day, intent.addGoal)
            is PlanIntent.ScheduleWorkout -> scheduleWorkout(intent.day, intent.workout)
            is PlanIntent.RescheduleEntry -> rescheduleEntry(intent.entryId, intent.newDay)
            is PlanIntent.MarkEntryDone -> markEntryDone(intent.entryId, intent.rideId)
            is PlanIntent.DeletePlanEntry -> deletePlanEntry(intent.entryId)
            is PlanIntent.SetLibraryQuery -> {
                _state.update { it.copy(libraryQuery = intent.query) }
                applyLibraryFilters()
            }
            is PlanIntent.SetLibraryCategory -> {
                _state.update { it.copy(selectedCategory = intent.category) }
                applyLibraryFilters()
            }
            is PlanIntent.SetLibraryKind -> {
                _state.update { it.copy(libraryKind = intent.kind, selectedCategory = null) }
                applyLibraryFilters()
            }
            is PlanIntent.SetLibrarySport -> {
                _state.update { it.copy(librarySport = intent.sport, selectedCategory = null) }
                applyLibraryFilters()
            }
            is PlanIntent.SetDurationBand -> {
                _state.update { it.copy(durationBand = intent.band) }
                applyLibraryFilters()
            }
            is PlanIntent.SetRideHidden -> setRideHidden(intent.rideId, intent.hidden)
            is PlanIntent.DeleteRide -> deleteRide(intent.rideId)
            is PlanIntent.RateRide -> rateRide(intent.rideId, intent.rpe)
            is PlanIntent.ImportWorkoutFile -> importWorkoutFile(intent.fileName, intent.bytes)
            is PlanIntent.OpenWorkoutEditor -> _state.update { it.copy(editingWorkout = intent.workout) }
            is PlanIntent.SaveCustomWorkout -> {
                saveCustomWorkout(intent.workout)
                _state.update { it.copy(notice = PlanNotice("ed.saved")) }
            }
            is PlanIntent.DeleteCustomWorkout -> deleteCustomWorkout(intent.workoutId)
            is PlanIntent.SaveGoalEvent -> saveGoalEvent(intent.day, intent.data, intent.existingEntryId)
            PlanIntent.DismissMessage -> _state.update { it.copy(notice = null, errorMessage = null) }
        }
    }

    suspend fun refresh() {
        val today = todayProvider()
        val ftp = ftpProvider()
        _state.update { it.copy(loading = true, today = today) }
        try {
            val allPlan = repo.planEntries().filterNot { it.deleted }
            val ignored = repo.ignoredExternalIds()
            val own = repo.ownSummaries()
            val ext = repo.externalRides().filterNot { it.id in ignored }
            val hiddenIds = repo.hiddenRideIds()
            val merged = Merge.mergeRides(own, ext).map { it.copy(hidden = it.hidden || it.id in hiddenIds) }
            val rides = CountedRides.withLoad(
                merged,
                repo.rideRatings(),
                thresholds?.byDay(ftp) ?: { ThresholdValues(ftp = ftp) },
                repo.wellnessDays().associateBy { it.day },
            )
            ownIds = own.mapTo(HashSet()) { it.id }

            cachedPlan = allPlan
            cachedRides = rides

            val (routeRows, workoutRows) = store.read(DaftStore.STORE_WORKOUTS).partition(RouteRows::isRoute)
            val customWorkouts = workoutRows.mapNotNull { row ->
                runCatching {
                    val id = row["id"]?.jsonPrimitive?.contentOrNull
                    val simple = json.decodeFromJsonElement(SimpleWorkout.serializer(), row)
                    TrainingConverters.fromSimpleWorkout(simple.copy(id = id ?: simple.id)).timedFor(thresholdPace())
                }.getOrNull()
            }
            val routeItems = routeRows.mapNotNull(RouteRows::fromRow).map { w ->
                LibraryWorkoutItem(
                    id = w.id ?: "route_${w.meta.name.hashCode()}",
                    workout = w,
                    isBuiltIn = false,
                    category = w.meta.category,
                    durationSec = 0,
                    estimatedTss = null,
                    blocks = emptyList(),
                    route = w.pointsSimplified.orEmpty().map { CourseProfilePoint(it.distance, it.y, it.slope) },
                )
            }

            val builtInItems = builtIns().mapIndexed { idx, w ->
                val simple = TrainingConverters.toSimpleWorkout(w)
                LibraryWorkoutItem(
                    id = w.id ?: "builtin_$idx",
                    workout = w,
                    isBuiltIn = true,
                    category = w.meta.category.ifBlank { "General" },
                    durationSec = TrainingConverters.workoutDurationSec(w),
                    estimatedTss = Plan.plannedTss(simple, ftp),
                    blocks = TrainingConverters.buildProfileBlocks(w, ftp),
                    runMeters = if (w.isRun) w.runMeters(thresholdPace()) else null,
                )
            }
            val customItems = customWorkouts.map { w ->
                val simple = TrainingConverters.toSimpleWorkout(w)
                LibraryWorkoutItem(
                    id = w.id ?: "custom_${w.meta.name.hashCode()}",
                    workout = w,
                    isBuiltIn = false,
                    category = w.meta.category.ifBlank { "Custom" },
                    durationSec = TrainingConverters.workoutDurationSec(w),
                    estimatedTss = Plan.plannedTss(simple, ftp),
                    blocks = TrainingConverters.buildProfileBlocks(w, ftp),
                    runMeters = if (w.isRun) w.runMeters(thresholdPace()) else null,
                )
            }
            cachedAllLibrary = customItems + builtInItems + routeItems
            onLibraryChanged(cachedAllLibrary.map { it.workout })
            val selDay = _state.value.selectedDay

            _state.update {
                it.copy(
                    loading = false,
                    ftp = ftp,
                    thresholdPace = thresholdPace(),
                    planByDay = allPlan.groupBy { e -> e.day },
                    ridesByDay = rides.filterNot { r -> r.hidden }.groupBy { r -> r.day },
                    goalEvents = Season.goalEventsFromPlan(allPlan),
                    dayEntries = if (selDay != null) allPlan.filter { e -> e.day == selDay } else emptyList(),
                    dayRides = if (selDay != null) rides.filter { r -> r.day == selDay } else emptyList(),
                    allWorkouts = customItems + builtInItems,
                    hasRoutes = routeItems.isNotEmpty(),
                    errorMessage = null,
                )
            }
            applyLibraryFilters()
        } catch (t: Throwable) {
            _state.update { it.copy(loading = false, errorMessage = text("kmp.load.failed", mapOf("why" to t.message))) }
        }
    }

    /** The month's first week that is mostly in it: with a 1st on Friday to Sunday, the Monday after. */
    private fun firstWeekDayOf(monthStart: String): String {
        val first = LocalDates.monthStart(monthStart)
        val monday = LocalDates.weekStart(first)
        return if (LocalDates.addDays(monday, 3) < first) LocalDates.addDays(monday, 7) else first
    }

    private fun selectDay(day: String?, addGoal: Boolean) {
        _state.update {
            it.copy(
                selectedDay = day,
                addingGoal = day != null && addGoal,
                dayEntries = if (day != null) cachedPlan.filter { e -> e.day == day } else emptyList(),
                dayRides = if (day != null) cachedRides.filter { r -> r.day == day } else emptyList(),
            )
        }
    }

    private suspend fun setRideHidden(rideId: String, hidden: Boolean) {
        repo.setRideHidden(rideId, hidden)
        refresh()
        _state.update { it.copy(notice = if (hidden) PlanNotice("dd.hidden", undo = PlanIntent.SetRideHidden(rideId, false)) else null) }
        onRidesChanged()
    }

    private suspend fun rateRide(rideId: String, rpe: Int?) {
        val old = store.get(DaftStore.STORE_RIDE_RATINGS, rideId) ?: JsonObject(emptyMap())
        val fields = old - "rpe" + ("id" to JsonPrimitive(rideId))
        store.put(DaftStore.STORE_RIDE_RATINGS, JsonObject(if (rpe == null) fields else fields + ("rpe" to JsonPrimitive(rpe.coerceIn(1, 10)))))
        refresh()
        onRidesChanged()
    }

    private suspend fun deleteRide(rideId: String) {
        val ride = cachedRides.firstOrNull { it.id == rideId } ?: return
        if (rideId in ownIds) {
            store.deleteOwnRideAtomically(id = rideId, ignoredExternalIds = ride.mergedIds, ignoredAt = clockMs())
        } else {
            store.deleteExternalRideAndIgnoreAtomically(idsToIgnore = ride.mergedIds, externalRideId = rideId, ignoredAt = clockMs())
        }
        refresh()
        onRidesChanged()
    }

    suspend fun scheduleWorkout(day: String, workout: Workout): PlanEntry {
        val now = clockMs()
        val id = "plan_${now}_${++seqCounter}"
        val entry = PlanEntry(
            id = id,
            day = day,
            origin = "auuki",
            kind = "workout",
            workout = TrainingConverters.toSimpleWorkout(workout),
            updatedAt = now,
            deleted = false,
        )
        repo.savePlanEntry(entry)
        refresh()
        _state.update { it.copy(notice = PlanNotice("kmp.plan.scheduled", mapOf("name" to workout.meta.name), day = day)) }
        return entry
    }

    suspend fun rescheduleEntry(entryId: String, newDay: String): Boolean {
        val existing = cachedPlan.firstOrNull { it.id == entryId }
            ?: repo.planEntries().firstOrNull { it.id == entryId && !it.deleted }
            ?: return false
        // Preserve exact origin (including "intervals") on reschedule.
        val updated = existing.copy(day = newDay, updatedAt = clockMs(), dirty = true)
        repo.savePlanEntry(updated)
        refresh()
        _state.update { it.copy(notice = PlanNotice("kmp.plan.moved", day = newDay, undo = PlanIntent.RescheduleEntry(entryId, existing.day).takeIf { existing.day != newDay })) }
        return true
    }

    suspend fun planEntries(): List<PlanEntry> = repo.planEntries()

    /** Puts another workout in the place of the entry's own: an easier version, or the first one back. */
    suspend fun replaceWorkout(entryId: String, workout: SimpleWorkout): Boolean {
        val existing = repo.planEntries().firstOrNull { it.id == entryId && !it.deleted } ?: return false
        repo.savePlanEntry(existing.copy(workout = workout, updatedAt = clockMs(), dirty = true))
        refresh()
        return true
    }

    suspend fun markEntryDone(entryId: String, rideId: String?): Boolean {
        val existing = cachedPlan.firstOrNull { it.id == entryId }
            ?: repo.planEntries().firstOrNull { it.id == entryId && !it.deleted }
            ?: return false
        val updated = existing.copy(rideId = rideId ?: "manual_done", updatedAt = clockMs(), dirty = true)
        repo.savePlanEntry(updated)
        refresh()
        return true
    }

    suspend fun deletePlanEntry(entryId: String) {
        val existing = cachedPlan.firstOrNull { it.id == entryId }
            ?: repo.planEntries().firstOrNull { it.id == entryId }
        if (existing != null) {
            repo.savePlanEntry(existing.copy(deleted = true, updatedAt = clockMs(), dirty = true))
        } else {
            store.remove(DaftStore.STORE_PLAN, entryId)
        }
        refresh()
    }

    suspend fun importWorkoutFile(fileName: String, bytes: ByteArray): Workout? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val parsed: Workout? = runCatching {
            when (ext) {
                // A structured workout, else a course to ride.
                "fit" -> runCatching { FitWorkout.workoutFromFit(bytes, ftp = ftpProvider(), fallbackName = fileName.substringBeforeLast('.'), thresholdPaceSecPerKm = thresholdPace()) }.getOrNull()
                    ?.let { TrainingConverters.fromSimpleWorkout(it) } ?: RouteRows.fromFile(bytes, fileName)
                "gpx", "tcx" -> RouteRows.fromFile(bytes, fileName)
                else -> wattsAsFtpShare(WorkoutFormats.parseToWorkout(bytes.decodeToString(), fileName))
            }
        }.getOrNull()

        if (parsed == null) {
            _state.update { it.copy(errorMessage = text("kmp.file.unreadable", mapOf("file" to fileName))) }
            return null
        }
        // The file's own id may be taken by another workout: an imported one is always new.
        val withId = parsed.copy(id = "wkt_${clockMs()}_${++seqCounter}")
        saveCustomWorkout(withId)
        _state.update { it.copy(notice = PlanNotice("kmp.plan.imported", mapOf("name" to withId.meta.name)), libraryKind = if (withId.points != null) LibraryKind.ROUTES else LibraryKind.WORKOUTS) }
        applyLibraryFilters()
        return withId
    }

    /**
     * An .erg in watts without its own FTP reads as hundreds of times FTP: its watts are taken against
     * the rider's FTP, so the trainer asks for the watts in the file.
     */
    private fun wattsAsFtpShare(w: Workout): Workout {
        val top = w.intervals.flatMap { it.steps }.maxOfOrNull { maxOf(it.power ?: 0.0, it.powerStart ?: 0.0, it.powerEnd ?: 0.0) } ?: 0.0
        if (top <= 10.0) return w
        val ftp = ftpProvider().takeIf { it > 0.0 } ?: return w
        return w.copy(
            intervals = w.intervals.map { iv ->
                iv.copy(power = iv.power?.div(ftp), steps = iv.steps.map { it.copy(power = it.power?.div(ftp), powerStart = it.powerStart?.div(ftp), powerEnd = it.powerEnd?.div(ftp)) })
            },
        )
    }

    suspend fun saveCustomWorkout(workout: Workout): String {
        val now = clockMs()
        val id = workout.id?.takeIf { it.isNotBlank() } ?: "wkt_${now}_${++seqCounter}"
        if (workout.points != null) {
            store.put(DaftStore.STORE_WORKOUTS, RouteRows.toRow(workout, id, now))
            refresh()
            return id
        }
        saveSimpleWorkout(TrainingConverters.toSimpleWorkout(workout.copy(id = id)))
        _state.update { it.copy(editingWorkout = null) }
        return id
    }

    fun builtInWorkouts(): List<SimpleWorkout> = builtIns().map(TrainingConverters::toSimpleWorkout)

    /** Puts a workout with an id in the library as it is. */
    suspend fun saveSimpleWorkout(simple: SimpleWorkout) {
        val obj = json.encodeToJsonElement(SimpleWorkout.serializer(), simple).jsonObject
        val withId = JsonObject(obj + ("updatedAt" to JsonPrimitive(clockMs())))
        store.put(DaftStore.STORE_WORKOUTS, withId)
        refresh()
    }

    suspend fun deleteCustomWorkout(workoutId: String) {
        store.remove(DaftStore.STORE_WORKOUTS, workoutId)
        refresh()
    }

    suspend fun saveGoalEvent(day: String, data: GoalEventData, existingEntryId: String? = null): PlanEntry {
        val now = clockMs()
        val id = existingEntryId ?: "goal_${now}_${++seqCounter}"
        val existing = existingEntryId?.let { eid -> cachedPlan.firstOrNull { it.id == eid } }
        val entry = PlanEntry(
            id = id,
            day = day,
            origin = existing?.origin ?: "auuki",
            kind = "event",
            event = Season.normalizeGoalEvent(data),
            updatedAt = now,
            deleted = false,
            dirty = true,
        )
        repo.savePlanEntry(entry)
        refresh()
        return entry
    }

    private fun applyLibraryFilters() {
        val st = _state.value
        val q = st.libraryQuery.trim().lowercase()
        val routes = st.libraryKind == LibraryKind.ROUTES
        val ofKind = cachedAllLibrary.filter { it.isRoute == routes && (routes || st.librarySport.takes(it.isRun)) }
        val filtered = ofKind.filter { item ->
            (st.selectedCategory == null || item.category == st.selectedCategory) &&
                (routes || item.durationSec in st.durationBand.range) &&
                (q.isEmpty() || listOf(item.workout.meta.name, item.workout.meta.description, item.category).any { q in it.lowercase() })
        }
        _state.update { it.copy(libraryWorkouts = filtered, categories = ofKind.map { item -> item.category }.distinct().sorted()) }
    }
}
