package fit.daft.feature.training.progress

import fit.daft.training.history.LoadSources
import fit.daft.training.history.RunPower
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.history.Readiness
import fit.daft.training.history.RiderModelStore
import fit.daft.domain.date.LocalDates
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.history.CountedRides
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Load
import fit.daft.training.history.Merge
import fit.daft.training.history.PersonalBests
import fit.daft.training.history.Plan
import fit.daft.training.history.RiderModel
import fit.daft.training.history.RiderThresholds
import fit.daft.training.history.RunningProgress
import fit.daft.training.history.Wellness
import fit.daft.training.model.WellnessDay
import fit.daft.ui.charts.HealthTrendPoint
import fit.daft.ui.charts.PmcPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What [ProgressController.history] read: [rides] have their effective load in `tss`. */
class RiderHistory(
    val rides: List<RideSummary>,
    val plan: List<PlanEntry>,
    val wellness: List<WellnessDay>,
    val ftp: Double,
    /** Whether the rider set the FTP, or it is the app's first guess. */
    val ftpSet: Boolean,
    val thresholdPace: Double?,
)

/**
 * Unidirectional controller for Progress:
 * - All-sport PMC (`CTL`/`ATL`/`TSB` + 28-day forecast) aligned with Wellness trends
 * - Cycling-only power curves, the CP/W' model and how W'bal uses it,
 *   7-zone time-in-zone, and `ThresholdHistory`
 * - Running threshold pace, VDOT trend, Personal Bests, and weekly running volume
 * - Manual wellness logging at `manual (3)` precedence over `garmin (2)` / `intervals (1)`
 */
