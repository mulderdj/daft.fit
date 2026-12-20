package fit.daft.sync.phonelink

import fit.daft.protocol.Challenge
import fit.daft.protocol.Challenges
import fit.daft.protocol.Proof
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.sync.social.ChallengeGraderAdapters
import fit.daft.sync.social.StudioBundleValidator
import kotlinx.serialization.json.JsonObject

data class SignRequest(
    val id: String,
    val type: String, // "claim" | "block-claim" | "quest-claim" | "studio-publish" | "challenge" | "challenge-withdraw" | "trophy-case" | "witness"
    val rideId: String? = null,
    val coordinate: String? = null,
    val claimedProof: Proof? = null, // UNTRUSTED — always re-graded locally
    val bundle: JsonObject? = null,
    val note: String = "",
)

data class SignConfirmationPreview(
    val requestId: String,
    val type: String,
    val summary: String,
    val regradedProof: Proof? = null,
)

sealed interface SignRequestOutcome {
    data class Signed(val requestId: String, val proof: Proof? = null) : SignRequestOutcome
    data class Declined(val requestId: String) : SignRequestOutcome
    data class Rejected(val requestId: String, val reason: String) : SignRequestOutcome
}

/**
 * Phone-side signing request processor (`src/daft-backend/sign-requests.js`).
 *
 * Security invariants:
 * - For `claim` / `block-claim` / `quest-claim`, **NEVER trusts any pre-graded proof,
 *   medal, or value** in the request. Always loads the ride + `.fit` bytes from the
 *   phone's own local store and re-grades via [ChallengeGraderAdapters].
 * - For `studio-publish`, re-validates via [StudioBundleValidator.checkStudioBundle].
 * - Requires explicit user confirmation (`confirmWithUser`) before signing or
 *   accepting any request; declining drops the request without signing.
 */
class SignRequestProcessor(
    private val loadLocalRide: suspend (rideId: String) -> Pair<ByteArray, GradeRideInput>?,
    private val challengeLookup: (coordinate: String) -> Challenge?,
    private val confirmWithUser: suspend (SignConfirmationPreview) -> Boolean,
    private val signAward: suspend (coordinate: String, proof: Proof) -> Unit = { _, _ -> },
    private val dropRequest: suspend (requestId: String) -> Unit = {},
) {
    suspend fun process(
        request: SignRequest,
        athlete: GradeAthlete = GradeAthlete(),
    ): SignRequestOutcome {
        return when (request.type) {
            "claim", "block-claim", "quest-claim" -> processClaim(request, athlete)
            "studio-publish" -> processStudioPublish(request)
            "challenge", "challenge-withdraw", "trophy-case", "witness" -> {
                val ok = confirmWithUser(
                    SignConfirmationPreview(
                        requestId = request.id,
                        type = request.type,
                        summary = "Confirm ${request.type} request",
                    ),
                )
                dropRequest(request.id)
                if (ok) SignRequestOutcome.Signed(request.id) else SignRequestOutcome.Declined(request.id)
            }
            else -> {
                dropRequest(request.id)
                SignRequestOutcome.Rejected(request.id, "unsupported-type")
            }
        }
    }

    private suspend fun processClaim(
        request: SignRequest,
        athlete: GradeAthlete,
    ): SignRequestOutcome {
        val rideId = request.rideId ?: run {
            dropRequest(request.id)
            return SignRequestOutcome.Rejected(request.id, "missing-ride-id")
        }
        val coordinate = request.coordinate ?: run {
            dropRequest(request.id)
            return SignRequestOutcome.Rejected(request.id, "missing-coordinate")
        }
        val challenge = challengeLookup(coordinate) ?: run {
            dropRequest(request.id)
            return SignRequestOutcome.Rejected(request.id, "unknown-challenge")
        }
        val local = loadLocalRide(rideId) ?: run {
            dropRequest(request.id)
            return SignRequestOutcome.Rejected(request.id, "ride-not-found")
        }
        val (fitBytes, ride) = local

        // Ignore request.claimedProof completely — always re-grade from local phone ride data.
        val specV2 = challenge.spec
        val regradedProof: Proof = if (specV2 != null) {
            val res = ChallengeGraderAdapters.gradeRideV2(
                ride = ride,
                fitBytes = fitBytes,
                sport = challenge.rules.sport,
                spec = specV2,
                athlete = athlete,
            )
            if (!res.pass || res.proof == null) {
                dropRequest(request.id)
                return SignRequestOutcome.Rejected(request.id, "did-not-pass")
            }
            res.proof!!
        } else {
            val res = ChallengeGraderAdapters.gradeRideV1(
                ride = ride,
                fitBytes = fitBytes,
                rules = challenge.rules,
                athlete = athlete,
            )
            if (!res.pass) {
                dropRequest(request.id)
                return SignRequestOutcome.Rejected(request.id, "did-not-pass")
            }
            res.proof
        }

        // Canonicalize re-graded proof for user confirmation preview.
        Challenges.canonicalProof(regradedProof)
        val approved = confirmWithUser(
            SignConfirmationPreview(
                requestId = request.id,
                type = request.type,
                summary = "Sign verified ${request.type} for $coordinate (${regradedProof.medal ?: "pass"})",
                regradedProof = regradedProof,
            ),
        )
        if (!approved) {
            dropRequest(request.id)
            return SignRequestOutcome.Declined(request.id)
        }
        signAward(coordinate, regradedProof)
        dropRequest(request.id)
        return SignRequestOutcome.Signed(request.id, proof = regradedProof)
    }

    private suspend fun processStudioPublish(request: SignRequest): SignRequestOutcome {
        val bundle = request.bundle ?: run {
            dropRequest(request.id)
            return SignRequestOutcome.Rejected(request.id, "missing-bundle")
        }
        val check = StudioBundleValidator.checkStudioBundle(bundle)
        if (check.isFailure) {
            dropRequest(request.id)
            return SignRequestOutcome.Rejected(request.id, check.exceptionOrNull()?.message ?: "invalid-bundle")
        }
        val approved = confirmWithUser(
            SignConfirmationPreview(
                requestId = request.id,
                type = request.type,
                summary = "Publish verified Studio bundle",
            ),
        )
        dropRequest(request.id)
        return if (approved) SignRequestOutcome.Signed(request.id) else SignRequestOutcome.Declined(request.id)
    }
}
