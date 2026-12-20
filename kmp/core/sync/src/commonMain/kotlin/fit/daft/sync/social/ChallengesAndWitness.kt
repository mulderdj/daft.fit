package fit.daft.sync.social

import fit.daft.protocol.Award
import fit.daft.protocol.Challenge
import fit.daft.protocol.Challenges
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.Proof
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.sync.relay.PublishedShareResult
import fit.daft.sync.relay.SharingController
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs
import kotlin.math.max

/**
 * Validates Studio publish bundles before signing (exact keys, limits, hex32 ids, SHA-256 assets).
 * Ported from `src/daft-backend/studio-bundle.js`.
 */
object StudioBundleValidator {
    const val MAX_DEFINITIONS: Int = 13
    const val MAX_CIRCLES: Int = 8
    const val NOTE_MAX: Int = 1000
    const val ASSETS_MAX_BYTES: Long = 256L * 1024L

    private val REQUIRED_KEYS: Set<String> = setOf("assets", "bundleId", "circles", "definitions", "noteText")

    fun checkStudioBundle(bundle: JsonObject): Result<Unit> {
        if (bundle.keys != REQUIRED_KEYS) {
            return Result.failure(IllegalArgumentException("Bundle keys must be exactly: ${REQUIRED_KEYS.sorted()}"))
        }
        val bundleId = (bundle["bundleId"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: return Result.failure(IllegalArgumentException("Missing bundleId"))
        if (!ProtocolValidation.isHex32(bundleId)) {
            return Result.failure(IllegalArgumentException("bundleId must be 32 lowercase hex chars"))
        }
        val note = (bundle["noteText"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: return Result.failure(IllegalArgumentException("Missing noteText"))
        if (note.length > NOTE_MAX) {
            return Result.failure(IllegalArgumentException("noteText exceeds $NOTE_MAX characters"))
        }
        val circles = bundle["circles"] as? JsonArray
            ?: return Result.failure(IllegalArgumentException("circles must be an array"))
        if (circles.size > MAX_CIRCLES) {
            return Result.failure(IllegalArgumentException("Too many circles (max $MAX_CIRCLES)"))
        }
        val definitions = bundle["definitions"] as? JsonArray
            ?: return Result.failure(IllegalArgumentException("definitions must be an array"))
        if (definitions.size > MAX_DEFINITIONS) {
            return Result.failure(IllegalArgumentException("Too many definitions (max $MAX_DEFINITIONS)"))
        }
        val assets = bundle["assets"] as? JsonObject
            ?: return Result.failure(IllegalArgumentException("assets must be an object"))
        var totalAssetBytes = 0L
        for ((sha, el) in assets) {
            if (!ProtocolValidation.isSha256Hex(sha)) {
                return Result.failure(IllegalArgumentException("Asset key must be 64-char SHA-256 hex"))
            }
            val b64 = (el as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: return Result.failure(IllegalArgumentException("Asset value must be base64 string"))
            val decoded = runCatching { ByteEncoding.base64ToBytes(b64) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid base64 asset"))
            totalAssetBytes += decoded.size
            if (totalAssetBytes > ASSETS_MAX_BYTES) {
                return Result.failure(IllegalArgumentException("Assets exceed $ASSETS_MAX_BYTES bytes"))
            }
            val actualSha = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(decoded))
            if (actualSha != sha) {
                return Result.failure(IllegalArgumentException("Asset SHA-256 mismatch for $sha"))
            }
        }
        return Result.success(Unit)
    }
}

sealed interface WitnessResult {
    data class Ok(val signature: String) : WitnessResult
    data class Refused(val reason: String) : WitnessResult
    // Reasons: "no-claim" | "no-file" | "own-ride" | "unknown-challenge" | "file-unavailable" | "did-not-pass" | "does-not-match"
}

/**
 * Peer witnessing engine: always re-grades the peer's `.fit` bytes locally via
 * [ChallengeGraderAdapters] before signing a witness mark.
 *
 * Ported from `src/daft-backend/witness.js`.
 */
class WitnessEngine(
    private val getPubkey: () -> String,
    private val getSecretKey: () -> ByteArray,
    private val challengeLookup: (String) -> Challenge?,
    private val loadFitAndRide: suspend (sha256: String) -> Pair<ByteArray, GradeRideInput>?,
) {
    suspend fun witness(
        athletePubkey: String,
        coordinate: String?,
        claimedProof: Proof?,
        fitSha256: String?,
        athlete: GradeAthlete = GradeAthlete(),
    ): WitnessResult {
        if (coordinate.isNullOrBlank() || claimedProof == null) {
            return WitnessResult.Refused("no-claim")
        }
        if (fitSha256.isNullOrBlank()) {
            return WitnessResult.Refused("no-file")
        }
        if (athletePubkey.equals(getPubkey(), ignoreCase = true)) {
            return WitnessResult.Refused("own-ride")
        }
        val challenge = challengeLookup(coordinate)
            ?: return WitnessResult.Refused("unknown-challenge")
        val loaded = loadFitAndRide(fitSha256)
            ?: return WitnessResult.Refused("file-unavailable")
        val (fitBytes, ride) = loaded

        val proofJson = Challenges.canonicalProof(claimedProof)
        val specV2 = challenge.spec
        val matches: Boolean = if (specV2 != null) {
            val graded = ChallengeGraderAdapters.gradeRideV2(
                ride = ride,
                fitBytes = fitBytes,
                sport = challenge.rules.sport,
                spec = specV2,
                athlete = athlete,
            )
            if (!graded.pass || graded.proof == null) {
                return WitnessResult.Refused("did-not-pass")
            }
            matchesV1OrV2(claimedProof, graded.proof!!)
        } else {
            val graded = ChallengeGraderAdapters.gradeRideV1(
                ride = ride,
                fitBytes = fitBytes,
                rules = challenge.rules,
                athlete = athlete,
            )
            if (!graded.pass) {
                return WitnessResult.Refused("did-not-pass")
            }
            matchesV1OrV2(claimedProof, graded.proof)
        }

        if (!matches) return WitnessResult.Refused("does-not-match")
        val sk = getSecretKey()
        val sig = try {
            Challenges.signWitness(sk, athletePubkey.lowercase(), coordinate, proofJson)
        } finally {
            sk.fill(0)
        }
        return WitnessResult.Ok(sig)
    }

    private fun matchesV1OrV2(claimed: Proof, regraded: Proof): Boolean {
        if (claimed.fitSha256Prefix != regraded.fitSha256Prefix) return false
        val durTol = max(DURATION_SLACK_S.toDouble(), regraded.durationS * DURATION_SLACK)
        if (abs(claimed.durationS - regraded.durationS) > durTol) return false
        val cComp = claimed.compliancePct
        val rComp = regraded.compliancePct
        if (cComp != null && rComp != null && abs(cComp - rComp) > COMPLIANCE_SLACK) return false
        val cDrift = claimed.cardiacDriftPct
        val rDrift = regraded.cardiacDriftPct
        if (cDrift != null && rDrift != null && abs(cDrift - rDrift) > DRIFT_SLACK) return false
        return true
    }

    companion object {
        const val DURATION_SLACK_S: Int = 60
        const val DURATION_SLACK: Double = 0.02
        const val COMPLIANCE_SLACK: Int = 2
        const val DRIFT_SLACK: Double = 0.5
        const val END_SLACK_S: Long = 120L
    }
}

/**
 * Lightweight coordinator for storing challenges/awards and publishing signed
 * challenge (`kind 30009`), award (`kind 8`), and trophy case (`kind 10008`) events.
 */
class ChallengesManager(
    private val sharing: SharingController,
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
) {
    private val challenges = LinkedHashMap<String, Challenge>()
    private val awards = LinkedHashMap<String, Award>()

    fun putChallenge(challenge: Challenge) {
        challenges[challenge.coordinate] = challenge
    }

    fun getChallenge(coordinate: String): Challenge? = challenges[coordinate]

    fun listChallenges(): List<Challenge> = challenges.values.toList()

    fun putAward(award: Award) {
        awards[award.event.id] = award
    }

    fun listAwards(): List<Award> = awards.values.toList()

    suspend fun publishChallenge(challenge: Challenge): PublishedShareResult {
        val template = Challenges.buildChallengeTemplate(challenge.rules, nowS())
        val res = sharing.publish(template)
        Challenges.parseChallenge(res.event)?.let(::putChallenge)
        return res
    }

    suspend fun publishAward(
        challengeCoordinate: String,
        athletePubkey: String,
        proof: Proof,
        witnesses: List<fit.daft.protocol.Witness> = emptyList(),
    ): PublishedShareResult {
        val template = Challenges.buildAwardTemplate(
            athlete = athletePubkey.lowercase(),
            coordinate = challengeCoordinate,
            proof = proof,
            witnesses = witnesses,
            createdAt = nowS(),
        )
        val res = sharing.publish(template)
        Challenges.parseAward(res.event)?.let(::putAward)
        return res
    }

    suspend fun publishTrophyCase(awardsToShow: List<Award> = listAwards()): PublishedShareResult {
        val template = Challenges.buildTrophyCaseTemplate(awardsToShow, nowS())
        return sharing.publish(template)
    }
}
