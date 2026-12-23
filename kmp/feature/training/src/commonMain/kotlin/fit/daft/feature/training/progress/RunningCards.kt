package fit.daft.feature.training.progress

import kotlin.math.abs
import fit.daft.training.history.PersonalBests
import fit.daft.training.history.RunningProgress
import fit.daft.training.model.RideSummary

/**
 * Everything the running Progress cards and the Personal bests card draw (Capacitor's
 * running-card, run-progress-cards and personal-bests-card), worked out once per refresh.
 */
data class RunningCardsData(
    val today: String = "2026-01-01",
    val weekly: List<RunningProgress.WeeklyRunningRow> = emptyList(),
    val bestRuns: List<RunningProgress.BestRunRow> = emptyList(),
    val vdot: RunningProgress.VdotTrendResult? = null,
    /** The last week's VDOT there is: what the race predictions start from. */
    val latestVdot: Double? = null,
    val marathonShape: RunningProgress.MarathonShapeResult? = null,
    val predictions: List<RunningProgress.PredictionRow> = emptyList(),
    val csTrend: List<RunningProgress.CsTrendRow> = emptyList(),
    val paceCurve: RunningProgress.PaceCurveResult? = null,
    val criticalSpeed: RunningProgress.CriticalSpeedResult? = null,
    val runningCp: RunningProgress.RunningCpResult? = null,
    val efficiency: List<RunningProgress.EfficiencyRow> = emptyList(),
    val decoupling: List<RunningProgress.DecouplingRow> = emptyList(),
    val load: List<RunningProgress.RunLoadRow> = emptyList(),
    val spikes: RunningProgress.SpikesResult? = null,
    val consistency: RunningProgress.ConsistencyResult? = null,
    /** Running form per metric (cadence, stanceTime, verticalRatio, stepLength). */
    val form: Map<String, RunningProgress.FormTrendResult> = emptyMap(),
    /** Personal bests by sport ("run" / "ride") and period ("90d" / "1y" / "all"). */
    val pbs: Map<String, PersonalBests.PbOverviewResult> = emptyMap(),
    /** The running threshold pace in use, seconds per km. */
    val thresholdPace: Double? = null,
    /** The estimate to offer: none is set, or it is more than 3 % away from the one in use. */
    val paceOffer: RunningProgress.ThresholdPaceResult? = null,
) {
    fun withThresholdPace(set: Double?, estimate: RunningProgress.ThresholdPaceResult?): RunningCardsData {
        val pace = set?.takeIf { it > 0 }
        return copy(
            thresholdPace = pace,
            paceOffer = estimate?.takeIf { pace == null || abs(it.pace - pace) / pace > PACE_NUDGE },
        )
    }

    companion object {
        private const val PACE_NUDGE = 0.03
        val PB_PERIODS = mapOf("90d" to 90, "1y" to 365, "all" to null)

        fun build(all: List<RideSummary>, today: String): RunningCardsData {
            val curve = RunningProgress.paceCurve(all, today)
            val points = curve.durations.indices.mapNotNull { i ->
                curve.recent.getOrNull(i)?.let { RunningProgress.SpeedPoint(curve.durations[i], it.speed) }
            }
            val vdot = RunningProgress.vdotTrend(all, today, weeks = 52)
            val latestVdot = vdot.points.lastOrNull { it.vdot != null }?.vdot
            val shape = latestVdot?.let { RunningProgress.marathonShape(all, today, it) }
            val pbs = LinkedHashMap<String, PersonalBests.PbOverviewResult>()
            for (sport in listOf("run", "ride")) for ((key, days) in PB_PERIODS) {
                pbs["$sport:$key"] = PersonalBests.pbOverview(all, sport = sport, today = today, days = days)
            }
            return RunningCardsData(
                today = today,
                weekly = RunningProgress.weeklyRunning(all, today, 52),
                bestRuns = RunningProgress.bestRuns(all, today),
                vdot = vdot,
                latestVdot = latestVdot,
                marathonShape = shape,
                predictions = latestVdot?.let { RunningProgress.predictions(it, shape?.shape) }.orEmpty(),
                csTrend = RunningProgress.csTrend(all, today, weeks = 52),
                paceCurve = curve,
                criticalSpeed = RunningProgress.criticalSpeed(points),
                runningCp = RunningProgress.runningCp(all, today),
                efficiency = RunningProgress.efficiencyTrend(all),
                decoupling = RunningProgress.decouplingTrend(all),
                load = RunningProgress.runLoad(all, today),
                spikes = RunningProgress.spikes(all, today),
                consistency = RunningProgress.consistency(all, today),
                form = RunningProgress.FORM_METRICS.keys.associateWith { RunningProgress.formTrend(all, it, today) },
                pbs = pbs,
            )
        }
    }
}
