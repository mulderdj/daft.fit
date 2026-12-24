package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding

/**
 * Validated Nostr relay and Blossom server endpoint rules.
 * Ported from `src/daft-protocol/share-endpoints.ts`.
 */
data class ShareEndpoints(
    val relays: List<String> = emptyList(),
    val blossom: List<String> = emptyList(),
    val onlyMyHosts: Boolean = true,
    val peerRelays: Boolean = true,
)

data class EndpointProblem(
    val url: String,
    val reason: String, // "invalid" | "scheme" | "credentials" | "too-many"
)

data class NormalizedEndpoints(
    val endpoints: ShareEndpoints,
    val problems: List<EndpointProblem>,
)

object ShareEndpointRules {
    const val WORKOUT_RECORD_KIND = 1301
    const val CIRCLE_POST_KIND = 30078
    const val CIRCLE_POST_D_PREFIX = "daft.fit:circle:"

    const val SHARE_MAX_RELAYS = 8
    const val SHARE_MAX_BLOSSOM = 4
    private const val MAX_URL_LENGTH = 512

    val SUGGESTED_RELAYS: List<String> = listOf(
        "wss://relay.damus.io",
        "wss://nos.lol",
        "wss://relay.primal.net",
    )

    /** File servers that take encrypted files (`application/octet-stream`) for free. */
    val SUGGESTED_BLOSSOM: List<String> = listOf(
        "https://blossom.yakihonne.com",
        "https://blossom.ditto.pub",
    )

    /** Suggested before: Primal refuses encrypted files (415), Satellite wants prepaid storage (401). */
    private val RETIRED_BLOSSOM: List<String> = listOf(
        "https://blossom.primal.net",
        "https://cdn.satellite.earth",
    )

    /**
     * Swaps the pair suggested before for [SUGGESTED_BLOSSOM]. Only when both are there, which is how
     * the app added them; a rider who chose just one of them keeps it.
     */
    fun replaceRetiredBlossom(blossom: List<String>): List<String> =
        if (blossom.containsAll(RETIRED_BLOSSOM)) (SUGGESTED_BLOSSOM + (blossom - RETIRED_BLOSSOM.toSet())).distinct() else blossom

    fun emptyShareEndpoints(): ShareEndpoints = ShareEndpoints()

    fun isOwnNetworkHost(hostname: String): Boolean {
        val h = hostname.lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h == "::1" || h.startsWith("127.")) return true
        if (h.endsWith(".local") || h.endsWith(".ts.net")) return true
        return PairingV2.isPrivateIPv4(h)
    }

    internal fun checkUrl(raw: String, secureScheme: String, plainScheme: String): Result<String> {
        val text = raw.trim()
        if (text.isEmpty() || text.length > MAX_URL_LENGTH) return Result.failure(IllegalArgumentException("invalid"))
        val u = ByteEncoding.parseUrl(text) ?: return Result.failure(IllegalArgumentException("invalid"))
        if (u.username.isNotEmpty() || u.password.isNotEmpty()) return Result.failure(IllegalArgumentException("credentials"))
        if (u.scheme != secureScheme && !(u.scheme == plainScheme && isOwnNetworkHost(u.hostname))) {
            return Result.failure(IllegalArgumentException("scheme"))
        }
        if (u.query.isNotEmpty() || u.fragment.isNotEmpty()) return Result.failure(IllegalArgumentException("invalid"))
        val path = u.path.trimEnd('/')
        return Result.success("${u.scheme}://${u.host}$path")
    }

    private fun shown(raw: String): String {
        val trimmed = raw.trim()
        val u = ByteEncoding.parseUrl(trimmed)
        return if (u != null) {
            "${u.scheme}://${u.host}${u.path.trimEnd('/')}".take(80)
        } else {
            trimmed.replace(Regex("""[^\s/@]*@"""), "").take(40)
        }
    }

    private fun cleanList(
        values: List<String>?,
        secureScheme: String,
        plainScheme: String,
        max: Int,
        problems: MutableList<EndpointProblem>,
    ): List<String> {
        val out = ArrayList<String>()
        for (raw in values ?: emptyList()) {
            if (raw.isBlank()) continue
            val checked = checkUrl(raw, secureScheme, plainScheme)
            if (checked.isFailure) {
                problems.add(EndpointProblem(shown(raw), checked.exceptionOrNull()?.message ?: "invalid"))
                continue
            }
            val url = checked.getOrThrow()
            if (url in out) continue
            if (out.size >= max) {
                problems.add(EndpointProblem(url, "too-many"))
                continue
            }
            out.add(url)
        }
        return out
    }

    fun normalizeShareEndpoints(
        relays: List<String>? = null,
        blossom: List<String>? = null,
        onlyMyHosts: Boolean = true,
        peerRelays: Boolean = true,
    ): NormalizedEndpoints {
        val problems = ArrayList<EndpointProblem>()
        val cleanRelays = cleanList(relays, "wss", "ws", SHARE_MAX_RELAYS, problems)
        val cleanBlossom = cleanList(blossom, "https", "http", SHARE_MAX_BLOSSOM, problems)
        return NormalizedEndpoints(
            endpoints = ShareEndpoints(cleanRelays, cleanBlossom, onlyMyHosts, peerRelays),
            problems = problems,
        )
    }

    fun canContact(url: String, endpoints: ShareEndpoints): Boolean {
        val u = ByteEncoding.parseUrl(url) ?: return false
        if (u.username.isNotEmpty() || u.password.isNotEmpty()) return false
        if (u.scheme !in setOf("wss", "ws", "https", "http")) return false
        val origin = "${u.scheme}://${u.host.lowercase()}"
        val mine = (endpoints.relays + endpoints.blossom).any { e ->
            val eu = ByteEncoding.parseUrl(e) ?: return@any false
            "${eu.scheme}://${eu.host.lowercase()}" == origin
        }
        if (mine) return true
        if (endpoints.onlyMyHosts) return false
        val isWs = u.scheme.startsWith("ws")
        return checkUrl(url, if (isWs) "wss" else "https", if (isWs) "ws" else "http").isSuccess
    }

    fun hostOf(url: String): String {
        val u = ByteEncoding.parseUrl(url) ?: return "(invalid url)"
        return "${u.scheme}://${u.host}"
    }
}
