package fit.daft.training.history

import fit.daft.training.model.RideSummary
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/training/merge.js`.
 *
 * Deduplication invariants:
 * - Drops external duplicates matching `auukiRideId` or overlapping `>= 80%`
 *   of the shorter activity's duration in the same sport family.
 * - Priority: `own (onPhone && !source) = -1`, else `PRIORITY[source] (garmin=0, fit=1, intervals=2, other=3)`
 *   plus `+10` when `!hasFile`.
 * - Power curve / FTP / zones use cycling only ([isCycling]); form / volume count all sports.
 */
object Merge {
    const val OVERLAP: Double = 0.8
    private const val DAY_MS: Double = 86_400_000.0
    private val PRIORITY: Map<String, Int> = mapOf(
        "garmin" to 0,
        "fit" to 1,
        "intervals" to 2,
    )

    fun isCycling(summary: RideSummary?): Boolean {
        val sport = summary?.sport?.lowercase() ?: return true
        return sport.isEmpty() || sport == "cycling"
    }

    private fun sportKey(summary: RideSummary?): String {
        val s = summary?.sport?.lowercase() ?: return "cycling"
        return when {
            s.isEmpty() || s == "cycling" -> "cycling"
            s.contains("run") -> "run"
            s.contains("swim") -> "swim"
            else -> s
        }
    }

    fun hasFile(summary: RideSummary?): Boolean =
        summary?.source.isNullOrEmpty() || summary.source == "fit" || summary.hasFit == true

    fun rank(summary: RideSummary): Int {
        if (summary.onPhone && summary.source.isNullOrEmpty()) return -1
        if (summary.source.isNullOrEmpty()) return -1
        val base = PRIORITY[summary.source] ?: 3
        return base + if (hasFile(summary)) 0 else 10
    }

    fun sameRide(a: RideSummary, b: RideSummary): Boolean {
        if (a.auukiRideId != null && a.auukiRideId == b.id) return true
        if (b.auukiRideId != null && b.auukiRideId == a.id) return true
        if (sportKey(a) != sportKey(b)) return false
        val durA = a.duration
        val durB = b.duration
        if (!(durA > 0.0) || !(durB > 0.0)) return false
        val a0 = a.start.toDouble()
        val a1 = a0 + durA * 1000.0
        val b0 = b.start.toDouble()
        val b1 = b0 + durB * 1000.0
        val overlap = min(a1, b1) - max(a0, b0)
        val shorter = min(durA, durB) * 1000.0
        return overlap >= OVERLAP * shorter
    }

    private fun bucket(startMs: Long): Long = floor(startMs.toDouble() / DAY_MS).toLong()

    private fun absorb(winner: RideSummary, loser: RideSummary): RideSummary {
        val mergedIds = (winner.mergedIds + loser.id + loser.mergedIds).distinct().filter { it != winner.id }
        return winner.copy(
            mergedIds = mergedIds,
            name = winner.name ?: loser.name,
            distance = winner.distance ?: loser.distance,
            elevationGain = winner.elevationGain ?: loser.elevationGain,
            avgHr = winner.avgHr ?: loser.avgHr,
            maxHr = winner.maxHr ?: loser.maxHr,
            avgCadence = winner.avgCadence ?: loser.avgCadence,
            tss = if ((winner.tss ?: 0.0) > 0.0) winner.tss else loser.tss,
            subSport = winner.subSport ?: loser.subSport,
            notes = winner.notes ?: loser.notes,
            rating = winner.rating ?: loser.rating,
        )
    }

    fun mergeRides(own: List<RideSummary>, external: List<RideSummary> = emptyList()): List<RideSummary> {
        val all = (own + external).sortedWith(compareBy<RideSummary> { rank(it) }.thenBy { it.start })
        val winners = ArrayList<RideSummary>()
        val byBucket = HashMap<Long, MutableList<Int>>()
        val byId = HashMap<String, Int>()

        for (candidate in all) {
            var matchedIdx: Int? = null
            // Check direct auukiRideId match first
            if (candidate.auukiRideId != null) {
                matchedIdx = byId[candidate.auukiRideId]
            }
            if (matchedIdx == null) {
                matchedIdx = byId[candidate.id]
            }
            if (matchedIdx == null) {
                val b = bucket(candidate.start)
                outer@ for (db in -1L..1L) {
                    val list = byBucket[b + db] ?: continue
                    for (idx in list) {
                        if (sameRide(winners[idx], candidate)) {
                            matchedIdx = idx
                            break@outer
                        }
                    }
                }
            }
            if (matchedIdx != null) {
                val updated = absorb(winners[matchedIdx], candidate)
                winners[matchedIdx] = updated
                byId[candidate.id] = matchedIdx
            } else {
                val idx = winners.size
                winners.add(candidate)
                val b = bucket(candidate.start)
                byBucket.getOrPut(b) { ArrayList() }.add(idx)
                byId[candidate.id] = idx
            }
        }
        return winners.sortedBy { it.start }
    }

    fun countable(summaries: List<RideSummary>): List<RideSummary> =
        summaries.filter { !it.hidden }
}
