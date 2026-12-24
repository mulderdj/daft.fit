package fit.daft.feature.settings

import fit.daft.ai.bridge.AiEndpoint
import java.nio.file.Path
import fit.daft.ai.bridge.AiGrants

/**
 * Desktop JVM adapter over `:core:ai`'s [AiGrants] SHA-256 grant store.
 */
class DesktopAiAccessGrantStore(
    private val grants: AiGrants,
    private val dataDir: Path? = null,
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

    override fun connectCommand(token: String): String? = dataDir?.let {
        val dir = it.toAbsolutePath().normalize()
        "claude mcp add daft-fit -e DAFT_MCP_TOKEN=$token -e \"DAFT_DATA_DIR=$dir\" -- node \"${AiEndpoint.mcpFile(dir)}\""
    }
}