class ProgressController(
    private val scope: CoroutineScope,
    private val repo: RoomTrainingHistoryRepository,
    private val kvStore: KeyValueStore,
    private val todayProvider: () -> String,
    private val riderId: String = "default",
    private val initialFtp: Double = 250.0,
    private val initialWprime: Double = 20_000.0,
    private val initialWeight: Double? = null,
    private val clockMs: () -> Long = { 0L },
    /** The FTP, or the CP and W′ that W′bal uses, changed here. */
    private val onAthleteChanged: () -> Unit = {},
) {
    /** The messages in the rider's language. */
    var text: (key: String, params: Map<String, Any?>) -> String = { key, params -> DaftStrings.t(key, params) }

    private val thresholds = RiderThresholds(kvStore, todayProvider)
    private val thresholdHistory = thresholds.history

    private val _state = MutableStateFlow(ProgressUiState(today = todayProvider()))
    val state: StateFlow<ProgressUiState> = _state.asStateFlow()

    private val model = RiderModelStore(kvStore)

    fun dispatch(intent: ProgressIntent) {
        scope.launch { handleIntent(intent) }
    }

    suspend fun handleIntent(intent: ProgressIntent) {
        when (intent) {
            ProgressIntent.Refresh -> refresh()
            is ProgressIntent.SetRange -> {
                _state.update { it.copy(range = intent.range) }
                refresh()
            }
            is ProgressIntent.SetHealthRange -> {
                _state.update { it.copy(healthRange = intent.range) }
                refresh()
            }
            is ProgressIntent.SetModel -> {
                model.set(intent.settings)
                onAthleteChanged()
                refresh()
            }
            ProgressIntent.OpenWellnessDialog -> _state.update { it.copy(showWellnessDialog = true) }
            ProgressIntent.CloseWellnessDialog -> _state.update { it.copy(showWellnessDialog = false) }
            is ProgressIntent.SaveManualWellness -> saveManualWellness(intent.input)
            ProgressIntent.DismissMessage -> _state.update { it.copy(statusMessage = null, errorMessage = null) }
            is ProgressIntent.UseThresholdPace -> {
                kvStore.putString(RiderThresholds.RUNNING_PACE_KEY, intent.secPerKm.toString())
                onAthleteChanged()
                refresh()
            }
            is ProgressIntent.UseFtp -> {
                kvStore.putString(FTP_KV_KEY, intent.watts.toString())
                onAthleteChanged()
                refresh()
            }
        }
    }

    private fun currentFtp(): Double =
        kvStore.getString(FTP_KV_KEY)?.toDoubleOrNull() ?: initialFtp

    private fun currentWprime(): Double =
        kvStore.getString(WPRIME_KV_KEY)?.toDoubleOrNull() ?: initialWprime

    /** The activities every chart counts, with their load, and the plan and health days. */
    suspend fun history(): RiderHistory {
        val ftp = currentFtp()
        val own = repo.ownSummaries()
        val ignored = repo.ignoredExternalIds()
        val hiddenIds = repo.hiddenRideIds()
        val ext = repo.externalRides().filterNot { it.id in ignored }
        val visible = Merge.mergeRides(own, ext)
            .filterNot { it.hidden || it.id in hiddenIds || it.mergedIds.any { id -> id in hiddenIds } }
        val wellness = repo.wellnessDays(riderId)

        thresholds.update(own, ftp)
        // Every chart counts a ride by its effective load, not only those with power (Capacitor: history.summaries).
        val merged = CountedRides.withLoad(visible, repo.rideRatings(), thresholds.byDay(ftp), wellness.associateBy { it.day })
        return RiderHistory(
            rides = merged,
            plan = repo.planEntries().filterNot { it.deleted },
            wellness = wellness,
            ftp = ftp,
            ftpSet = kvStore.getString(FTP_KV_KEY)?.toDoubleOrNull() != null,
            thresholdPace = thresholds.current(ftp).runningPace,
        )
    }

    suspend fun refresh() {
        val today = todayProvider()
        val ftp = currentFtp()
        val wprime = currentWprime()
        val range = _state.value.range
        _state.update { it.copy(loading = true, today = today) }

        try {
            val h = history()
            val merged = h.rides
            val plan = h.plan
            val wellness = h.wellness
            val wellnessByDay = wellness.associateBy { it.day }

            // 1. All-sport PMC + forecast of 28 days, or up to a goal within 6 weeks
            val dailyTss = LinkedHashMap<String, Double>()
            for (s in merged) {
                val tss = s.tss ?: 0.0
                if (tss > 0.0) dailyTss[s.day] = (dailyTss[s.day] ?: 0.0) + tss
            }

            val earliestRide = merged.minOfOrNull { it.day }
            val windowFrom = if (range.days != null) {
                LocalDates.addDays(today, -(range.days - 1))
            } else {
                earliestRide ?: LocalDates.addDays(today, -89)
            }
            val pmcStart = if (earliestRide != null && earliestRide < windowFrom) earliestRide else windowFrom
            val fullPmc = Load.pmc(dailyTss, pmcStart, today)
            val visiblePmc = fullPmc.filter { it.day >= windowFrom }
            val lastRow = fullPmc.lastOrNull() ?: Load.PmcRow(today, 0.0, 0.0, 0.0, 0.0)

            val plannedByDay = LinkedHashMap<String, Double>()
            for (entry in plan) {
                if (entry.day > today && entry.workout != null) {
                    val tss = Plan.plannedTss(entry.workout, ftp) ?: 0.0
                    if (tss > 0.0) {
                        plannedByDay[entry.day] = (plannedByDay[entry.day] ?: 0.0) + tss
                    }
                }
            }
            val race = Load.raceForecast(today, lastRow, plannedByDay, plan)
            val goal = race?.primary?.takeIf { it.daysToGoal in 1..MAX_GOAL_CHART_DAYS }
            val forecastRows = Load.forecast(
                lastRow, goal?.forecastByDay.orEmpty() + plannedByDay, today,
                days = maxOf(AHEAD_DAYS, goal?.daysToGoal ?: 0),
            )

            val pmcPoints = visiblePmc.map {
                PmcPoint(day = it.day, ctl = it.ctl, atl = it.atl, tsb = it.tsb, isForecast = false)
            } + forecastRows.map {
                PmcPoint(day = it.day, ctl = it.ctl, atl = it.atl, tsb = it.tsb, isForecast = true)
            }

            // Health has its own range, up to today: there is no forecast to leave room for.
            val healthRange = _state.value.healthRange
            val healthFrom = healthRange.days?.let { LocalDates.addDays(today, -(it - 1)) }
                ?: wellness.minOfOrNull { it.day }?.takeIf { it <= today }
                ?: today
            val healthDays = generateSequence(healthFrom) { LocalDates.addDays(it, 1) }.takeWhile { it <= today }.toList()
            val smoothDays = Wellness.smoothDays(healthDays.size)
            val hrvSmooth = Wellness.rolling(wellnessByDay, healthDays, smoothDays) { it.hrv }
            val rhrSmooth = Wellness.rolling(wellnessByDay, healthDays, smoothDays) { it.rhr ?: it.restingHR }
            val healthPoints = healthDays.mapIndexed { i, day ->
                val w = wellnessByDay[day]
                val hrvRange = Wellness.hrvRangeOn(wellness, day)
                HealthTrendPoint(
                    day = day,
                    hrv = w?.hrv,
                    hrvNormalLow = hrvRange?.low,
                    hrvNormalHigh = hrvRange?.high,
                    restingHr = w?.rhr ?: w?.restingHR,
                    sleepHours = (w?.sleepSeconds ?: w?.sleep)?.let { it / 3600.0 },
                    readiness = w?.readiness,
                    hrvSmooth = hrvSmooth[i],
                    restingHrSmooth = rhrSmooth[i],
                )
            }

            // 2. CP/W' model & 7-zone breakdown
            val settings = model.get()
            val before = model.inUse()
            val riderModel = RiderModel.currentModel(merged, today, ftp, typedWprime = wprime, settings = settings)
            model.keepFit(riderModel.fitted)
            if (model.inUse() != before) onAthleteChanged()

            val zoneTotals = DoubleArray(7)
            for (s in merged) {
                if (!Merge.isCycling(s) || s.day < windowFrom) continue
                for (i in 0 until minOf(7, s.zoneSeconds.size)) {
                    zoneTotals[i] += s.zoneSeconds[i]
                }
            }

            // 3. Running progress & PBs
            val nowThresholds = thresholds.byDay(ftp)(today)
            val paceEstimate = RunningProgress.estimateThresholdPace(merged, lthr = nowThresholds.running, today = today)
            val thrPace = paceEstimate?.pace
            val vdotTrend = RunningProgress.vdotTrend(merged, today = today, weeks = 12)
            val currentVdot = vdotTrend.points.lastOrNull { it.vdot != null }?.vdot
            val runPbs = PersonalBests.pbOverview(merged, sport = "run", today = today)
            val weeklyRun = RunningProgress.weeklyRunning(merged, today = today, weeks = 12)

            // 4. Cycling Progress cards (volume, profile, trends, zones, compliance, weight)
            val cycling = CyclingCardsData.build(merged, wellness, plan, today, ftp, initialWeight)
            val runLthr = kvStore.getString("daft.rider.lthrRunning")?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: nowThresholds.running
            val runPower = RunPower.estimate(merged, runLthr, { LoadSources.restingHrOn(it, wellnessByDay) }, today)
            // For the threshold's field on the profile.
            kvStore.putString(RunPower.ESTIMATE_KEY, runPower?.encoded().orEmpty())
            val running = RunningCardsData.build(merged, today).withThresholdPace(nowThresholds.runningPace, paceEstimate)

            _state.update {
                it.copy(
                    loading = false,
                    pmcPoints = pmcPoints,
                    healthPoints = healthPoints,
                    healthSmoothDays = smoothDays,
                    currentCtl = lastRow.ctl,
                    currentAtl = lastRow.atl,
                    currentTsb = lastRow.tsb,
                    formLabel = Load.formLabel(lastRow.tsb),
                    rampRate = Load.rampRate(fullPmc.filter { r -> earliestRide != null && r.day >= earliestRide }),
                    raceForecast = race,
                    planEnd = pmcPoints.lastOrNull()?.takeIf { plannedByDay.isNotEmpty() },
                    riderModel = riderModel,
                    modelSettings = settings,
                    night = night(wellness, merged, today),
                    zoneSeconds = zoneTotals.toList(),
                    thresholdEntries = thresholdHistory.list(),
                    runningThresholdPaceSec = thrPace,
                    runningVdot = currentVdot,
                    runningPbs = runPbs,
                    weeklyRunning = weeklyRun,
                    cycling = cycling,
                    running = running,
                    errorMessage = null,
                )
            }
        } catch (t: Throwable) {
            _state.update { it.copy(loading = false, errorMessage = text("kmp.load.failed", mapOf("why" to t.message))) }
        }
    }

    private fun night(wellness: List<WellnessDay>, rides: List<RideSummary>, today: String): HealthNight? {
        val vo2max = bodyValue(wellness, today) { it.vo2max }
        val bodyFat = bodyValue(wellness, today) { it.bodyFat }
        val w = Wellness.latestNight(wellness, today)
            ?: wellness.filter { it.day <= today }.maxByOrNull { it.day }?.takeIf { vo2max != null || bodyFat != null }
            ?: return null
        val monthBefore = LocalDates.addDays(w.day, -30)
        val breaths = wellness.filter { it.day >= monthBefore && it.day < w.day }.mapNotNull { d -> d.respiration?.takeIf { it > 0 } }
        val hrv = Wellness.hrvState(wellness, today)
        val range = Wellness.hrvRange(wellness, today)
        fun pos(v: Double?) = v?.takeIf { it.isFinite() && it > 0 }
        return HealthNight(
            day = w.day,
            hrv = pos(w.hrv),
            hrvState = hrv?.state,
            hrvLow = range?.low,
            hrvHigh = range?.high,
            restingHr = pos(w.rhr) ?: pos(w.restingHR),
            restingDiff = Wellness.restingTrend(wellness, today)?.diff,
            sleepSeconds = pos(w.sleepSeconds) ?: pos(w.sleep),
            sleepScore = pos(w.sleepScore),
            bodyBattery = pos(w.bodyBattery),
            // stages of another watch would not add up to this night
            stages = listOf(w.sleepDeep, w.sleepRem, w.sleepLight).map { pos(it) ?: 0.0 }
                .takeIf { l -> l.sum() > 0 && w.fieldSources["sleepLight"] == w.fieldSources["sleepSeconds"] }.orEmpty(),
            spo2 = pos(w.spo2),
            respiration = pos(w.respiration),
            respirationDiff = pos(w.respiration)?.takeIf { breaths.size >= 7 }?.let { it - breaths.average() },
            skinTempDelta = w.skinTempDelta,
            vo2max = vo2max,
            bodyFat = bodyFat,
            readiness = Readiness.readiness(today = today, days = wellness, summaries = rides).state.takeIf { it in setOf("ready", "take-care", "rest") },
        )
    }

    /** The newest value of the last 90 days, against the first one of those days when that is at least 2 weeks older. */
    private fun bodyValue(wellness: List<WellnessDay>, today: String, of: (WellnessDay) -> Double?): BodyValue? {
        val from = LocalDates.addDays(today, -90)
        val seen = wellness.filter { it.day in from..today }.sortedBy { it.day }.mapNotNull { d -> of(d)?.takeIf { it > 0 }?.let { d.day to it } }
        val (day, value) = seen.lastOrNull() ?: return null
        val first = seen.first().takeIf { it.first <= LocalDates.addDays(day, -14) }
        return BodyValue(value, first?.let { value - it.second }, first?.first)
    }

    suspend fun saveManualWellness(input: ManualWellnessInput) {
        val existing = repo.wellnessDays(riderId).firstOrNull { it.day == input.day }
        val incoming = WellnessDay(
            day = input.day,
            rider = riderId,
            hrv = input.hrv,
            rhr = input.rhr,
            sleepSeconds = input.sleepHours?.let { it * 3600.0 },
            weight = input.weightKg,
            readiness = input.readiness,
            source = "manual",
        )
        val merged = Wellness.mergeWellnessRecord(
            existing = existing,
            rider = riderId,
            day = input.day,
            source = "manual",
            metrics = incoming,
            now = clockMs(),
        )
        repo.upsertWellnessDay(merged)
        _state.update { it.copy(showWellnessDialog = false, statusMessage = text("kmp.progress.wellnessSaved", mapOf("day" to input.day.split("-").reversed().joinToString("/") { p -> p.trimStart('0') }))) }
        refresh()
    }

    companion object {
        const val AHEAD_DAYS: Int = 28
        const val MAX_GOAL_CHART_DAYS: Int = 42
        const val FTP_KV_KEY: String = "daft.rider.ftp"
        const val WPRIME_KV_KEY: String = "daft.rider.wprime"
    }
}
