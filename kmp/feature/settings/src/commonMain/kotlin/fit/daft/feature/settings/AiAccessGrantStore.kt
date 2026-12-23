package fit.daft.feature.settings

/**
 * Multiplatform abstraction over Desktop's local AI socket grant store (`AiGrants`).
 * On Android (or when no local Unix socket bridge is attached), [AiAccessGrantStore] is absent
 * and the UI shows a concise desktop-only availability notice.
 */
data class AiAccessGrant(
    val id: String,
    val name: String,
    val scopes: List<String>,
    val createdAt: Long,
    val lastUsedAt: Long? = null,
    val prefix: String = "dft_",
)

data class CreatedAiAccessGrant(
    val grant: AiAccessGrant,
    val oneTimeToken: String,
)

interface AiAccessGrantStore {
    val isAvailable: Boolean
    fun list(rider: String): List<AiAccessGrant>
    fun create(name: String, scopes: List<String>, rider: String): CreatedAiAccessGrant
    fun revoke(id: String, rider: String): Boolean
    /** The command that gives Claude Code this access, with the paths of this computer. */
    fun connectCommand(token: String): String? = null
}
