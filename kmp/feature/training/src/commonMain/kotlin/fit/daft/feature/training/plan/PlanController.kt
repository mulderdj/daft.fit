package fit.daft.feature.training.plan

import fit.daft.domain.date.LocalDates
import fit.daft.domain.model.Workout
import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.WorkoutFormats
import fit.daft.feature.training.TrainingConverters
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.fit.FitWorkout
import fit.daft.training.history.LoadSources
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
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Unidirectional controller for Plan (Calendar, Workout Library, and Season).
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
) {
    private val builtIns: List<Workout> = BuiltInWorkouts.all()
    private val _state = MutableStateFlow(
        PlanUiState(
            today = todayProvider(),
            visibleMonthAnchor = LocalDates.monthStart(todayProvider()),
        ),
    )
    val state: StateFlow<PlanUiState> = _state.asStateFlow()

    private var cachedPlan: List<PlanEntry> = emptyList()
    private var cachedRides: List<RideSummary> = emptyList()
    private var cachedAllLibrary: List<LibraryWorkoutItem> = emptyList()
    private var seqCounter: Int = 0

    fun dispatch(intent: PlanIntent) {
        scope.launch { handleIntent(intent) }
    }

    suspend fun handleIntent(intent: PlanIntent) {
        when (intent) {
            PlanIntent.Refresh -> refresh()
            is PlanIntent.SelectTab -> _state.update { it.copy(activeTab = intent.tab) }
            is PlanIntent.NavigateMonth -> navigateMonth(intent.deltaMonths)
            is PlanIntent.JumpToMonth -> jumpToMonth(intent.monthStart)
            is PlanIntent.SetCalendarMode -> _state.update {
                it.copy(calendarMode = intent.mode, yearMonths = buildYearMonths(it.visibleMonthAnchor, it.today, cachedPlan, cachedRides))
            }
            is PlanIntent.SelectDay -> selectDay(intent.day)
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
            is PlanIntent.ImportWorkoutFile -> importWorkoutFile(intent.fileName, intent.bytes)
            is PlanIntent.OpenWorkoutEditor -> _state.update { it.copy(editingWorkout = intent.workout) }
            is PlanIntent.SaveCustomWorkout -> saveCustomWorkout(intent.workout)
            is PlanIntent.DeleteCustomWorkout -> deleteCustomWorkout(intent.workoutId)
            is PlanIntent.SaveGoalEvent -> saveGoalEvent(intent.day, intent.data, intent.existingEntryId)
            is PlanIntent.DeleteGoalEvent -> deletePlanEntry(intent.entryId)
            PlanIntent.DismissMessage -> _state.update { it.copy(statusMessage = null, errorMessage = null) }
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
            val rides = Merge.mergeRides(own, ext).filterNot { it.hidden }

            cachedPlan = allPlan
            cachedRides = rides

            val customRows = store.read(DaftStore.STORE_WORKOUTS)
            val customWorkouts = customRows.mapNotNull { row ->
                runCatching {
                    val id = row["id"]?.jsonPrimitive?.contentOrNull
                    val simple = json.decodeFromJsonElement(SimpleWorkout.serializer(), row)
                    TrainingConverters.fromSimpleWorkout(simple.copy(id = id ?: simple.id))
                }.getOrNull()
            }

            val builtInItems = builtIns.mapIndexed { idx, w ->
                val simple = TrainingConverters.toSimpleWorkout(w)
                LibraryWorkoutItem(
                    id = w.id ?: "builtin_$idx",
                    workout = w,
                    isBuiltIn = true,
                    category = w.meta.category.ifBlank { "General" },
                    durationSec = TrainingConverters.workoutDurationSec(w),
                    estimatedTss = Plan.plannedTss(simple, ftp),
                    blocks = TrainingConverters.buildProfileBlocks(w, ftp),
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
                )
            }
            cachedAllLibrary = customItems + builtInItems
            val categories = listOf("All") + cachedAllLibrary.map { it.category }.distinct().sorted()

            val cells = buildCalendarCells(_state.value.visibleMonthAnchor, today, allPlan, rides, ftp)
            val goals = Season.goalEventsFromPlan(allPlan)
            val seasonWeeks = buildSeasonWeeks(today, goals, allPlan, rides, ftp)
            val selDay = _state.value.selectedDay

            _state.update {
                it.copy(
                    loading = false,
                    calendarCells = cells,
                    yearMonths = buildYearMonths(it.visibleMonthAnchor, today, allPlan, rides),
                    dayEntries = if (selDay != null) allPlan.filter { e -> e.day == selDay } else emptyList(),
                    dayRides = if (selDay != null) rides.filter { r -> r.day == selDay } else emptyList(),
                    categories = categories,
                    goalEvents = goals,
                    seasonWeeks = seasonWeeks,
                    errorMessage = null,
                )
            }
            applyLibraryFilters()
        } catch (t: Throwable) {
            _state.update { it.copy(loading = false, errorMessage = "Failed to load plan: ${t.message}") }
        }
    }

    private fun navigateMonth(deltaMonths: Int) {
        val cur = LocalDate.parse(_state.value.visibleMonthAnchor)
        val next = if (deltaMonths >= 0) {
            cur.plus(deltaMonths, DateTimeUnit.MONTH)
        } else {
            cur.minus(-deltaMonths, DateTimeUnit.MONTH)
        }
        showMonth(LocalDates.monthStart(next.toString()))
    }

    private fun jumpToMonth(monthStart: String) {
        val parsed = runCatching { LocalDate.parse(monthStart) }.getOrNull() ?: return
        showMonth(LocalDates.monthStart(parsed.toString()))
        _state.update { it.copy(calendarMode = CalendarMode.DAYS) }
    }

    private fun showMonth(anchor: String) {
        val cells = buildCalendarCells(anchor, _state.value.today, cachedPlan, cachedRides, ftpProvider())
        _state.update {
            it.copy(
                visibleMonthAnchor = anchor,
                calendarCells = cells,
                yearMonths = buildYearMonths(anchor, it.today, cachedPlan, cachedRides),
            )
        }
    }

    /** The 12 months of [anchor]'s year: planned/done workouts, rides and their load. */
    internal fun buildYearMonths(anchor: String, today: String, plan: List<PlanEntry>, rides: List<RideSummary>): List<YearMonthCell> {
        val year = anchor.take(4)
        return (1..12).map { m ->
            val prefix = "$year-${m.toString().padStart(2, '0')}"
            val entries = plan.filter { it.day.startsWith(prefix) && it.workout != null }
            val monthRides = rides.filter { it.day.startsWith(prefix) }
            YearMonthCell(
                monthStart = "$prefix-01",
                planned = entries.size,
                done = entries.count { it.rideId != null },
                rides = monthRides.size,
                tss = monthRides.sumOf { LoadSources.effectiveLoad(it).tss },
                isCurrent = today.startsWith(prefix),
            )
        }
    }

    private fun selectDay(day: String?) {
        _state.update {
            it.copy(
                selectedDay = day,
                dayEntries = if (day != null) cachedPlan.filter { e -> e.day == day } else emptyList(),
                dayRides = if (day != null) cachedRides.filter { r -> r.day == day } else emptyList(),
            )
        }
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
        _state.update { it.copy(statusMessage = "Scheduled ${workout.meta.name} on $day") }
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
        _state.update { it.copy(statusMessage = "Moved entry to $newDay") }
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
            if (ext == "fit") {
                val simple = FitWorkout.workoutFromFit(bytes, ftp = ftpProvider(), fallbackName = fileName.substringBeforeLast('.'))
                simple?.let { TrainingConverters.fromSimpleWorkout(it) }
            } else {
                wattsAsFtpShare(WorkoutFormats.parseToWorkout(bytes.decodeToString(), fileName))
            }
        }.getOrNull()

        if (parsed == null) {
            _state.update { it.copy(errorMessage = "Could not parse workout file: $fileName") }
            return null
        }
        val withId = parsed.copy(id = parsed.id ?: "wkt_${clockMs()}_${++seqCounter}")
        saveCustomWorkout(withId)
        _state.update { it.copy(statusMessage = "Imported workout: ${withId.meta.name}") }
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
        val simple = TrainingConverters.toSimpleWorkout(workout.copy(id = id))
        val obj = json.encodeToJsonElement(SimpleWorkout.serializer(), simple).jsonObject
        val withId = JsonObject(obj + ("id" to JsonPrimitive(id)) + ("updatedAt" to JsonPrimitive(now)))
        store.put(DaftStore.STORE_WORKOUTS, withId)
        _state.update { it.copy(editingWorkout = null) }
        refresh()
        return id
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
        _state.update { it.copy(statusMessage = "Saved goal: ${data.name}") }
        return entry
    }

    private fun applyLibraryFilters() {
        val st = _state.value
        val q = st.libraryQuery.trim().lowercase()
        val filtered = cachedAllLibrary.filter { item ->
            val catOk = st.selectedCategory == "All" || item.category == st.selectedCategory
            if (!catOk) return@filter false
            if (q.isEmpty()) return@filter true
            item.workout.meta.name.lowercase().contains(q) ||
                item.workout.meta.description.lowercase().contains(q) ||
                item.category.lowercase().contains(q)
        }
        _state.update { it.copy(libraryWorkouts = filtered) }
    }

    private fun buildCalendarCells(
        monthAnchor: String,
        today: String,
        plan: List<PlanEntry>,
        rides: List<RideSummary>,
        ftp: Double,
    ): List<CalendarDayCell> {
        val monthPrefix = monthAnchor.take(7)
        val gridStart = LocalDates.weekStart(monthAnchor)
        val entriesByDay = plan.groupBy { it.day }
        val ridesByDay = rides.groupBy { it.day }

        return (0 until 42).map { offset ->
            val day = LocalDates.addDays(gridStart, offset)
            val entries = entriesByDay[day].orEmpty()
            val dayRides = ridesByDay[day].orEmpty()
            val actualTss = dayRides.sumOf { LoadSources.effectiveLoad(it).tss }
            val plannedTss = entries.sumOf { Plan.plannedTss(it.workout, ftp) ?: 0.0 }
            val firstWorkoutEntry = entries.firstOrNull { it.workout != null }
            val status = firstWorkoutEntry?.let { Plan.planStatus(it, today) }
            CalendarDayCell(
                day = day,
                inMonth = day.startsWith(monthPrefix),
                isToday = day == today,
                entries = entries,
                rides = dayRides,
                totalTss = if (actualTss > 0.0) actualTss else plannedTss,
                status = status,
                hasGoalEvent = entries.any { Season.isGoalEvent(it) },
                hasIntervalsOrigin = entries.any { it.origin == "intervals" },
            )
        }
    }

    private fun buildSeasonWeeks(
        today: String,
        goals: List<fit.daft.training.model.GoalEvent>,
        plan: List<PlanEntry>,
        rides: List<RideSummary>,
        ftp: Double,
    ): List<SeasonWeekBar> {
        val currentWeek = LocalDates.weekStart(today)
        val startWeek = LocalDates.addDays(currentWeek, -7 * 5)
        return (0 until 12).map { idx ->
            val ws = LocalDates.addDays(startWeek, idx * 7)
            val we = LocalDates.addDays(ws, 6)
            val plannedTss = plan.filter { it.day in ws..we }.sumOf { Plan.plannedTss(it.workout, ftp) ?: 0.0 }
            val actualTss = rides.filter { it.day in ws..we }.sumOf { LoadSources.effectiveLoad(it).tss }
            SeasonWeekBar(
                weekStart = ws,
                phase = Season.phaseForWeek(goals, ws),
                plannedTss = plannedTss,
                actualTss = actualTss,
            )
        }
    }
}
