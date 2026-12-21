package fit.daft.feature.social

import fit.daft.protocol.Challenge
import fit.daft.protocol.Circles
import fit.daft.protocol.Proof
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.crypto.Nip19Entity
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.deeplink.DeepLinkRouter
import fit.daft.sync.deeplink.PendingDeepLinkStore
import fit.daft.sync.social.ChallengeGraderAdapters
import fit.daft.sync.social.CircleRecord
import fit.daft.sync.social.ClubsManager
import fit.daft.sync.social.FollowsManager
import fit.daft.sync.social.ShareCirclesManager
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Unidirectional controller for `:feature:social` (You page: Circles, Following,
 * Challenges, Challenge Studio, Clubs, Live Now, and preview-only deep links).
 *
 * Security & privacy invariants:
 * - Every outbound circle ride post is redacted via [SharePrivacy.redactForShare]
 *   for both preview and publish (`ShareCirclesManager.shareRideToCircle`).
 * - Deep links are strictly preview-only until explicit user confirmation; cancel
 *   clears the stash with zero side effects.
 * - Own live beacon defaults OFF (`ownBeaconActive = false`).
 */
class SocialController(
    private val circlesManager: ShareCirclesManager,
    private val followsManager: FollowsManager,
    private val clubsManager: ClubsManager,
    private val pendingDeepLinks: PendingDeepLinkStore = PendingDeepLinkStore(),
    private val getShareSettings: () -> ShareSettings = { SharePrivacy.defaultShareSettings() },
    private val getPubkey: () -> String = { "" },
    private val witnessEngine: WitnessEngine? = null,
    private val peerRelayLookup: (String) -> List<String> = { emptyList() },
    private val onDeepLinkPairConfirmed: (suspend (DeepLinkPreview.Pair) -> Unit)? = null,
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
    initialChallenges: List<Challenge> = emptyList(),
    initialLiveRiders: List<LiveRiderItem> = emptyList(),
) {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    private val _state = MutableStateFlow(SocialUiState(isLoading = true))
    val state: StateFlow<SocialUiState> = _state.asStateFlow()

    private var pendingShareDraft: Triple<String, RideToShare, List<SampleToShare>>? = null
    private var pendingShareNote: String = ""
    private val challengeStore = LinkedHashMap<String, ChallengeItem>()
    private val localPosts = ArrayList<CirclePostItem>()
    private val liveRiderStore = initialLiveRiders.toMutableList()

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
        val circles = circlesManager.list()
        val selectedCircle = _state.value.selectedCircleId?.takeIf { id -> circles.any { it.id == id } }
            ?: circles.firstOrNull()?.id

        val follows = followsManager.getList().follows.map { f ->
            val relays = peerRelayLookup(f.pubkey)
            FollowItem(
                pubkey = f.pubkey,
                npub = runCatching { Nip19.npubEncode(f.pubkey) }.getOrDefault(f.pubkey),
                label = f.label,
                addedAt = f.addedAt,
                relayCount = relays.size,
                relays = relays,
            )
        }

        val clubs = clubsManager.list()
        val updatedChallenges = challengeStore.values.map { item ->
            item.copy(trustTier = clubsManager.trustOf(item.challenge, item.award))
        }
        updatedChallenges.forEach { challengeStore[it.challenge.coordinate] = it }

        val postsForCircle = if (selectedCircle != null) {
            localPosts.filter { it.circleId == selectedCircle }
        } else {
            localPosts.toList()
        }

        _state.update {
            it.copy(
                isLoading = false,
                errorMessage = null,
                myPubkey = pk,
                myNpub = npub,
                circles = circles,
                selectedCircleId = selectedCircle,
                circlePosts = postsForCircle,
                follows = follows,
                clubs = clubs,
                challenges = updatedChallenges,
                liveRiders = liveRiderStore.toList(),
                selectedLiveBeaconId = it.selectedLiveBeaconId ?: liveRiderStore.firstOrNull()?.beaconId,
            )
        }
    }

    suspend fun handle(intent: SocialIntent) {
        when (intent) {
            SocialIntent.Refresh -> refresh()
            is SocialIntent.SelectTab -> _state.update { it.copy(activeTab = intent.tab) }
            SocialIntent.DismissStatus -> _state.update { it.copy(statusMessage = null, errorMessage = null) }

            is SocialIntent.SelectCircle -> {
                _state.update {
                    it.copy(
                        selectedCircleId = intent.circleId,
                        circlePosts = localPosts.filter { p -> p.circleId == intent.circleId },
                    )
                }
            }
            is SocialIntent.CreateCircle -> {
                val rec = circlesManager.createCircle(intent.name)
                _state.update { it.copy(selectedCircleId = rec.id, statusMessage = "Circle \"${rec.name}\" created") }
                refresh()
            }
            is SocialIntent.OpenInvite -> {
                val url = runCatching { circlesManager.createInviteUrl(intent.circleId) }.getOrNull()
                if (url != null) {
                    _state.update { it.copy(activeInviteUrl = url) }
                } else {
                    _state.update { it.copy(errorMessage = "Could not build invite link") }
                }
            }
            SocialIntent.CloseInvite -> _state.update { it.copy(activeInviteUrl = null) }
            is SocialIntent.PrepareCircleSharePreview -> prepareCircleSharePreview(intent)
            SocialIntent.ConfirmPublishCircleShare -> confirmPublishCircleShare()
            SocialIntent.CancelCircleShare -> {
                pendingShareDraft = null
                pendingShareNote = ""
                _state.update { it.copy(sharePreview = null) }
            }
            is SocialIntent.PostCircleComment -> postComment(intent)

            is SocialIntent.FollowPeer -> followPeer(intent.npubOrHex, intent.label)
            is SocialIntent.UnfollowPeer -> {
                followsManager.unfollow(intent.pubkey)
                _state.update { it.copy(statusMessage = "Unfollowed peer") }
                refresh()
            }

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

    private fun prepareCircleSharePreview(intent: SocialIntent.PrepareCircleSharePreview) {
        val settings = getShareSettings()
        val redacted = SharePrivacy.redactForShare(
            ride = intent.ride,
            samples = intent.samples,
            audience = "circle",
            settings = settings,
        )
        if (redacted == null) {
            _state.update { it.copy(errorMessage = "Ride cannot be shared under current privacy settings") }
            return
        }
        val inputHadGps = intent.samples.any { it.lat != null && it.lon != null }
        val outputHasGps = redacted.samples.any { it.containsKey("lat") || it.containsKey("lon") } || redacted.hasRoute
        val gpsStripped = inputHadGps && !outputHasGps
        pendingShareDraft = Triple(intent.circleId, intent.ride, intent.samples)
        pendingShareNote = intent.note
        _state.update {
            it.copy(
                sharePreview = CircleSharePreview(
                    rideId = intent.ride.name ?: "ride",
                    circleId = intent.circleId,
                    redacted = redacted,
                    gpsStripped = gpsStripped,
                    zonesApplied = settings.zones.size,
                    note = intent.note,
                ),
            )
        }
    }

    private suspend fun confirmPublishCircleShare() {
        val draft = pendingShareDraft ?: return
        val (circleId, ride, samples) = draft
        val note = pendingShareNote
        val settings = getShareSettings()
        val postId = Circles.newEpochId()
        val outcome = circlesManager.shareRideToCircle(
            circleId = circleId,
            postId = postId,
            ride = ride,
            samples = samples,
            settings = settings,
            note = note,
        )
        pendingShareDraft = null
        pendingShareNote = ""
        if (outcome == null) {
            _state.update { it.copy(sharePreview = null, errorMessage = "Circle post could not be published") }
            return
        }
        val summary = outcome.redacted.summary
        val postItem = CirclePostItem(
            postId = outcome.postId,
            circleId = circleId,
            authorPubkey = getPubkey().lowercase(),
            title = summary.name.ifBlank { ride.name ?: "Shared Ride" },
            sport = summary.sport,
            durationSec = summary.durationS.toInt(),
            distanceM = summary.distanceM?.toDouble(),
            hasRoute = outcome.redacted.hasRoute,
            note = note,
            createdAt = nowS(),
        )
        localPosts.add(0, postItem)
        _state.update {
            it.copy(
                sharePreview = null,
                circlePosts = localPosts.filter { p -> p.circleId == (it.selectedCircleId ?: circleId) },
                statusMessage = if (outcome.published.waiting) "Queued redacted post in outbox" else "Published redacted circle post",
            )
        }
    }

    private suspend fun postComment(intent: SocialIntent.PostCircleComment) {
        val clean = intent.text.trim()
        if (clean.isEmpty()) return
        val res = circlesManager.postComment(intent.circleId, intent.postId, intent.author, clean)
        if (res != null) {
            val idx = localPosts.indexOfFirst { it.postId == intent.postId }
            if (idx >= 0) {
                val p = localPosts[idx]
                localPosts[idx] = p.copy(
                    comments = p.comments + CircleCommentItem(
                        id = res.event.id,
                        authorPubkey = getPubkey().lowercase(),
                        authorLabel = "You",
                        text = clean,
                        createdAt = nowS(),
                    ),
                )
            }
            _state.update {
                it.copy(
                    circlePosts = localPosts.filter { p -> p.circleId == it.selectedCircleId },
                    statusMessage = "Comment posted",
                )
            }
        }
    }

    private suspend fun followPeer(input: String, label: String) {
        val hex = resolvePubkeyHex(input)
        if (hex == null) {
            _state.update { it.copy(errorMessage = "Enter a valid npub or 64-character hex pubkey") }
            return
        }
        followsManager.follow(hex, label)
        _state.update { it.copy(statusMessage = "Following ${label.ifBlank { hex.take(12) }}") }
        refresh()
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
                val rec = CircleRecord(
                    id = inv.circle,
                    name = inv.name,
                    owner = inv.owner.lowercase(),
                    epoch = Circles.newEpochId(),
                    epochKeyB64 = Circles.newEpochKey(),
                    members = listOf(inv.owner.lowercase(), getPubkey().lowercase()).filter { it.isNotBlank() }.distinct(),
                    admins = listOf(inv.owner.lowercase()),
                )
                circlesManager.registerCircle(rec)
                _state.update { it.copy(selectedCircleId = rec.id, statusMessage = "Joined circle \"${rec.name}\"") }
                refresh()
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
