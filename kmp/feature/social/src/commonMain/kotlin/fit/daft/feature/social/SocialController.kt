package fit.daft.feature.social

import fit.daft.protocol.crypto.Nip19
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import fit.daft.sync.deeplink.DeepLinkRouter
import fit.daft.sync.deeplink.PendingDeepLinkStore
import fit.daft.sync.social.ReceivedInvite
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SocialUiState(
    val myPubkey: String = "",
    val myNpub: String = "",
    val pendingDeepLink: DeepLinkPreview? = null,
)

sealed interface SocialIntent {
    data class StageDeepLink(val rawUri: String) : SocialIntent
    data object CancelPendingDeepLink : SocialIntent
    data object ConfirmPendingDeepLink : SocialIntent
}

/**
 * The rider's public id, and `daftfit://` links that open the app. A link only shows what it holds:
 * nothing is joined or paired until the rider says so, and cancelling leaves no trace.
 */
class SocialController(
    private val pendingDeepLinks: PendingDeepLinkStore = PendingDeepLinkStore(),
    private val getPubkey: () -> String = { "" },
    private val onDeepLinkPairConfirmed: (suspend (DeepLinkPreview.Pair) -> Unit)? = null,
    /** An invite link the rider said yes to, with the owner's relays: the owner is asked. */
    private val onCircleInvite: (ReceivedInvite, List<String>) -> Unit = { _, _ -> },
    /** A challenge or organiser link: You > Challenges shows it, with its own Join. */
    private val onChallengeLink: (String) -> Unit = {},
    private val nowS: () -> Long = { CryptoPrimitives.currentEpochSeconds() },
) {
    private val _state = MutableStateFlow(SocialUiState())
    val state: StateFlow<SocialUiState> = _state.asStateFlow()

    fun refresh() {
        val pk = getPubkey().lowercase()
        val npub = if (ProtocolValidation.isPubkeyHex(pk)) runCatching { Nip19.npubEncode(pk) }.getOrDefault("") else ""
        _state.update { it.copy(myPubkey = pk, myNpub = npub) }
    }

    suspend fun handle(intent: SocialIntent) {
        when (intent) {
            is SocialIntent.StageDeepLink -> stage(intent.rawUri)
            SocialIntent.CancelPendingDeepLink -> cancel()
            SocialIntent.ConfirmPendingDeepLink -> confirm()
        }
    }

    private fun stage(rawUri: String) {
        when (val preview = DeepLinkRouter.parse(rawUri, nowS())) {
            is DeepLinkPreview.ChallengePreview -> onChallengeLink(preview.uri)
            is DeepLinkPreview.ChallengePointerPreview -> onChallengeLink(preview.uri)
            is DeepLinkPreview.Club -> onChallengeLink(preview.uri)
            else -> {
                pendingDeepLinks.stash(preview)
                _state.update { it.copy(pendingDeepLink = preview) }
            }
        }
    }

    private fun cancel() {
        when (_state.value.pendingDeepLink) {
            is DeepLinkPreview.Pair -> pendingDeepLinks.take(DeepLinkKind.PAIR)
            is DeepLinkPreview.Circle -> pendingDeepLinks.take(DeepLinkKind.CIRCLE)
            else -> Unit
        }
        _state.update { it.copy(pendingDeepLink = null) }
    }

    private suspend fun confirm() {
        val preview = _state.value.pendingDeepLink ?: return
        cancel()
        when (preview) {
            is DeepLinkPreview.Circle -> {
                val inv = preview.invite
                onCircleInvite(ReceivedInvite(inv.circle, inv.owner, inv.name, inv.code, inv.mutual), inv.relays)
            }
            is DeepLinkPreview.Pair -> onDeepLinkPairConfirmed?.invoke(preview)
            else -> Unit
        }
    }
}
