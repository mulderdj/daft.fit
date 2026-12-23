package fit.daft.feature.training.progress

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
import fit.daft.training.model.ThresholdValues
import fit.daft.training.model.WellnessDay
import fit.daft.ui.charts.CpModelOverlay
import fit.daft.ui.charts.HealthTrendPoint
import fit.daft.ui.charts.PmcPoint
import fit.daft.ui.charts.PowerDurationPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Unidirectional controller for Progress:
 * - All-sport PMC (`CTL`/`ATL`/`TSB` + 28-day forecast) aligned with Wellness trends
 * - Cycling-only 90-day & all-time MMP curves, CP/W' model offer (Accept/Dismiss),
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
    private val clockMs: () -> Long = { 0L },
    private val onThresholdsAccepted: (cpWatts: Int, wprimeJoules: Int) -> Unit = { _, _ -> },
) {
    private val thresholds = RiderThresholds(kvStore, todayProvider)
    private val thresholdHistory = thresholds.history

    private val _state = MutableStateFlow(ProgressUiState(today = todayProvider()))
    val state: StateFlow<ProgressUiState> = _state.asStateFlow()

    private var offerDismissedForCp: Int? = null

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
            ProgressIntent.AcceptCpOffer -> acceptCpOffer()
            ProgressIntent.DismissCpOffer -> {
                offerDismissedForCp = _state.value.riderModel?.fitted?.cp
                _state.update { it.copy(showCpOffer = false) }
            }
            ProgressIntent.OpenWellnessDialog -> _state.update { it.copy(showWellnessDialog = true) }
            ProgressIntent.CloseWellnessDialog -> _state.update { it.copy(showWellnessDialog = false) }
            is ProgressIntent.SaveManualWellness -> saveManualWellness(intent.input)
            ProgressIntent.DismissMessage -> _state.update { it.copy(statusMessage = null, errorMessage = null) }
            is ProgressIntent.UseFtp -> {
                kvStore.putString(ACCEPTED_FTP_KV_KEY, intent.watts.toString())
                refresh()
            }
        }
    }

    private fun currentFtp(): Double =
        kvStore.getString(ACCEPTED_FTP_KV_KEY)?.toDoubleOrNull() ?: initialFtp

    private fun currentWprime(): Double =
        kvStore.getString(ACCEPTED_WPRIME_KV_KEY)?.toDoubleOrNull() ?: initialWprime

    suspend fun refresh() {
        val today = todayProvider()
        val ftp = currentFtp()
        val wprime = currentWprime()
        val range = _state.value.range
        _state.update { it.copy(loading = true, today = today) }

        try {
            val own = repo.ownSummaries()
            val ignored = repo.ignoredExternalIds()
            val hiddenIds = repo.hiddenRideIds()
            val ext = repo.externalRides().filterNot { it.id in ignored }
            val visible = Merge.mergeRides(own, ext)
                .filterNot { it.hidden || it.id in hiddenIds || it.mergedIds.any { id -> id in hiddenIds } }

            val plan = repo.planEntries().filterNot { it.deleted }
            val wellness = repo.wellnessDays(riderId)
            val wellnessByDay = wellness.associateBy { it.day }

            thresholds.update(own, ftp)
            // Every chart counts a ride by its effective load, not only those with power (Capacitor: history.summaries).
            val merged = CountedRides.withLoad(visible, repo.rideRatings(), thresholds.byDay(ftp), wellnessByDay)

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

            // 2. Cycling-only power curve, CP/W' model & 7-zone breakdown
            val mmp90 = RiderModel.meanMaximal(merged, today, days = 90)
            val mmpAll = RiderModel.meanMaximal(merged, today, days = 1_000_000)
            val curve90 = mmp90.entries.mapNotNull { (sec, pt) -> pt?.let { PowerDurationPoint(sec, it.watts) } }
            val curveAll = mmpAll.entries.mapNotNull { (sec, pt) -> pt?.let { PowerDurationPoint(sec, it.watts) } }

            val acceptedModel = kvStore.getString(ACCEPTED_CP_MODEL_KV_KEY)
            val useParams = if (acceptedModel == "accepted") RiderModel.CpParams(ftp, wprime) else null
            val model = RiderModel.currentModel(
                summaries = merged,
                today = today,
                ftp = ftp,
                typedWprime = wprime,
                settings = RiderModel.ModelSettings(mode = "ask", use = useParams),
            )
            val cpOverlay = if (model.fitted.ok && model.fitted.cp != null && model.fitted.wprime != null) {
                CpModelOverlay(cpWatts = model.fitted.cp!!.toDouble(), wPrimeJoules = model.fitted.wprime!!.toDouble())
            } else {
                null
            }
            val showOffer = model.offer && model.fitted.cp != null && model.fitted.cp != offerDismissedForCp

            val zoneTotals = DoubleArray(7)
            for (s in merged) {
                if (!Merge.isCycling(s) || s.day < windowFrom) continue
                for (i in 0 until minOf(7, s.zoneSeconds.size)) {
                    zoneTotals[i] += s.zoneSeconds[i]
                }
            }

            // 3. Running progress & PBs
            val lthr = thresholds.byDay(ftp)(today).running
            val thrPace = RunningProgress.estimateThresholdPace(merged, lthr = lthr, today = today)?.pace
            val vdotTrend = RunningProgress.vdotTrend(merged, today = today, weeks = 12)
            val currentVdot = vdotTrend.points.lastOrNull { it.vdot != null }?.vdot
            val runPbs = PersonalBests.pbOverview(merged, sport = "run", today = today)
            val weeklyRun = RunningProgress.weeklyRunning(merged, today = today, weeks = 12)

            // 4. Cycling Progress cards (volume, profile, trends, zones, compliance, weight)
            val cycling = CyclingCardsData.build(merged, wellness, plan, today, ftp)
            val running = RunningCardsData.build(merged, today)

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
                    curve90Day = curve90,
                    allTimeCurve = curveAll,
                    cpModelOverlay = cpOverlay,
                    riderModel = model,
                    showCpOffer = showOffer,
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
            _state.update { it.copy(loading = false, errorMessage = "Failed to load progress: ${t.message}") }
        }
    }

    suspend fun acceptCpOffer(): Boolean {
        val fitted = _state.value.riderModel?.fitted ?: return false
        val cp = fitted.cp ?: return false
        val wp = fitted.wprime ?: return false
        if (!fitted.ok) return false

        val today = todayProvider()
        thresholds.update(repo.ownSummaries(), currentFtp())
        kvStore.putString(ACCEPTED_FTP_KV_KEY, cp.toString())
        kvStore.putString(ACCEPTED_WPRIME_KV_KEY, wp.toString())
        kvStore.putString(ACCEPTED_CP_MODEL_KV_KEY, "accepted")
        thresholdHistory.record(ThresholdValues(ftp = cp.toDouble()), day = today)
        offerDismissedForCp = cp
        onThresholdsAccepted(cp, wp)
        refresh()
        _state.update { it.copy(statusMessage = "Updated CP to $cp W and W' to ${wp / 1000.0} kJ") }
        return true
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
        _state.update { it.copy(showWellnessDialog = false, statusMessage = "Saved wellness for ${input.day}") }
        refresh()
    }

    companion object {
        const val AHEAD_DAYS: Int = 28
        const val MAX_GOAL_CHART_DAYS: Int = 42
        const val ACCEPTED_FTP_KV_KEY: String = "daft.rider.ftp"
        const val ACCEPTED_WPRIME_KV_KEY: String = "daft.rider.wprime"
        const val ACCEPTED_CP_MODEL_KV_KEY: String = "daft.rider.cpModel.status"
    }
}
