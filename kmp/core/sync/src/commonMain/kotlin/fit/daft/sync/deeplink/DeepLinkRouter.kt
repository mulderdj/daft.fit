package fit.daft.sync.deeplink

import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengePointer
import fit.daft.protocol.Challenges
import fit.daft.protocol.CircleInvite
import fit.daft.protocol.Circles
import fit.daft.protocol.ClubCard
import fit.daft.protocol.PairingException
import fit.daft.protocol.PairingV2
import fit.daft.protocol.crypto.CryptoPrimitives

enum class DeepLinkKind {
    PAIR,
    CIRCLE,
    CHALLENGE,
}

sealed interface DeepLinkPreview {
    data class Pair(
        val uri: String,
        val hosts: List<String>,
        val port: Int,
        val expiresAt: Long,
        val secondsLeft: Long,
        val phoneShortId: String,
        val access: String = "read",
    ) : DeepLinkPreview

    data class Circle(
        val uri: String,
        val invite: CircleInvite,
    ) : DeepLinkPreview

    data class ChallengePreview(
        val uri: String,
        val challenge: Challenge,
    ) : DeepLinkPreview

    data class ChallengePointerPreview(
        val uri: String,
        val pointer: ChallengePointer,
    ) : DeepLinkPreview

    data class Club(
        val uri: String,
        val club: ClubCard,
    ) : DeepLinkPreview

    data class Invalid(
        val code: String,
        val message: String,
    ) : DeepLinkPreview
}

/**
 * Pure, side-effect-free `daftfit://` deep-link router returning typed confirmation
 * previews (`pair`, `circle`, `challenge`, `cp`, `club`). Never auto-pairs or auto-joins.
 *
 * Ported from `src/daft-backend/deep-links.js` and `src/daft-backend/phone-link.js`.
 */
object DeepLinkRouter {
    const val MAX_DEEP_LINK: Int = 8192

    private val HOST_TO_KIND: Map<String, DeepLinkKind> = mapOf(
        "pair" to DeepLinkKind.PAIR,
        "circle" to DeepLinkKind.CIRCLE,
        "challenge" to DeepLinkKind.CHALLENGE,
        "cp" to DeepLinkKind.CHALLENGE,
        "club" to DeepLinkKind.CHALLENGE,
    )

    private val WHITESPACE_OR_CTRL = Regex("[\\s\\u0000-\\u001F\\u007F]")

    /** Normalizes a raw `daftfit://` URI or returns `null` if invalid. */
    fun normalize(raw: String?): Pair<DeepLinkKind, String>? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_DEEP_LINK) return null
        if (WHITESPACE_OR_CTRL.containsMatchIn(trimmed)) return null
        if (!trimmed.startsWith("daftfit://", ignoreCase = true)) return null
        val afterScheme = trimmed.substring("daftfit://".length)
        val qIdx = afterScheme.indexOf('?')
        if (qIdx <= 0 || qIdx == afterScheme.lastIndex) return null
        val host = afterScheme.substring(0, qIdx).lowercase()
        val kind = HOST_TO_KIND[host] ?: return null
        val rest = afterScheme.substring(qIdx)
        return kind to "daftfit://$host$rest"
    }

    private fun shortId(bytes: ByteArray): String =
        bytes.take(8).joinToString("") { b ->
            val v = b.toInt() and 0xFF
            v.toString(16).padStart(2, '0').uppercase()
        }.chunked(4).joinToString(" ")

    fun parse(raw: String?, nowS: Long = CryptoPrimitives.currentEpochSeconds()): DeepLinkPreview {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return DeepLinkPreview.Invalid("empty", "Nothing pasted")
        }
        if (trimmed.length > MAX_DEEP_LINK) {
            return DeepLinkPreview.Invalid("too-long", "Deep link exceeds $MAX_DEEP_LINK characters")
        }
        val (_, normalized) = normalize(trimmed)
            ?: return DeepLinkPreview.Invalid("bad-link", "Not a recognized daftfit:// link")
        val host = normalized.removePrefix("daftfit://").substringBefore('?')

        return when (host) {
            "pair" -> {
                if (PairingV2.pairingLinkVersion(normalized) == 1) {
                    return DeepLinkPreview.Invalid("unsupported-version", "Older pairing link is no longer supported")
                }
                try {
                    val link = PairingV2.parsePairingLinkV2(normalized, nowS)
                    DeepLinkPreview.Pair(
                        uri = normalized,
                        hosts = link.hosts,
                        port = link.port,
                        expiresAt = link.expiresAt,
                        secondsLeft = link.expiresAt - nowS,
                        phoneShortId = shortId(link.fingerprint),
                    )
                } catch (e: PairingException) {
                    DeepLinkPreview.Invalid(e.code.wire, e.message ?: "Invalid pairing link")
                }
            }

            "circle" -> {
                val invite = Circles.parseCircleInviteUrl(normalized)
                    ?: return DeepLinkPreview.Invalid("bad-circle", "Invalid circle invite link")
                DeepLinkPreview.Circle(uri = normalized, invite = invite)
            }

            "challenge", "cp", "club" -> {
                when (val inv = Challenges.readInviteLink(normalized)) {
                    is fit.daft.protocol.Invite.ChallengeInvite ->
                        DeepLinkPreview.ChallengePreview(normalized, inv.challenge)
                    is fit.daft.protocol.Invite.PointerInvite ->
                        DeepLinkPreview.ChallengePointerPreview(normalized, inv.pointer)
                    is fit.daft.protocol.Invite.ClubInvite ->
                        DeepLinkPreview.Club(normalized, inv.club)
                    null -> DeepLinkPreview.Invalid("bad-challenge", "Invalid challenge or club invite link")
                }
            }

            else -> DeepLinkPreview.Invalid("bad-link", "Unsupported link host: $host")
        }
    }
}

/** In-memory stash holding at most one pending confirmation preview per kind. */
class PendingDeepLinkStore {
    private val pending = LinkedHashMap<DeepLinkKind, DeepLinkPreview>()

    fun stash(preview: DeepLinkPreview) {
        val kind = when (preview) {
            is DeepLinkPreview.Pair -> DeepLinkKind.PAIR
            is DeepLinkPreview.Circle -> DeepLinkKind.CIRCLE
            is DeepLinkPreview.ChallengePreview,
            is DeepLinkPreview.ChallengePointerPreview,
            is DeepLinkPreview.Club,
            -> DeepLinkKind.CHALLENGE
            is DeepLinkPreview.Invalid -> return
        }
        pending[kind] = preview
    }

    fun peek(kind: DeepLinkKind): DeepLinkPreview? = pending[kind]

    fun take(kind: DeepLinkKind): DeepLinkPreview? = pending.remove(kind)

    fun clear() = pending.clear()
}
