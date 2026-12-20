package fit.daft.sync.phonelink

import fit.daft.protocol.DeviceGrant
import fit.daft.protocol.DeviceSync
import fit.daft.protocol.PairingV2
import fit.daft.protocol.ProtocolValidation
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class StoredGrant(
    val id: String,
    val device: String,
    val name: String,
    val scope: String = "read",
    val scopes: List<String> = listOf("read"),
    val rider: String,
    val issuedAt: Long,
    val revokedAt: Long? = null,
    val lastSeenAt: Long? = null,
    val lastSyncAt: Long? = null,
    val toldAt: Long? = null,
) {
    fun toDeviceGrant(): DeviceGrant = DeviceGrant(
        id = id,
        device = device,
        name = name,
        scope = scope,
        scopes = PairingV2.normalizeScopes(scopes),
        rider = rider,
        issuedAt = issuedAt,
        revokedAt = revokedAt,
    )
}

@Serializable
data class GrantLogEntry(
    val at: Long,
    val grant: String,
    val name: String,
    val action: String,
    val collection: String = "",
    val op: String = "",
    val code: String,
    val count: Int = 1,
)

/**
 * Phone-side paired computer grants store. Enforces `DeviceSync.assertNoSecrets`
 * on every write and keeps revoked grants permanently so they cannot be reactivated.
 *
 * Ported from `src/daft-backend/phone-grants.js`.
 */
class PhoneGrantStore(
    private val storage: VaultKeyValue,
    private val nowMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val revokedNow = LinkedHashMap<String, Long>()

    private fun all(): List<StoredGrant> {
        val raw = storage.getItem(GRANTS_KEY) ?: return emptyList()
        val list = runCatching { json.decodeFromString<List<StoredGrant>>(raw) }.getOrDefault(emptyList())
        return list
            .filter {
                ProtocolValidation.isHex32(it.id) &&
                    ProtocolValidation.isPubkeyHex(it.device) &&
                    ProtocolValidation.isPubkeyHex(it.rider)
            }
            .map { g ->
                g.copy(
                    scopes = PairingV2.normalizeScopes(g.scopes),
                    revokedAt = g.revokedAt ?: revokedNow[g.id],
                )
            }
    }

    private fun write(grants: List<StoredGrant>) {
        val encoded = json.encodeToString(grants)
        DeviceSync.assertNoSecrets(encoded)
        storage.setItem(GRANTS_KEY, encoded)
    }

    private fun change(id: String, update: (StoredGrant) -> StoredGrant): StoredGrant? {
        val grants = all().toMutableList()
        val idx = grants.indexOfFirst { it.id == id && it.revokedAt == null }
        if (idx < 0) return null
        val updated = update(grants[idx])
        grants[idx] = updated
        write(grants)
        return updated
    }

    fun list(rider: String?): List<StoredGrant> =
        all().filter { it.rider == rider }.sortedByDescending { it.issuedAt }

    fun get(id: String): StoredGrant? = all().firstOrNull { it.id == id }

    fun active(id: String): StoredGrant? = all().firstOrNull { it.id == id && it.revokedAt == null }

    fun hasActive(rider: String?): Boolean = all().any { it.rider == rider && it.revokedAt == null }

    fun hasUntold(rider: String?): Boolean =
        all().any { it.rider == rider && it.revokedAt != null && it.toldAt == null && nowMs() - it.revokedAt < TELL_MS }

    fun told(id: String) {
        val grants = all().toMutableList()
        val idx = grants.indexOfFirst { it.id == id && it.revokedAt != null && it.toldAt == null }
        if (idx < 0) return
        grants[idx] = grants[idx].copy(toldAt = nowMs())
        write(grants)
    }

    fun add(grant: DeviceGrant) {
        val at = nowMs()
        val rest = all().map { g ->
            if (g.device == grant.device && g.rider == grant.rider && g.revokedAt == null) {
                g.copy(revokedAt = at, toldAt = at)
            } else {
                g
            }
        }
        write(
            rest + StoredGrant(
                id = grant.id,
                device = grant.device,
                name = grant.name,
                scope = grant.scope,
                scopes = PairingV2.normalizeScopes(grant.scopes),
                rider = grant.rider,
                issuedAt = grant.issuedAt,
                revokedAt = null,
                lastSeenAt = at,
            ),
        )
    }

    fun setScopes(id: String, scopes: List<String>): StoredGrant? =
        change(id) { it.copy(scopes = PairingV2.normalizeScopes(scopes)) }

    fun touch(id: String, lastSeenAt: Long? = null, lastSyncAt: Long? = null): StoredGrant? =
        change(id) { it.copy(lastSeenAt = lastSeenAt ?: it.lastSeenAt, lastSyncAt = lastSyncAt ?: it.lastSyncAt) }

    fun revoke(id: String) {
        val at = nowMs()
        revokedNow.putIfAbsent(id, at)
        write(all())
    }

    fun log(
        grant: String,
        name: String,
        action: String,
        collection: String = "",
        op: String = "",
        code: String,
    ) {
        val entries = loadLog().toMutableList()
        val last = entries.lastOrNull()
        if (last != null &&
            last.grant == grant &&
            last.action == action &&
            last.collection == collection &&
            last.op == op &&
            last.code == code
        ) {
            entries[entries.lastIndex] = last.copy(count = last.count + 1, at = nowMs())
        } else {
            entries.add(GrantLogEntry(at = nowMs(), grant = grant, name = name, action = action, collection = collection, op = op, code = code))
        }
        runCatching {
            storage.setItem(GRANTS_LOG_KEY, json.encodeToString(entries.takeLast(LOG_MAX)))
        }
    }

    private fun loadLog(): List<GrantLogEntry> {
        val raw = storage.getItem(GRANTS_LOG_KEY) ?: return emptyList()
        return runCatching { json.decodeFromString<List<GrantLogEntry>>(raw) }.getOrDefault(emptyList())
    }

    fun entries(): List<GrantLogEntry> = loadLog().reversed()

    companion object {
        const val GRANTS_KEY: String = "daftfit:phone-grants.v1"
        const val GRANTS_LOG_KEY: String = "daftfit:phone-grants-log.v1"
        const val LOG_MAX: Int = 200
        const val TELL_MS: Long = 30L * 86_400_000L
    }
}
