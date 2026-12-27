package fit.daft.feature.training.progress

import fit.daft.domain.date.LocalDates
import fit.daft.training.analysis.Insights
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Progress
import fit.daft.training.history.RiderModel
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.WellnessDay
import kotlin.math.abs
import kotlin.math.roundToInt

/** One week of a durability line: best power after [kj] kJ as a share of the 90-day fresh best. */
data class DurabilityWeek(val week: String, val pct: Double?, val watts: Double?, val fresh: Double?)

/** One week of planned workouts: done / missed, and actual against planned load and time. */
data class ComplianceWeek(val week: String, val done: Int, val missed: Int, val loadPct: Int?, val durationPct: Int?)

/** One week of weight and power per kilo (at CP, else FTP). */
data class WeightWeek(val week: String, val kg: Double?, val wkg: Double?, val basis: String, val power: Int?)

/** A ride's morning HRV or sleep (x) against its efficiency compared to the rides before it (y, %). */
data class ReadinessPoint(val day: String, val x: Double, val y: Double)

/**
 * Everything the cycling Progress cards draw (Capacitor's training cards), worked out once per
 * refresh over a year; the cards slice it by their range picker.
 */
data class CyclingCardsData(
    val today: String = "2026-01-01",
    val ftp: Double = 250.0,
    val volume: List<Progress.WeekVolume> = emptyList(),
    /** Power curves, key "compare:where" (all / 90d / prior x all / outdoor / indoor). */
    val curves: Map<String, Progress.PowerCurveResult> = emptyMap(),
    val profileMen: RiderModel.PowerProfileResult? = null,
    val profileWomen: RiderModel.PowerProfileResult? = null,
    val weightKg: Double? = null,
    val cpTrend: List<RiderModel.CpTrendPoint> = emptyList(),
    val zonesWeek: List<Progress.ZoneTotalRow> = emptyList(),
    val zonesMonth: List<Progress.ZoneTotalRow> = emptyList(),
    val polarised: List<Insights.PolarisedWeek> = emptyList(),
    val intensity: String = "none",
    val ftpRows: List<Progress.FtpEstimateRow> = emptyList(),
    val efficiency: List<Insights.TrendPoint> = emptyList(),
    val decoupling: List<Insights.TrendPoint> = emptyList(),
    /** Key "kj:seconds" (1000/2000/3000 x 300/1200). */
    val durability: Map<String, List<DurabilityWeek>> = emptyMap(),
    val readinessHrv: List<ReadinessPoint> = emptyList(),
    val readinessSleep: List<ReadinessPoint> = emptyList(),
    val compliance: List<ComplianceWeek> = emptyList(),
    val weight: List<WeightWeek> = emptyList(),
) {
    /** The FTP the last 12 weeks of rides suggest, when it is more than 5 % off the set one. */
    val ftpNudge: Int?
        get() {
            val est = ftpRows.lastOrNull { it.ftp != null }?.ftp ?: return null
            if (!(ftp > 0)) return null
            return if (abs(est - ftp) / ftp > 0.05) est.roundToInt() else null
        }

    companion object {
        const val WEEKS = 52
        val DURABILITY_KJ = listOf(1000, 2000, 3000)

        fun build(
            all: List<RideSummary>,
            wellness: List<WellnessDay>,
            plan: List<PlanEntry>,
            today: String,
            ftp: Double,
            profileWeight: Double? = null,
        ): CyclingCardsData {
            val rides = all.filter { Merge.isCycling(it) && !it.hidden }
            val weeks = weekStarts(today, WEEKS)
            val weightKg = wellness.filter { it.day <= today && (it.weight ?: 0.0) > 0.0 }.maxByOrNull { it.day }?.weight
                ?: rides.filter { (it.weight ?: 0.0) > 0.0 }.maxByOrNull { it.day }?.weight
                ?: profileWeight
            val cpTrend = RiderModel.cpTrend(all, today, WEEKS)
            return CyclingCardsData(
                today = today,
                ftp = ftp,
                volume = Progress.weeklyVolume(all, today, WEEKS),
                curves = buildMap {
                    for (compare in listOf("all", "90d", "prior")) for (where in listOf("all", "outdoor", "indoor")) {
                        put("$compare:$where", Progress.powerCurve(all, today, if (compare == "all") 42 else 90, compare, weightKg, where))
                    }
                },
                profileMen = RiderModel.powerProfile(all, today, weightKg, "men", ftp = ftp),
                profileWomen = RiderModel.powerProfile(all, today, weightKg, "women", ftp = ftp),
                weightKg = weightKg,
                cpTrend = cpTrend,
                zonesWeek = Progress.zoneTotals(all, today, "week", 12),
                zonesMonth = Progress.zoneTotals(all, today, "month", 12),
                polarised = Insights.polarised(rides, today, WEEKS),
                intensity = Insights.classifyIntensity(rides, today, 4),
                ftpRows = Progress.ftpEstimates(all, today, WEEKS),
                efficiency = Insights.efficiency(rides),
                decoupling = Insights.decouplingTrend(rides),
                durability = durability(rides, today),
                readinessHrv = readiness(rides, wellness, sleep = false),
                readinessSleep = readiness(rides, wellness, sleep = true),
                compliance = compliance(plan, all, today, weeks.takeLast(24), ftp),
                weight = weight(rides, wellness, weeks, today, cpTrend, ftp),
            )
        }

        fun weekStarts(today: String, weeks: Int): List<String> {
            val current = LocalDates.weekStart(today)
            return (0 until weeks).map { LocalDates.addDays(current, -7 * (weeks - 1 - it)) }
        }

        private fun durability(rides: List<RideSummary>, today: String): Map<String, List<DurabilityWeek>> {
            val out = LinkedHashMap<String, List<DurabilityWeek>>()
            for (kj in DURABILITY_KJ) for (sec in listOf(300, 1200)) {
                out["$kj:$sec"] = Insights.durabilityTrend(rides, today, kj, sec, WEEKS)
                    .map { DurabilityWeek(it.week, it.pct, it.watts, it.fresh) }
            }
            return out
        }

        private fun readiness(rides: List<RideSummary>, wellness: List<WellnessDay>, sleep: Boolean): List<ReadinessPoint> =
            Insights.readinessPairs(rides, wellness, if (sleep) "sleep" else "hrv").map { ReadinessPoint(it.day, it.x, it.y) }

        private fun compliance(plan: List<PlanEntry>, all: List<RideSummary>, today: String, weeks: List<String>, ftp: Double): List<ComplianceWeek> {
            // a plan entry may be linked to a copy that was merged into another
            val byId = HashMap<String, RideSummary>()
            for (s in all) { for (id in s.mergedIds) byId[id] = s; byId[s.id] = s }
            return weeks.map { week ->
                val end = minOf(LocalDates.addDays(week, 6), today)
                val due = plan.filter { !it.deleted && it.workout != null && it.day in week..end }
                val status = due.associateWith { Plan.planStatus(it, today) }
                val done = status.count { it.value == "done" }
                val missed = status.count { it.value == "missed" }
                var plannedTss = 0.0; var actualTss = 0.0; var plannedSec = 0.0; var actualSec = 0.0
                for (e in due) {
                    if (status[e] != "done" && status[e] != "missed") continue
                    plannedTss += Plan.plannedTss(e.workout, ftp) ?: 0.0
                    plannedSec += Insights.plannedDuration(e.workout)
                    val ride = e.rideId?.let { byId[it] }
                    if (status[e] == "done" && ride != null) {
                        actualTss += ride.tss ?: 0.0
                        actualSec += ride.duration
                    }
                }
                ComplianceWeek(
                    week, done, missed,
                    loadPct = if (plannedTss > 0) (actualTss / plannedTss * 100).roundToInt() else null,
                    durationPct = if (plannedSec > 0) (actualSec / plannedSec * 100).roundToInt() else null,
                )
            }
        }

        private fun weight(
            rides: List<RideSummary>,
            wellness: List<WellnessDay>,
            weeks: List<String>,
            today: String,
            cpTrend: List<RiderModel.CpTrendPoint>,
            ftp: Double,
        ): List<WeightWeek> {
            val cpByWeek = cpTrend.associate { it.week to it.cp }
            // a ride holds the profile's weight, which says nothing next to a real weigh-in
            val fromRides = if (wellness.any { (it.weight ?: 0.0) > 0.0 }) emptyList() else rides
            return weeks.map { week ->
                val end = minOf(LocalDates.addDays(week, 6), today)
                val weighIns = wellness.filter { it.day in week..end }.mapNotNull { it.weight?.takeIf { w -> w > 0 } }
                val kg = weighIns.takeIf { it.isNotEmpty() }?.average()
                    ?: fromRides.filter { it.day in week..end }.mapNotNull { it.weight?.takeIf { w -> w > 0 } }.sorted()
                        .takeIf { it.isNotEmpty() }?.let { w -> (w[(w.size - 1) / 2] + w[w.size / 2]) / 2.0 }
                val cp = cpByWeek[week]
                val power = cp ?: ftp.takeIf { it > 0 }?.roundToInt()
                WeightWeek(week, kg, if (kg != null && power != null) power / kg else null, if (cp != null) "CP" else "FTP", power)
            }
        }
    }
}
