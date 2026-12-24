package fit.daft.sync.social

import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenges
import fit.daft.protocol.Proof
import fit.daft.protocol.grading.GradeAthlete
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.Instant
import kotlin.math.abs
import kotlin.math.max

enum class WitnessCheck(val wire: String) {
    OK("ok"),
    NO_CLAIM("no-claim"),
    NO_FILE("no-file"),
    OWN_RIDE("own-ride"),
    UNKNOWN_CHALLENGE("unknown-challenge"),
    FILE_UNAVAILABLE("file-unavailable"),
    DID_NOT_PASS("did-not-pass"),
    DOES_NOT_MATCH("does-not-match"),
}

/**
 * Witnessing a circle partner's award. Only offered when the partner shared the ride in the circle
 * with its encrypted .fit: this device decrypts that file and grades it itself. Nothing is signed
 * without a passing result that matches the claim.
 *
 * The circle copy is the redacted file, so its fingerprint differs from the claim's and the W'bal
 * floor can't be checked. Ported from `src/daft-backend/witness.js`.
 */
class Witnessing(
    private val circles: ShareCirclesManager,
    private val challenges: ChallengesManager,
    private val getPubkey: () -> String,
    private val getSecretKey: () -> ByteArray,
    private val readRide: (id: String, bytes: ByteArray) -> ChallengeRide?,
) {
    private val checked = MutableStateFlow<Map<String, WitnessCheck>>(emptyMap())
    private fun keyOf(post: CircleRide) = "${post.coordinate}:${post.createdAt}"

    /** Grades a circle post's claim on this device. */
    suspend fun check(post: CircleRide): WitnessCheck {
        val claim = post.claim ?: return WitnessCheck.NO_CLAIM
        if (post.author == getPubkey()) return WitnessCheck.OWN_RIDE
        val file = post.file ?: return WitnessCheck.NO_FILE
        val claimed = Challenges.parseProof(claim.proof)
        val challenge = challenges.definition(claim.coordinate)
        if (claimed == null || challenge == null) return WitnessCheck.UNKNOWN_CHALLENGE
        // one post can't show every session of a block
        if (claimed.sessions != null) return WitnessCheck.DOES_NOT_MATCH
        val bytes = try {
            circles.fetchFile(file.sha256, file.key)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return WitnessCheck.FILE_UNAVAILABLE
        }
        val ride = readRide(post.post, bytes)?.let { ChallengeRide(it.rideId, it.ride, bytes, GradeAthlete(ftp = it.ride.ftp ?: 0.0), null, it.workout, it.laps) }
            ?: return WitnessCheck.FILE_UNAVAILABLE
        val spec = challenge.spec
        val (pass, proof) = if (claimed.v == Challenges.PROOF_V2 || spec != null) {
            if (claimed.v != Challenges.PROOF_V2 || spec == null || spec.block is BlockSpec.Totals || spec.block is BlockSpec.Quest) return WitnessCheck.DOES_NOT_MATCH
            val assets = challenges.assetsOf(challenge) ?: return WitnessCheck.UNKNOWN_CHALLENGE
            ChallengeGraderAdapters.gradeV2(ride, challenge.rules.sport, spec, assets = assets).let { it.pass to it.proof }
        } else {
            ChallengeGraderAdapters.gradeV1(ride, challenge.rules).let { it.pass to it.proof }
        }
        val result = when {
            !pass || proof == null -> WitnessCheck.DID_NOT_PASS
            matches(claimed, proof) -> WitnessCheck.OK
            else -> WitnessCheck.DOES_NOT_MATCH
        }
        checked.update { it + (keyOf(post) to result) }
        return result
    }

    /** What an earlier [check] of this post said, or null. */
    fun resultOf(post: CircleRide): WitnessCheck? = checked.value[keyOf(post)]

    /** Checks again, signs the partner's claim and sends it to them inside the circle. */
    suspend fun verify(post: CircleRide) {
        val result = check(post)
        if (result != WitnessCheck.OK) throw ShareException("Can't verify this ride (${result.wire})")
        val claim = post.claim!!
        val sk = getSecretKey()
        val sig = try {
            Challenges.signWitness(sk, post.author, claim.coordinate, claim.proof)
        } finally {
            sk.fill(0)
        }
        circles.sendWitness(post.circle, post.author, claim.coordinate, claim.proof, sig)
    }

    companion object {
        private const val DURATION_SLACK_S = 60.0
        private const val END_SLACK_MS = 120_000L

        private fun near(a: Double?, b: Double?, slack: Double) = a == null || (b != null && abs(a - b) <= slack)
        private fun near(a: Int?, b: Int?, slack: Double) = near(a?.toDouble(), b?.toDouble(), slack)

        private fun close(a: Double?, b: Double?, slack: Double, rel: Double): Boolean =
            (a == null && b == null) || (a != null && b != null && abs(a - b) <= max(slack, abs(a) * rel))

        /** Whether the graded copy matches what the athlete claimed. */
        fun matches(claimed: Proof, found: Proof): Boolean {
            if (claimed.v != found.v || claimed.sessions != null) return false
            val ends = runCatching {
                abs(Instant.parse(claimed.completedAt).toEpochMilliseconds() - Instant.parse(found.completedAt).toEpochMilliseconds())
            }.getOrNull() ?: return false
            return near(claimed.durationS, found.durationS, max(DURATION_SLACK_S, claimed.durationS * 0.02)) &&
                near(claimed.compliancePct, found.compliancePct, 2.0) &&
                near(claimed.cardiacDriftPct, found.cardiacDriftPct, 0.5) &&
                ends <= END_SLACK_MS &&
                near(claimed.distanceM, found.distanceM, max(100.0, (claimed.distanceM ?: 0) * 0.02)) &&
                near(claimed.climbM, found.climbM, max(20.0, (claimed.climbM ?: 0) * 0.1)) &&
                (claimed.v != Challenges.PROOF_V2 || matchesV2(claimed, found))
        }

        private fun matchesV2(claimed: Proof, found: Proof): Boolean =
            claimed.medal == found.medal &&
                close(claimed.segmentTimeS, found.segmentTimeS, 2.0, 0.02) &&
                close(claimed.bestValue, found.bestValue, 1.0, 0.02) &&
                close(claimed.totalValue, found.totalValue, 1.0, 0.02) &&
                close(claimed.completedPct?.toDouble(), found.completedPct?.toDouble(), 2.0, 0.0) &&
                close(claimed.avgHrBpm?.toDouble(), found.avgHrBpm?.toDouble(), 3.0, 0.0)
    }
}
