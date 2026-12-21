package fit.daft.feature.settings

import fit.daft.ai.bridge.AiGrants

/**
 * Desktop JVM adapter over `:core:ai`'s Unix-socket [AiGrants] SHA-256 grant store.
 */
class DesktopAiAccessGrantStore(
    private val grants: AiGrants,
) : AiAccessGrantStore {
    override val isAvailable: Boolean = true

    override fun list(rider: String): List<AiAccessGrant> =
        grants.list(rider).map { g ->
            AiAccessGrant(
                id = g.id,
                name = g.name,
                scopes = g.scopes,
                createdAt = g.createdAt,
                lastUsedAt = g.lastUsedAt,
                prefix = "dft_",
            )
        }

    override fun create(name: String, scopes: List<String>, rider: String): CreatedAiAccessGrant {
        val created = grants.create(name = name, scopes = scopes, rider = rider)
        val g = created.grant
        return CreatedAiAccessGrant(
            grant = AiAccessGrant(
                id = g.id,
                name = g.name,
                scopes = g.scopes,
                createdAt = g.createdAt,
                lastUsedAt = g.lastUsedAt,
                prefix = "dft_",
            ),
            oneTimeToken = created.token,
        )
    }

    override fun revoke(id: String, rider: String): Boolean = grants.revoke(id, rider)
}
