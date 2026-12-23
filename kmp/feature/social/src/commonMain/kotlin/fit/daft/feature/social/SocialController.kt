package fit.daft.feature.social

import fit.daft.protocol.Challenge
import fit.daft.protocol.Circles
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.crypto.Nip19Entity
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.deeplink.DeepLinkRouter
import fit.daft.sync.deeplink.PendingDeepLinkStore
import fit.daft.sync.social.ChallengeGraderAdapters
import fit.daft.sync.social.ReceivedInvite
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.StudioBundleValidator
import fit.daft.sync.social.WitnessEngine
import fit.daft.sync.social.WitnessResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Unidirectional controller for `:feature:social` (Challenges, Challenge Studio, Clubs and
 * preview-only deep links; circles and following are in [CirclesController]).
 *
 * Security & privacy invariants:
 * - Deep links are strictly preview-only until explicit user confirmation; cancel
 *   clears the stash with zero side effects.
 */
class SocialController(
    private val clubsManager: ClubsManager,
    private val pendingDeepLinks: PendingDeepLinkStore = PendingDeepLinkStore(),
    private val getPubkey: () -> String = { "" },
    private val witnessEngine: WitnessEngine? = null,
    private val onDeepLinkPairConfirmed: (suspend (DeepLinkPreview.Pair) -> Unit)? = null,
    /** An invite link the rider said yes to, with the owner's relays: the owner is asked. */
    private val onCircleInvite: (ReceivedInvite, List<String>) -> Unit = { _, _ -> },
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    initialChallenges: List<Challenge> = emptyList(),
) {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    private val _state = MutableStateFlow(SocialUiState(isLoading = true))
    val state: StateFlow<SocialUiState> = _state.asStateFlow()

    private val challengeStore = LinkedHashMap<String, ChallengeItem>()

    init {
        for (ch in initialChallenges) {
            challengeStore[ch.coordinate] = ChallengeItem(
                challenge = ch,
                trustTier = clubsManager.trustOf(ch),
            )
        }
    }

    fun refresh() {
        val pk = getPubkey().lowercase()
        val npub = if (ProtocolValidation.isPubkeyHex(pk)) {
            runCatching { Nip19.npubEncode(pk) }.getOrDefault("")
        } else {
            ""
        }
        val clubs = clubsManager.list()
        val updatedChallenges = challengeStore.values.map { item ->
            item.copy(trustTier = clubsManager.trustOf(item.challenge, item.award))
        }
        updatedChallenges.forEach { challengeStore[it.challenge.coordinate] = it }

        _state.update {
            it.copy(
                isLoading = false,
                errorMessage = null,
                myPubkey = pk,
                myNpub = npub,
                clubs = clubs,
                challenges = updatedChallenges,
            )
        }
    }

    suspend fun handle(intent: SocialIntent) {
        when (intent) {
            SocialIntent.Refresh -> refresh()
            is SocialIntent.SelectTab -> _state.update { it.copy(activeTab = intent.tab) }
            SocialIntent.DismissStatus -> _state.update { it.copy(statusMessage = null, errorMessage = null) }

            is SocialIntent.GradeChallengeLocally -> gradeChallengeLocally(intent)
            is SocialIntent.WitnessPeerEffort -> witnessPeerEffort(intent)
            is SocialIntent.UpdateStudioDraft -> _state.update { it.copy(studioDraft = intent.transform(it.studioDraft)) }
            SocialIntent.ValidateStudioDraft -> validateStudioDraft()

            is SocialIntent.AddClub -> addClub(intent.npubOrHex, intent.name, intent.curated)
            is SocialIntent.RemoveClub -> {
                clubsManager.remove(intent.pubkey)
                _state.update { it.copy(statusMessage = "Club removed") }
                refresh()
            }

            is SocialIntent.StageDeepLink -> stageDeepLink(intent.rawUri)
            SocialIntent.CancelPendingDeepLink -> cancelPendingDeepLink()
            SocialIntent.ConfirmPendingDeepLink -> confirmPendingDeepLink()
        }
    }

    private fun addClub(input: String, name: String, curated: Boolean) {
        val hex = resolvePubkeyHex(input)
        if (hex == null) {
            _state.update { it.copy(errorMessage = "Enter a valid club npub or hex pubkey") }
            return
        }
        clubsManager.add(hex, name, curated = curated)
        _state.update { it.copy(statusMessage = "Club added") }
        refresh()
    }

    private fun gradeChallengeLocally(intent: SocialIntent.GradeChallengeLocally) {
        val item = challengeStore[intent.coordinate] ?: return
        val ch = item.challenge
        val spec = ch.spec
        val (passed, medal, summary) = if (spec != null) {
            val res = ChallengeGraderAdapters.gradeRideV2(
                ride = intent.ride,
                fitBytes = intent.fitBytes,
                sport = ch.rules.sport,
                spec = spec,
                athlete = intent.athlete,
            )
            Triple(
                res.pass,
                res.proof?.medal,
                if (res.pass) "Passed locally (${res.proof?.medal ?: "pass"})" else "Did not meet challenge rules",
            )
        } else {
            val res = ChallengeGraderAdapters.gradeRideV1(
                ride = intent.ride,
                fitBytes = intent.fitBytes,
                rules = ch.rules,
                athlete = intent.athlete,
            )
            Triple(
                res.pass,
                res.proof.medal,
                if (res.pass) "Passed locally (${res.proof.medal ?: "pass"})" else "Did not meet challenge rules",
            )
        }
        val trust = clubsManager.trustOf(ch, item.award)
        challengeStore[ch.coordinate] = item.copy(
            trustTier = trust,
            lastGradePassed = passed,
            lastGradeMedal = medal,
            effortSummary = summary,
        )
        _state.update {
            it.copy(
                challenges = challengeStore.values.toList(),
                statusMessage = summary,
            )
        }
    }

    private suspend fun witnessPeerEffort(intent: SocialIntent.WitnessPeerEffort) {
        val engine = witnessEngine ?: run {
            _state.update { it.copy(errorMessage = "Witness engine unavailable") }
            return
        }
        val outcome = engine.witness(
            athletePubkey = intent.athletePubkey,
            coordinate = intent.coordinate,
            claimedProof = intent.claimedProof,
            fitSha256 = intent.fitSha256,
            athlete = intent.athlete,
        )
        val statusText = when (outcome) {
            is WitnessResult.Ok -> "witnessed"
            is WitnessResult.Refused -> "refused:${outcome.reason}"
        }
        challengeStore[intent.coordinate]?.let { cur ->
            challengeStore[intent.coordinate] = cur.copy(witnessStatus = statusText)
        }
        _state.update {
            it.copy(
                challenges = challengeStore.values.toList(),
                statusMessage = "Witness result: $statusText",
            )
        }
    }

    private fun validateStudioDraft() {
        val d = _state.value.studioDraft
        val title = d.title.trim()
        val noteText = d.noteText.trim()
        val target = d.targetValue.toDoubleOrNull()
        val dur = d.durationSec.toIntOrNull()
        if (title.isEmpty()) {
            _state.update {
                it.copy(studioDraft = d.copy(bundleValid = false, bundleValidationError = "Give the challenge a title.", previewJson = null))
            }
            return
        }
        if (target == null || target <= 0.0 || dur == null || dur < 60) {
            _state.update {
                it.copy(studioDraft = d.copy(bundleValid = false, bundleValidationError = "Target must be > 0 and duration >= 60 s.", previewJson = null))
            }
            return
        }
        val bundleId = Circles.newEpochId().take(32).lowercase().padEnd(32, '0')
        val bundle: JsonObject = buildJsonObject {
            put("assets", JsonObject(emptyMap()))
            put("bundleId", bundleId)
            put("circles", JsonArray(emptyList()))
            put(
                "definitions",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("title", title)
                            put("sport", d.sport)
                            put("metric", d.metric)
                            put("target", target)
                            put("durationS", dur)
                        },
                    )
                },
            )
            put("noteText", noteText)
        }
        val check = StudioBundleValidator.checkStudioBundle(bundle)
        if (check.isSuccess) {
            val encoded = json.encodeToString(JsonObject.serializer(), bundle)
            _state.update {
                it.copy(
                    studioDraft = d.copy(bundleValid = true, bundleValidationError = null, previewJson = encoded),
                    statusMessage = "Studio bundle valid",
                )
            }
        } else {
            _state.update {
                it.copy(
                    studioDraft = d.copy(
                        bundleValid = false,
                        bundleValidationError = check.exceptionOrNull()?.message ?: "Invalid bundle",
                        previewJson = null,
                    ),
                )
            }
        }
    }

    private fun stageDeepLink(rawUri: String) {
        val preview = DeepLinkRouter.parse(rawUri, nowS())
        pendingDeepLinks.stash(preview)
        // Strictly preview-only: zero mutations to circles, clubs, challenges, or pairing.
        _state.update { it.copy(pendingDeepLink = preview) }
    }

    private fun cancelPendingDeepLink() {
        val cur = _state.value.pendingDeepLink
        when (cur) {
            is DeepLinkPreview.Pair -> pendingDeepLinks.take(DeepLinkKind.PAIR)
            is DeepLinkPreview.Circle -> pendingDeepLinks.take(DeepLinkKind.CIRCLE)
            is DeepLinkPreview.ChallengePreview,
            is DeepLinkPreview.ChallengePointerPreview,
            is DeepLinkPreview.Club,
            -> pendingDeepLinks.take(DeepLinkKind.CHALLENGE)
            else -> {}
        }
        _state.update { it.copy(pendingDeepLink = null) }
    }

    private suspend fun confirmPendingDeepLink() {
        val preview = _state.value.pendingDeepLink ?: return
        cancelPendingDeepLink()
        when (preview) {
            is DeepLinkPreview.Circle -> {
                val inv = preview.invite
                onCircleInvite(ReceivedInvite(inv.circle, inv.owner, inv.name, inv.code, inv.mutual), inv.relays)
            }
            is DeepLinkPreview.Club -> {
                clubsManager.add(preview.club.issuer, preview.club.card.name, curated = true)
                _state.update { it.copy(statusMessage = "Added club \"${preview.club.card.name}\"") }
                refresh()
            }
            is DeepLinkPreview.ChallengePreview -> {
                val ch = preview.challenge
                challengeStore[ch.coordinate] = ChallengeItem(
                    challenge = ch,
                    trustTier = clubsManager.trustOf(ch),
                )
                _state.update { it.copy(statusMessage = "Added challenge \"${ch.rules.title}\"") }
                refresh()
            }
            is DeepLinkPreview.ChallengePointerPreview -> {
                _state.update { it.copy(statusMessage = "Confirmed challenge link \"${preview.pointer.title}\"") }
            }
            is DeepLinkPreview.Pair -> {
                onDeepLinkPairConfirmed?.invoke(preview)
                _state.update { it.copy(statusMessage = "Pairing confirmed for ${preview.phoneShortId}") }
            }
            is DeepLinkPreview.Invalid -> {
                _state.update { it.copy(errorMessage = preview.message) }
            }
        }
    }

    companion object {
        fun resolvePubkeyHex(input: String): String? {
            val clean = input.trim()
            if (clean.isEmpty()) return null
            val lower = clean.lowercase()
            if (ProtocolValidation.isPubkeyHex(lower)) return lower
            if (lower.startsWith("npub1")) {
                return runCatching {
                    val decoded = Nip19.decode(clean)
                    if (decoded is Nip19Entity.NPub && ProtocolValidation.isPubkeyHex(decoded.pubkeyHex)) {
                        decoded.pubkeyHex.lowercase()
                    } else {
                        null
                    }
                }.getOrNull()
            }
            return null
        }
    }
}
