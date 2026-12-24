package fit.daft.protocol.grading

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.ChallengeRules
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.Challenges
import fit.daft.protocol.DateWindow
import fit.daft.protocol.LatLon
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.Proof
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives

/**
 * Pure on-device ride/block/totals/quest challenge grader (gv=1 & gv=2).
 * Ported from `src/daft-backend/challenge-grader.js`.
 */
data class GradeSample(
    val t: Double? = null,
    val power: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speed: Double? = null,
    val distance: Double? = null,
    val altitude: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

data class GradePause(val start: Double, val end: Double)

data class GradeRideInput(
    val startMs: Long = 0L,
    val sport: String? = null,
    val subSport: String? = null,
    val ftp: Double? = null,
    val samples: List<GradeSample> = emptyList(),
    val pauses: List<GradePause> = emptyList(),
    val workoutIntervalDurations: List<Int>? = null,
    val source: String? = null,
    val id: String? = null,
)

data class GradeAthlete(
    val ftp: Double? = null,
    val cp: Double? = null,
    val wprime: Double? = null,
    val weight: Double? = null,
    val lthr: Double? = null,
    val runningPace: Double? = null,
)

data class GradeSummaryHint(
    val id: String? = null,
    val startMs: Long? = null,
    val day: String? = null,
    val durationS: Int? = null,
    val distanceM: Double? = null,
    val kj: Double? = null,
    val tss: Double? = null,
    val ftp: Double? = null,
    val lthr: Double? = null,
    val weight: Double? = null,
    val runningPace: Double? = null,
    val sport: String? = null,
    val subSport: String? = null,
    val source: String? = null,
)

data class Graded(
    val pass: Boolean,
    val reasons: List<String>,
    val proof: Proof,
    val fitSha256: String,
)

data class GradedBlock(
    val pass: Boolean,
    val reasons: List<String>,
    val proof: Proof?,
    val sessions: Int,
)

data class NextMedalTarget(val medal: String, val target: Double)

data class GradedV2(
    val pass: Boolean,
    val medal: String?,
    val value: Double?,
    val next: NextMedalTarget?,
    val reasons: List<String>,
    val proof: Proof?,
    val fitSha256: String = "",
    val rideIds: List<String> = emptyList(),
    val progressDone: Int? = null,
    val progressOf: Int? = null,
)

data class GradeAssetsV2(
    val segmentPolyline: String? = null,
    val segmentPoints: List<LatLon>? = null,
    val workoutSteps: List<WorkoutStepV2>? = null,
)

data class GradeTotalsEntry(
    val rideId: String? = null,
    val ride: GradeRideInput,
    val fitBytes: ByteArray,
    val athlete: GradeAthlete = GradeAthlete(),
    val summary: GradeSummaryHint? = null,
)

data class GradeQuestPart(
    val coordinate: String,
    val medal: String?,
    val proof: Proof?,
)

data class PlannedWorkoutInterval(val duration: Int, val powerSteps: List<Pair<Int, Int>>)
data class PlannedWorkout(val name: String, val description: String, val intervals: List<PlannedWorkoutInterval>)

object ChallengeGrader {
    const val ON_TARGET_PCT = 5
    private const val DAY_S = 86_400L
    private const val DAY_MS = 86_400_000L
    private const val SPIKE_WINDOW = 15
    private const val SPIKE_M = 8.0
    private const val DECOUPLING_MIN = 45 * 60
    private const val DECOUPLING_SKIP = 10 * 60

    private val MEDAL_ORDER = listOf("bronze", "silver", "gold", "signature")
    private val INDOOR_SUBS = setOf("virtual", "indoor", "treadmill")
    private val PACE_NOT_COMPARABLE = setOf("trail", "treadmill", "virtual")

    fun medalRankOf(medal: String?): Int = if (medal == null) -1 else MEDAL_ORDER.indexOf(medal)

    fun earnedMedalOf(
        medals: MedalThresholds,
        value: Double?,
        lowerIsBetter: Boolean = false,
    ): String? {
        if (value == null || !value.isFinite()) return null
        fun meets(target: Double?): Boolean = target != null && if (lowerIsBetter) value <= target else value >= target
        if (medals.signature != null) return if (meets(medals.signature)) "signature" else null
        if (meets(medals.gold)) return "gold"
        if (meets(medals.silver)) return "silver"
        if (meets(medals.bronze)) return "bronze"
        return null
    }

    fun nextMedalTargetOf(medals: MedalThresholds, earned: String?): NextMedalTarget? {
        if (medals.signature != null) {
            return if (earned == "signature") null else NextMedalTarget("signature", medals.signature)
        }
        val order = listOf("bronze", "silver", "gold")
        val startIdx = if (earned != null) maxOf(0, order.indexOf(earned) + 1) else 0
        for (i in startIdx until order.size) {
            val m = order[i]
            val t = medals[m]
            if (t != null) return NextMedalTarget(m, t)
        }
        return null
    }

    /** Runs, walks and hikes: what a running challenge counts. */
    fun isOnFoot(sport: String?): Boolean {
        val s = (sport ?: "").lowercase()
        return s.contains("run") || s.contains("walk") || s.contains("hik")
    }

    private fun sportOf(ride: GradeRideInput): String = if (isOnFoot(ride.sport)) "running" else "cycling"

    private fun familyOf(sport: String?): String {
        val s = (sport ?: "cycling").lowercase()
        return when {
            sport.isNullOrEmpty() || s == "cycling" -> "cycling"
            s.contains("run") -> "running"
            else -> "other"
        }
    }

    private fun isIndoor(sport: String?, subSport: String?, source: String?, id: String?): Boolean {
        val own = source.isNullOrEmpty() && !(id ?: "").let { it.startsWith("garmin-") || it.startsWith("icu-") || it.startsWith("fit-") }
        val sub = subSport ?: if (familyOf(sport) == "cycling" && own) "indoor" else null
        return sub in INDOOR_SUBS
    }

    private fun isWhere(sport: String?, subSport: String?, source: String?, id: String?, where: String): Boolean =
        where == "all" || where == "any" || if (where == "indoor") isIndoor(sport, subSport, source, id) else !isIndoor(sport, subSport, source, id)

    private fun paceComparable(sport: String?, subSport: String?): Boolean =
        familyOf(sport) == "running" && subSport !in PACE_NOT_COMPARABLE

    private fun activeOf(samples: List<GradeSample>, pauses: List<GradePause>): List<GradeSample> =
        samples.filterIndexed { t, _ -> pauses.none { t >= it.start && t < it.end } }

    private fun sha256Hex(bytes: ByteArray): String = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes))

    // Pure civil-date conversion from Unix epoch seconds (Howard Hinnant algorithm) — avoids java.time in commonMain.
    private fun civilFromDays(zIn: Long): Triple<Int, Int, Int> {
        val z = zIn + 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
        var y = (yoe + era * 400L).toInt()
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val d = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
        val m = (mp + if (mp < 10L) 3L else -9L).toInt()
        if (m <= 2) y += 1
        return Triple(y, m, d)
    }

    private fun daysFromCivil(yIn: Int, m: Int, d: Int): Long {
        val y = yIn - if (m <= 2) 1 else 0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m + if (m > 2) -3 else 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    fun isoSeconds(ms: Long): String {
        val totalS = kotlin.math.floor(ms.toDouble() / 1000.0).toLong()
        val days = MathFloorDiv(totalS, DAY_S)
        val sod = totalS - days * DAY_S
        val (y, m, d) = civilFromDays(days)
        val hh = sod / 3600L
        val mm = (sod % 3600L) / 60L
        val ss = sod % 60L
        return "${y.toString().padStart(4, '0')}-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}T" +
            "${hh.toString().padStart(2, '0')}:${mm.toString().padStart(2, '0')}:${ss.toString().padStart(2, '0')}Z"
    }

    private fun MathFloorDiv(a: Long, b: Long): Long {
        val q = a / b
        val r = a - q * b
        return if (r < 0) q - 1 else q
    }

    private fun utcDay(ms: Long): String = isoSeconds(ms).substring(0, 10)

    private fun parseDayMs(iso: String): Long {
        val y = iso.substring(0, 4).toInt()
        val m = iso.substring(5, 7).toInt()
        val d = iso.substring(8, 10).toInt()
        val hh = iso.substring(11, 13).toLong()
        val mm = iso.substring(14, 16).toLong()
        val ss = iso.substring(17, 19).toLong()
        return (daysFromCivil(y, m, d) * DAY_S + hh * 3600L + mm * 60L + ss) * 1000L
    }

    private fun daysBetween(a: String, b: String): Long {
        val da = daysFromCivil(a.substring(0, 4).toInt(), a.substring(5, 7).toInt(), a.substring(8, 10).toInt())
        val db = daysFromCivil(b.substring(0, 4).toInt(), b.substring(5, 7).toInt(), b.substring(8, 10).toInt())
        return db - da
    }

    fun minWbalPct(active: List<GradeSample>, cp: Double, wprime: Double): Int? {
        if (cp <= 0.0 || wprime <= 0.0 || active.none { (it.power ?: 0.0) > 0.0 }) return null
        var wbal = wprime
        var low = wprime
        for (s in active) {
            val p = s.power?.takeIf { it > 0.0 } ?: 0.0
            if (p < cp) {
                wbal += (cp - p) * minOf(1.0, (wprime - wbal) / wprime)
            } else {
                wbal -= (p - cp)
            }
            if (wbal < low) low = wbal
        }
        return SharePrivacy.jsRound((low / wprime) * 100.0).toInt().coerceIn(0, 100)
    }

    fun distanceOf(active: List<GradeSample>): Int? {
        val d = active.mapNotNull { it.distance?.takeIf(Double::isFinite) }
        if (d.size > 1) return SharePrivacy.jsRound(d.max() - d.min()).toInt()
        val sum = active.sumOf { it.speed?.takeIf { v -> v.isFinite() && v > 0.0 } ?: 0.0 }
        return if (sum > 0.0) SharePrivacy.jsRound(sum).toInt() else null
    }

    fun climbOf(active: List<GradeSample>): Int? {
        val alt = active.filterIndexed { i, _ -> i % 10 == 0 }.mapNotNull { it.altitude?.takeIf(Double::isFinite) }
        if (alt.size < 2) return null
        var up = 0.0
        for (i in 1 until alt.size) if (alt[i] > alt[i - 1]) up += alt[i] - alt[i - 1]
        return SharePrivacy.jsRound(up).toInt()
    }

    fun despikedClimbOf(active: List<GradeSample>): Int? {
        val half = SPIKE_WINDOW / 2
        val smoothed = ArrayList<Double?>(active.size)
        for (i in active.indices) {
            val cur = active[i].altitude?.takeIf(Double::isFinite)
            if (cur == null) { smoothed.add(null); continue }
            val xs = ArrayList<Double>(SPIKE_WINDOW)
            val lo = maxOf(0, i - half)
            val hi = minOf(active.size - 1, i + half)
            for (k in lo..hi) {
                active[k].altitude?.takeIf(Double::isFinite)?.let { xs.add(it) }
            }
            if (xs.size < 3) {
                smoothed.add(cur)
            } else {
                xs.sort()
                val m = xs[xs.size / 2]
                smoothed.add(if (kotlin.math.abs(cur - m) <= SPIKE_M) cur else m)
            }
        }
        val alt = smoothed.filterIndexed { i, _ -> i % 10 == 0 }.filterNotNull()
        if (alt.size < 2) return null
        var up = 0.0
        for (i in 1 until alt.size) if (alt[i] > alt[i - 1]) up += alt[i] - alt[i - 1]
        return SharePrivacy.jsRound(up).toInt()
    }

    fun avgHrOf(active: List<GradeSample>): Int? {
        val hrs = active.mapNotNull { it.heartRate?.takeIf { h -> h.isFinite() && h > 0.0 } }
        if (hrs.isEmpty()) return null
        return SharePrivacy.jsRound(hrs.sum() / hrs.size).toInt()
    }

    fun workKjOf(active: List<GradeSample>): Int {
        var joules = 0.0
        var hasPower = false
        for (s in active) {
            val p = s.power
            if (p != null && p.isFinite() && p > 0.0) {
                hasPower = true
                joules += p
            }
        }
        return if (hasPower) SharePrivacy.jsRound(joules / 1000.0).toInt() else 0
    }

    private fun decouplingOf(samples: List<GradeSample>): Double? {
        if (samples.size < DECOUPLING_MIN) return null
        val rest = samples.subList(DECOUPLING_SKIP, samples.size)
        val half = rest.size / 2
        fun ef(slice: List<GradeSample>): Double? {
            var pSum = 0.0; var hSum = 0.0; var n = 0
            for (s in slice) {
                val p = s.power; val h = s.heartRate
                if (p != null && p > 0.0 && h != null && h > 0.0) { pSum += p; hSum += h; n++ }
            }
            return if (n >= 60) (pSum / n) / (hSum / n) else null
        }
        val a = ef(rest.subList(0, half)) ?: return null
        val b = ef(rest.subList(half, rest.size)) ?: return null
        return SharePrivacy.jsRound(((a - b) / a) * 1000.0) / 10.0
    }

    fun bestMeanOver(values: List<Double?>, window: Int): Double? {
        if (window <= 0 || values.size < window) return null
        var sum = 0.0
        var best = Double.NEGATIVE_INFINITY
        for (i in values.indices) {
            sum += values[i]?.takeIf(Double::isFinite) ?: 0.0
            if (i >= window) sum -= values[i - window]?.takeIf(Double::isFinite) ?: 0.0
            if (i >= window - 1 && sum > best) best = sum
        }
        return if (best.isFinite()) best / window else null
    }

    fun fastestOver(active: List<GradeSample>, metres: Double): Double? {
        if (active.size < 2) return null
        val fromFile = active.map { it.distance }
        val dist = DoubleArray(active.size)
        if (fromFile.count { it != null && it.isFinite() } > active.size / 2) {
            var last = 0.0
            for (k in fromFile.indices) {
                val v = fromFile[k]
                if (v != null && v.isFinite()) last = v
                dist[k] = last
            }
        } else {
            var d = 0.0
            for (k in active.indices) {
                val sp = active[k].speed
                if (sp != null && sp.isFinite() && sp > 0.0) d += sp
                dist[k] = d
            }
        }
        var best: Double? = null
        var i = 0
        for (j in 1 until dist.size) {
            if (dist[j] - dist[0] < metres) continue
            while (i + 1 < j && dist[j] - dist[i + 1] >= metres) i++
            val startAt = dist[j] - metres
            val span = dist[i + 1] - dist[i]
            val frac = if (span > 0.0) ((startAt - dist[i]) / span).coerceIn(0.0, 1.0) else 0.0
            val t = j - (i + frac)
            if (best == null || t < best) best = t
        }
        return best?.let { SharePrivacy.jsRound(it * 10.0) / 10.0 }
    }

    fun workoutFromSteps(steps: List<WorkoutStepV2>, ftp: Double, name: String = "", description: String = ""): PlannedWorkout {
        fun watts(v: Double, unit: String): Int =
            if (unit == "w") SharePrivacy.jsRound(v).toInt() else SharePrivacy.jsRound((v / 100.0) * ftp).toInt()
        val intervals = steps.map { st ->
            val pFrom = watts(st.from, st.unit)
            val pTo = if (st.to != null) watts(st.to, st.unit) else pFrom
            val powerSteps = if (pFrom == pTo) {
                listOf(st.d to pFrom)
            } else {
                val half = st.d / 2
                listOf(half to pFrom, (st.d - half) to pTo)
            }
            PlannedWorkoutInterval(st.d, powerSteps)
        }
        return PlannedWorkout(name, description, intervals)
    }

    private fun followedWorkout(ride: GradeRideInput, expected: PlannedWorkout): Boolean {
        val got = ride.workoutIntervalDurations ?: return false
        if (got.size != expected.intervals.size) return false
        return got.indices.all { i -> kotlin.math.abs(got[i] - expected.intervals[i].duration) <= 1 }
    }

    private fun longestStreakDays(days: List<String>): Pair<Int, List<String>> {
        val uniq = days.distinct().sorted()
        if (uniq.isEmpty()) return 0 to emptyList()
        var bestStart = 0; var bestLen = 1; var curStart = 0; var curLen = 1
        for (i in 1 until uniq.size) {
            if (daysBetween(uniq[i - 1], uniq[i]) == 1L) {
                curLen++
                if (curLen >= bestLen) { bestLen = curLen; bestStart = curStart }
            } else {
                curStart = i; curLen = 1
            }
        }
        return bestLen to uniq.subList(bestStart, bestStart + bestLen)
    }

    // --- Frozen gv = 1 ---

    fun gradeRide(
        ride: GradeRideInput,
        fitBytes: ByteArray,
        rules: ChallengeRules,
        athlete: GradeAthlete = GradeAthlete(),
        complianceOverride: Int? = null,
        driftOverride: Double? = null,
    ): Graded {
        val active = activeOf(ride.samples, ride.pauses)
        val sport = sportOf(ride)
        val onFoot = sport == "running"
        val ftp = athlete.ftp ?: ride.ftp ?: 0.0
        val driftRaw = driftOverride ?: if (!onFoot && active.any { (it.power ?: 0.0) > 0.0 } && active.any { (it.heartRate ?: 0.0) > 0.0 }) {
            decouplingOf(active)
        } else null
        val fitSha256 = sha256Hex(fitBytes)
        val proof = Proof(
            v = Challenges.PROOF_VERSION,
            fitSha256Prefix = fitSha256.take(12),
            completedAt = isoSeconds(ride.startMs + ride.samples.size * 1000L),
            durationS = active.size,
            compliancePct = if (onFoot) null else complianceOverride,
            cardiacDriftPct = driftRaw?.takeIf(Double::isFinite)?.let { SharePrivacy.jsRound(it * 10.0) / 10.0 },
            minWbalPct = if (onFoot) null else minWbalPct(active, athlete.cp ?: ftp, athlete.wprime ?: 0.0),
            distanceM = if (rules.minDistanceM != null) distanceOf(active) else null,
            distancePresent = rules.minDistanceM != null,
            climbM = if (rules.minClimbM != null) climbOf(active) else null,
            climbPresent = rules.minClimbM != null,
        )
        Challenges.canonicalProof(proof)
        val reasons = ArrayList<String>()
        if (rules.sport != "multisport" && rules.sport != sport) reasons.add("sport")
        if (rules.minDurationS != null && proof.durationS < rules.minDurationS) reasons.add("duration")
        if (rules.minDistanceM != null && (proof.distanceM ?: 0) < rules.minDistanceM) reasons.add("distance")
        if (rules.minClimbM != null && (proof.climbM ?: 0) < rules.minClimbM) reasons.add("climb")
        if (rules.minCompliancePct != null && (proof.compliancePct == null || proof.compliancePct < rules.minCompliancePct)) reasons.add("compliance")
        if (rules.maxDriftTenths != null && (proof.cardiacDriftPct == null || proof.cardiacDriftPct * 10.0 > rules.maxDriftTenths)) reasons.add("drift")
        return Graded(pass = reasons.isEmpty(), reasons = reasons, proof = proof, fitSha256 = fitSha256)
    }

    fun gradeBlock(rules: ChallengeRules, graded: List<Graded>): GradedBlock {
        require(rules.minSessions != null && rules.windowDays != null) { "Not a block challenge" }
        val good = graded.filter { it.pass }.sortedBy { parseDayMs(it.proof.completedAt) }
        if (good.isEmpty()) return GradedBlock(false, listOf("sessions"), null, 0)
        val last = parseDayMs(good.last().proof.completedAt)
        val seen = LinkedHashMap<String, Graded>()
        for (g in good) {
            if (last - parseDayMs(g.proof.completedAt) < rules.windowDays * DAY_MS) seen[g.fitSha256] = g
        }
        val inWindow = seen.values.toList()
        if (inWindow.size < rules.minSessions) return GradedBlock(false, listOf("sessions"), null, inWindow.size)
        val comp = if (inWindow.any { it.proof.compliancePct == null }) null else inWindow.minOf { it.proof.compliancePct!! }
        val drift = if (inWindow.any { it.proof.cardiacDriftPct == null }) null else inWindow.maxOf { it.proof.cardiacDriftPct!! }
        val wbal = if (inWindow.any { it.proof.minWbalPct == null }) null else inWindow.minOf { it.proof.minWbalPct!! }
        val combinedHash = sha256Hex(inWindow.map { it.fitSha256 }.sorted().joinToString("\n").encodeToByteArray()).take(12)
        val proof = Proof(
            v = Challenges.PROOF_VERSION,
            fitSha256Prefix = combinedHash,
            completedAt = good.last().proof.completedAt,
            durationS = inWindow.sumOf { it.proof.durationS },
            compliancePct = comp,
            cardiacDriftPct = drift,
            minWbalPct = wbal,
            distanceM = if (rules.minDistanceM != null) inWindow.sumOf { it.proof.distanceM ?: 0 } else null,
            distancePresent = rules.minDistanceM != null,
            climbM = if (rules.minClimbM != null) inWindow.sumOf { it.proof.climbM ?: 0 } else null,
            climbPresent = rules.minClimbM != null,
            sessions = inWindow.size,
        )
        Challenges.canonicalProof(proof)
        return GradedBlock(true, emptyList(), proof, inWindow.size)
    }

    // --- Challenge Studio gv = 2 ---

    data class BaseEvalV2(
        val reasons: List<String>,
        val active: List<GradeSample>,
        val rideSport: String,
        val onFoot: Boolean,
        val ftp: Double,
        val lthr: Double?,
        val startMs: Long,
        val endMs: Long,
        val day: String,
        val fitSha256: String,
        val completedAt: String,
        val cardiacDriftPct: Double?,
        val minWbal: Int?,
        val avgHr: Int?,
        val hasHrLimit: Boolean,
    )

    fun evaluateRideBaseV2(
        ride: GradeRideInput,
        fitBytes: ByteArray,
        ruleSport: String,
        spec: ChallengeSpecV2,
        athlete: GradeAthlete = GradeAthlete(),
        summary: GradeSummaryHint? = null,
        joinedAt: Long? = null,
        driftOverride: Double? = null,
    ): BaseEvalV2 {
        val active = activeOf(ride.samples, ride.pauses)
        val rideSport = sportOf(ride)
        val onFoot = rideSport == "running"
        val ftp = athlete.ftp ?: ride.ftp ?: summary?.ftp ?: 0.0
        val lthr = athlete.lthr ?: summary?.lthr
        val startMs = if (ride.startMs != 0L) ride.startMs else (summary?.startMs ?: 0L)
        val durS = if (ride.samples.isNotEmpty()) ride.samples.size else (summary?.durationS ?: 0)
        val endMs = startMs + durS * 1000L
        val day = summary?.day ?: utcDay(startMs)
        val fitSha256 = sha256Hex(fitBytes)
        val driftRaw = driftOverride ?: if (!onFoot && active.any { (it.power ?: 0.0) > 0.0 } && active.any { (it.heartRate ?: 0.0) > 0.0 }) {
            decouplingOf(active)
        } else null
        val cardiacDriftPct = driftRaw?.takeIf(Double::isFinite)?.let { SharePrivacy.jsRound(it * 10.0) / 10.0 }
        val minWbal = if (onFoot) null else minWbalPct(active, athlete.cp ?: ftp, athlete.wprime ?: 0.0)
        val avgHr = avgHrOf(active)

        val reasons = ArrayList<String>()
        if (ruleSport != "multisport" && ruleSport != rideSport) reasons.add("sport")
        if (spec.env != null && spec.env != "any") {
            if (!isWhere(ride.sport ?: summary?.sport ?: rideSport, ride.subSport ?: summary?.subSport, summary?.source ?: ride.source, summary?.id ?: ride.id, spec.env)) {
                reasons.add("env")
            }
        }
        val countEarlier = spec.window?.countEarlierInWindow == true
        if (joinedAt != null && !countEarlier && startMs < joinedAt) reasons.add("before-join")
        if (spec.window is DateWindow.Dates && (day < spec.window.from || day > spec.window.to)) reasons.add("window")

        val lim = spec.limits
        if (lim != null) {
            if (lim.minDurationS != null && active.size < lim.minDurationS) reasons.add("duration")
            if (lim.maxAvgHrBpm != null && (avgHr == null || avgHr > lim.maxAvgHrBpm)) reasons.add("hr")
            if (lim.maxAvgHrPctLthr != null) {
                if (lthr == null || !lthr.isFinite() || lthr <= 0.0) reasons.add("lthr")
                else if (avgHr == null || avgHr > (lim.maxAvgHrPctLthr / 100.0) * lthr) reasons.add("hr")
            }
            if (lim.maxDriftTenths != null && (cardiacDriftPct == null || cardiacDriftPct * 10.0 > lim.maxDriftTenths)) reasons.add("drift")
            if (lim.minWbalPct != null && (minWbal == null || minWbal < lim.minWbalPct)) reasons.add("wbal")
        }
        return BaseEvalV2(
            reasons = reasons,
            active = active,
            rideSport = rideSport,
            onFoot = onFoot,
            ftp = ftp,
            lthr = lthr,
            startMs = startMs,
            endMs = endMs,
            day = day,
            fitSha256 = fitSha256,
            completedAt = isoSeconds(endMs),
            cardiacDriftPct = cardiacDriftPct,
            minWbal = minWbal,
            avgHr = avgHr,
            hasHrLimit = lim != null && (lim.maxAvgHrBpm != null || lim.maxAvgHrPctLthr != null),
        )
    }

    fun gradeRideV2(
        ride: GradeRideInput,
        fitBytes: ByteArray,
        sport: String,
        spec: ChallengeSpecV2,
        athlete: GradeAthlete = GradeAthlete(),
        summary: GradeSummaryHint? = null,
        joinedAt: Long? = null,
        assets: GradeAssetsV2 = GradeAssetsV2(),
        workoutScoreProvider: ((GradeRideInput, PlannedWorkout, Double) -> Pair<Int?, Int?>)? = null,
        paceScoreProvider: ((GradeRideInput, List<WorkoutStepV2>, Double?) -> Pair<Int?, Int?>)? = null,
        gapProvider: ((GradeRideInput) -> List<Double?>?)? = null,
        driftOverride: Double? = null,
    ): GradedV2 {
        val base = evaluateRideBaseV2(ride, fitBytes, sport, spec, athlete, summary, joinedAt, driftOverride)
        return when (val block = spec.block) {
            is BlockSpec.Segment -> {
                val segIn = SegmentInput(
                    points = assets.segmentPoints,
                    polyline = block.polyline ?: assets.segmentPolyline,
                    startBearingDeg = block.startBearingDeg,
                    finishBearingDeg = block.finishBearingDeg,
                    gateM = block.gateM,
                    corridorM = block.corridorM,
                    minCoveragePct = block.minCoveragePct,
                )
                val match = SegmentMatcher.matchSegment(segIn, ride.samples.map { TrackSample(it.t, it.lat, it.lon) })
                val reasons = base.reasons.toMutableList()
                if (!match.matched || match.best == null) reasons.add(match.reason ?: "segment")
                val value = match.best?.elapsedS
                val medal = if (reasons.isEmpty()) earnedMedalOf(block.medals, value, lowerIsBetter = true) else null
                if (reasons.isEmpty() && medal == null) reasons.add("medals")
                val next = nextMedalTargetOf(block.medals, medal)
                if (medal == null || match.best == null) {
                    return GradedV2(false, null, value, next, reasons, null, base.fitSha256)
                }
                val proof = Proof(
                    v = Challenges.PROOF_V2,
                    gv = Challenges.GRADER_V2,
                    medal = medal,
                    fitSha256Prefix = base.fitSha256.take(12),
                    completedAt = base.completedAt,
                    durationS = base.active.size,
                    compliancePct = null,
                    cardiacDriftPct = base.cardiacDriftPct,
                    minWbalPct = base.minWbal,
                    segmentTimeS = match.best.elapsedS,
                    startOffsetS = match.best.startOffsetS,
                    finishOffsetS = match.best.finishOffsetS,
                    coveragePct = match.best.coveragePct,
                    avgHrBpm = if (base.hasHrLimit) base.avgHr else null,
                )
                Challenges.canonicalProof(proof)
                GradedV2(true, medal, value, next, emptyList(), proof, base.fitSha256)
            }

            is BlockSpec.BestEffort -> {
                val frozenFtp = ride.ftp ?: summary?.ftp ?: athlete.ftp ?: 0.0
                val reasons = base.reasons.toMutableList()
                var value: Double? = null
                when (val m = block.metric) {
                    "power_w", "power_wkg", "power_pct_ftp" -> {
                        val watts = if (base.active.any { (it.power ?: 0.0) > 0.0 }) {
                            bestMeanOver(base.active.map { it.power }, block.targetWindow)
                        } else null
                        if (watts == null) reasons.add("power")
                        else when (m) {
                            "power_w" -> value = SharePrivacy.jsRound(watts * 10.0) / 10.0
                            "power_wkg" -> {
                                val kg = summary?.weight ?: athlete.weight
                                if (kg == null || kg <= 0.0) reasons.add("weight")
                                else value = SharePrivacy.jsRound((watts / kg) * 100.0) / 100.0
                            }
                            else -> {
                                if (frozenFtp <= 0.0) reasons.add("ftp")
                                else value = SharePrivacy.jsRound((watts / frozenFtp) * 1000.0) / 10.0
                            }
                        }
                    }
                    else -> if (!paceComparable(summary?.sport ?: ride.sport, summary?.subSport ?: ride.subSport)) {
                        reasons.add("pace-not-comparable")
                    } else if (m == "run_distance_s") {
                        value = fastestOver(base.active, block.targetWindow.toDouble())
                        if (value == null) reasons.add("distance")
                    } else {
                        val pace = summary?.runningPace ?: athlete.runningPace
                        val gaps = gapProvider?.invoke(ride)
                        val gap = gaps?.let { bestMeanOver(it, block.targetWindow) }
                        if (pace == null || pace <= 0.0) reasons.add("threshold")
                        else if (gap == null || gap <= 0.0) reasons.add("pace")
                        else value = SharePrivacy.jsRound((gap / (1000.0 / pace)) * 1000.0) / 10.0
                    }
                }
                val lowerIsBetter = block.metric == "run_distance_s"
                val medal = if (reasons.isEmpty()) earnedMedalOf(block.medals, value, lowerIsBetter) else null
                if (reasons.isEmpty() && medal == null) reasons.add("medals")
                val next = nextMedalTargetOf(block.medals, medal)
                if (medal == null || value == null) {
                    return GradedV2(false, null, value, next, reasons, null, base.fitSha256)
                }
                val proof = Proof(
                    v = Challenges.PROOF_V2,
                    gv = Challenges.GRADER_V2,
                    medal = medal,
                    fitSha256Prefix = base.fitSha256.take(12),
                    completedAt = base.completedAt,
                    durationS = base.active.size,
                    compliancePct = null,
                    cardiacDriftPct = base.cardiacDriftPct,
                    minWbalPct = base.minWbal,
                    bestValue = value,
                    avgHrBpm = if (base.hasHrLimit) base.avgHr else null,
                )
                Challenges.canonicalProof(proof)
                GradedV2(true, medal, value, next, emptyList(), proof, base.fitSha256)
            }

            is BlockSpec.Workout -> {
                val frozenFtp = ride.ftp ?: summary?.ftp ?: athlete.ftp ?: 0.0
                val reasons = base.reasons.toMutableList()
                val steps = block.steps ?: assets.workoutSteps
                var compliance: Int? = null
                var completed: Int? = null
                if (steps.isNullOrEmpty()) {
                    reasons.add("workout-file")
                } else if (block.targetType == "pace") {
                    val pace = summary?.runningPace ?: athlete.runningPace
                    if (sportOf(ride) != "running") reasons.add("sport")
                    else if (block.scale == "personal" && (pace == null || pace <= 0.0)) reasons.add("threshold")
                    else {
                        val scores = paceScoreProvider?.invoke(ride, steps, if (pace != null && pace > 0.0) 1000.0 / pace else null) ?: (null to null)
                        compliance = scores.first; completed = scores.second
                        if (completed == null || completed < (block.minCompletedPct ?: 85)) reasons.add("completed")
                    }
                } else if (block.scale == "personal" && frozenFtp <= 0.0) {
                    reasons.add("ftp")
                } else {
                    val expected = workoutFromSteps(steps, frozenFtp)
                    if (!followedWorkout(ride, expected)) {
                        reasons.add("workout")
                    } else {
                        val scores = workoutScoreProvider?.invoke(ride, expected, frozenFtp) ?: (null to null)
                        compliance = scores.first; completed = scores.second
                        if (completed == null || completed < (block.minCompletedPct ?: 85)) reasons.add("completed")
                    }
                }
                val medal = if (reasons.isEmpty()) earnedMedalOf(block.medals, compliance?.toDouble()) else null
                if (reasons.isEmpty() && medal == null) reasons.add("medals")
                val next = nextMedalTargetOf(block.medals, medal)
                if (medal == null || compliance == null || completed == null) {
                    return GradedV2(false, null, compliance?.toDouble(), next, reasons, null, base.fitSha256)
                }
                val proof = Proof(
                    v = Challenges.PROOF_V2,
                    gv = Challenges.GRADER_V2,
                    medal = medal,
                    fitSha256Prefix = base.fitSha256.take(12),
                    completedAt = base.completedAt,
                    durationS = base.active.size,
                    compliancePct = compliance,
                    cardiacDriftPct = base.cardiacDriftPct,
                    minWbalPct = base.minWbal,
                    completedPct = completed,
                    avgHrBpm = if (base.hasHrLimit) base.avgHr else null,
                )
                Challenges.canonicalProof(proof)
                GradedV2(true, medal, compliance.toDouble(), next, emptyList(), proof, base.fitSha256)
            }

            else -> throw IllegalArgumentException("Unsupported single-ride block in gradeRideV2: ${block.kind}")
        }
    }

    fun gradeQuestV2(spec: ChallengeSpecV2, parts: List<GradeQuestPart>): GradedV2 {
        val block = spec.block as? BlockSpec.Quest ?: throw IllegalArgumentException("Not a quest")
        val byCoord = parts.associateBy { it.coordinate }
        val earnedParts = block.parts.mapNotNull { c -> byCoord[c]?.takeIf { it.medal != null && it.proof != null } }
        val need = if (block.mode == "any") block.minParts!! else block.parts.size
        fun fail(reason: String) = GradedV2(false, null, earnedParts.size.toDouble(), null, listOf(reason), null, progressDone = earnedParts.size, progressOf = need)
        if (earnedParts.size < need) return fail("parts")

        val counted = if (block.mode == "any") {
            earnedParts.sortedByDescending { medalRankOf(it.medal) }.take(need)
        } else earnedParts

        if (block.mode == "ordered") {
            val times = block.parts.map { parseDayMs(byCoord[it]!!.proof!!.completedAt) }
            if ((1 until times.size).any { times[it] < times[it - 1] }) return fail("order")
        }
        if (block.sameRide && counted.map { it.proof!!.fitSha256Prefix }.toSet().size != 1) return fail("same-ride")

        val medal = if (block.medalRule == "fixed") block.fixedTier!! else {
            counted.minBy { medalRankOf(it.medal) }.medal!!
        }
        val prefixes = counted.map { it.proof!!.fitSha256Prefix }
        val last = counted.maxBy { parseDayMs(it.proof!!.completedAt) }
        val combinedHash = if (block.sameRide) prefixes.first() else sha256Hex(prefixes.sorted().joinToString("\n").encodeToByteArray()).take(12)
        val proof = Proof(
            v = Challenges.PROOF_V2,
            gv = Challenges.GRADER_V2,
            medal = medal,
            fitSha256Prefix = combinedHash,
            completedAt = last.proof!!.completedAt,
            durationS = if (block.sameRide) last.proof.durationS else counted.sumOf { it.proof!!.durationS },
            compliancePct = null,
            cardiacDriftPct = null,
            minWbalPct = null,
            sessions = if (block.sameRide) 1 else counted.size,
            sessionHashes = prefixes.distinct().take(60),
        )
        Challenges.canonicalProof(proof)
        return GradedV2(true, medal, counted.size.toDouble(), null, emptyList(), proof, progressDone = earnedParts.size, progressOf = need)
    }

    /**
     * Totals over many rides, given one by one: only each ride's figures are kept, so the rides themselves need not all
     * be in memory.
     */
    class TotalsV2(
        private val sport: String,
        private val spec: ChallengeSpecV2,
        private val joinedAt: Long? = null,
        private val tssProvider: ((GradeTotalsEntry) -> Double)? = null,
        private val driftProvider: ((GradeTotalsEntry) -> Double?)? = null,
    ) {
        private val block = spec.block as? BlockSpec.Totals ?: throw IllegalArgumentException("Not a totals challenge")

        private class Qual(
            val base: BaseEvalV2,
            val durationS: Int,
            val rideId: String?,
            val distanceM: Int,
            val climbM: Int,
            val workKj: Int,
            val tss: Int,
        )
        private val qualified = ArrayList<Qual>()
        private val seenHashes = HashSet<String>()

        fun add(item: GradeTotalsEntry) {
            val base = evaluateRideBaseV2(item.ride, item.fitBytes, sport, spec, item.athlete, item.summary, joinedAt, driftProvider?.invoke(item))
            if (base.reasons.isNotEmpty()) return
            if (block.minSessionS != null && base.active.size < block.minSessionS) return
            if (!seenHashes.add(base.fitSha256)) return
            val distM = distanceOf(base.active) ?: item.summary?.distanceM?.takeIf(Double::isFinite)?.let { SharePrivacy.jsRound(it).toInt() } ?: 0
            val climbM = despikedClimbOf(base.active) ?: 0
            val workKj = workKjOf(base.active).takeIf { it > 0 } ?: item.summary?.kj?.takeIf(Double::isFinite)?.let { SharePrivacy.jsRound(it).toInt() } ?: 0
            val tss = item.summary?.tss?.takeIf { it.isFinite() && it > 0.0 }?.let { SharePrivacy.jsRound(it).toInt() }
                ?: tssProvider?.invoke(item)?.let { SharePrivacy.jsRound(it).toInt() } ?: 0
            qualified.add(Qual(base.copy(active = emptyList()), base.active.size, item.rideId ?: item.summary?.id, distM, climbM, workKj, tss))
        }

        fun grade(): GradedV2 {
            qualified.sortBy { it.base.endMs }

            fun scoreWindow(slice: List<Qual>): Pair<Int, List<Qual>> {
                if (slice.isEmpty()) return 0 to emptyList()
                if (block.metric == "streak_days") {
                    val (count, days) = longestStreakDays(slice.map { it.base.day })
                    val daySet = days.toSet()
                    return count to slice.filter { it.base.day in daySet }
                }
                var total = 0
                for (s in slice) {
                    total += when (block.metric) {
                        "distance_m" -> s.distanceM
                        "duration_s" -> s.durationS
                        "climb_m" -> s.climbM
                        "work_kj" -> s.workKj
                        "tss" -> s.tss
                        "sessions" -> 1
                        else -> 0
                    }
                }
                return total to slice
            }

            var best = 0 to emptyList<Qual>()
            val w = spec.window
            if (w is DateWindow.Rolling) {
                val spanMs = w.days * DAY_MS
                for (anchor in qualified) {
                    val slice = qualified.filter { it.base.endMs <= anchor.base.endMs && anchor.base.endMs - it.base.endMs < spanMs }
                    val scored = scoreWindow(slice)
                    if (scored.first >= best.first) best = scored
                }
            } else {
                best = scoreWindow(qualified)
            }
            val medal = earnedMedalOf(block.medals, best.first.toDouble(), lowerIsBetter = false)
            val next = nextMedalTargetOf(block.medals, medal)
            if (medal == null || best.second.isEmpty()) {
                return GradedV2(
                    pass = false,
                    medal = null,
                    value = best.first.toDouble(),
                    next = next,
                    reasons = listOf(if (qualified.isEmpty()) "no-qualifying-rides" else "medals"),
                    proof = null,
                    rideIds = best.second.mapNotNull { it.rideId },
                )
            }
            val used = best.second
            val last = used.last()
            val combinedHash = if (used.size == 1) used[0].base.fitSha256.take(12) else {
                sha256Hex(used.map { it.base.fitSha256 }.sorted().joinToString("\n").encodeToByteArray()).take(12)
            }
            val drift = if (used.any { it.base.cardiacDriftPct == null }) null else used.maxOf { it.base.cardiacDriftPct!! }
            val wbal = if (used.any { it.base.minWbal == null }) null else used.minOf { it.base.minWbal!! }
            val avgHr = if (used.any { it.base.avgHr == null }) null else SharePrivacy.jsRound(used.sumOf { it.base.avgHr!! }.toDouble() / used.size).toInt()
            val proof = Proof(
                v = Challenges.PROOF_V2,
                gv = Challenges.GRADER_V2,
                medal = medal,
                fitSha256Prefix = combinedHash,
                completedAt = last.base.completedAt,
                durationS = minOf(60 * 86_400, used.sumOf { it.durationS }),
                compliancePct = null,
                cardiacDriftPct = drift,
                minWbalPct = wbal,
                distanceM = if (block.metric == "distance_m") best.first else null,
                distancePresent = block.metric == "distance_m",
                climbM = if (block.metric == "climb_m") best.first else null,
                climbPresent = block.metric == "climb_m",
                sessions = minOf(365, used.size),
                totalValue = best.first.toDouble(),
                avgHrBpm = if (used[0].base.hasHrLimit) avgHr else null,
                sessionHashes = used.take(60).map { it.base.fitSha256.take(12) },
            )
            Challenges.canonicalProof(proof)
            return GradedV2(true, medal, best.first.toDouble(), next, emptyList(), proof, rideIds = used.mapNotNull { it.rideId })
        }
    }
}
