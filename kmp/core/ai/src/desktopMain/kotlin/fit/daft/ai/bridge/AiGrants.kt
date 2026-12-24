package fit.daft.ai.bridge

import fit.daft.ai.coach.CoachContract
import fit.daft.ai.coach.aiSha256Hex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

@Serializable
data class AiGrantRecord(
    val id: String,
    val name: String,
    val rider: String,
    val scopes: List<String>,
    val hash: String,
    val createdAt: Long,
    val lastUsedAt: Long? = null,
)

@Serializable
private data class AiGrantsFile(
    val v: Int = 1,
    val grants: List<AiGrantRecord> = emptyList(),
)

data class PublicAiGrant(
    val id: String,
    val name: String,
    val scopes: List<String>,
    val createdAt: Long,
    val lastUsedAt: Long?,
)

data class VerifiedAiGrant(
    val id: String,
    val rider: String,
    val scopes: List<String>,
)

data class CreatedAiGrant(
    val grant: PublicAiGrant,
    val token: String,
)

/**
 * Exact Kotlin port of `electron/ai-grants.cjs`.
 *
 * - Tokens are `dft_<43 base64url chars>` (32 CSPRNG bytes).
 * - Only SHA-256 hex digests are written to `ai-access.json` (mode `0600`).
 * - Verification uses constant-time `MessageDigest.isEqual`.
 * - `create` writes disk BEFORE updating memory; `revoke` updates memory BEFORE writing disk.
 */
class AiGrants(
    private val file: Path,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val onChange: () -> Unit = {},
) {
    private val lock = Any()
    private val rng = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private var grants: List<AiGrantRecord> = loadInitial()

    private fun loadInitial(): List<AiGrantRecord> = runCatching {
        if (!Files.exists(file)) return emptyList()
        val parsed = json.decodeFromString(AiGrantsFile.serializer(), Files.readString(file))
        parsed.grants.filter { isValid(it) }
    }.getOrDefault(emptyList())

    private fun isValid(g: AiGrantRecord): Boolean =
        g.id.isNotEmpty() &&
            g.name.isNotEmpty() &&
            g.rider.isNotEmpty() &&
            HASH_RE.matches(g.hash) &&
            g.scopes.all { it in CoachContract.SCOPES }

    private fun toPublic(g: AiGrantRecord): PublicAiGrant =
        PublicAiGrant(g.id, g.name, g.scopes.toList(), g.createdAt, g.lastUsedAt)

    private fun saveLocked(next: List<AiGrantRecord>) {
        val parent = file.parent
        if (parent != null) {
            AiEndpoint.privateDir(parent)
        }
        val tmp = file.resolveSibling("${file.fileName}.${ProcessHandle.current().pid()}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            val content = json.encodeToString(AiGrantsFile.serializer(), AiGrantsFile(v = 1, grants = next)) + "\n"
            Files.writeString(tmp, content)
            AiEndpoint.applyPosixPermissions(tmp, "rw-------")
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
            }
            AiEndpoint.applyPosixPermissions(file, "rw-------")
            grants = next
        } catch (t: Throwable) {
            runCatching { Files.deleteIfExists(tmp) }
            throw t
        }
    }

    fun count(): Int = synchronized(lock) { grants.size }

    fun list(rider: String): List<PublicAiGrant> = synchronized(lock) {
        grants.filter { it.rider == rider }.map(::toPublic)
    }

    fun create(name: String, scopes: List<String> = emptyList(), rider: String): CreatedAiGrant {
        val clean = CONTROL_CHARS.replace(name, " ").trim().take(60)
        require(clean.isNotEmpty()) { "Give the key a name." }
        require(rider.isNotEmpty() && rider.length <= 100) { "No athlete." }
        require(scopes.all { it in CoachContract.SCOPES }) { "Unknown permission." }

        val created = synchronized(lock) {
            require(grants.count { it.rider == rider } < MAX_KEYS) { "At most $MAX_KEYS keys; remove one first." }
            val raw = ByteArray(32)
            rng.nextBytes(raw)
            val token = "dft_${Base64.getUrlEncoder().withoutPadding().encodeToString(raw)}"
            val hash = aiSha256Hex(token.encodeToByteArray())
            val record = AiGrantRecord(
                id = UUID.randomUUID().toString(),
                name = clean,
                rider = rider,
                scopes = CoachContract.SCOPES.filter { it == "read" || it in scopes },
                hash = hash,
                createdAt = now(),
                lastUsedAt = null,
            )
            // Disk first, then memory
            saveLocked(grants + record)
            CreatedAiGrant(toPublic(record), token)
        }
        onChange()
        return created
    }

    fun revoke(id: String, rider: String): Boolean {
        var removed = false
        synchronized(lock) {
            val next = grants.filterNot { it.id == id && it.rider == rider }
            if (next.size == grants.size) return false
            // Memory first so access drops immediately even if disk write fails
            grants = next
            removed = true
        }
        onChange()
        synchronized(lock) {
            saveLocked(grants)
        }
        return removed
    }

    fun keepRiders(ids: Set<String>) {
        var changed = false
        synchronized(lock) {
            val next = grants.filter { it.rider in ids }
            if (next.size == grants.size) return
            grants = next
            changed = true
        }
        if (changed) {
            onChange()
            synchronized(lock) { saveLocked(grants) }
        }
    }

    fun check(token: String?): VerifiedAiGrant? {
        if (token == null || !TOKEN_RE.matches(token)) return null
        val incoming = MessageDigest.getInstance("SHA-256").digest(token.encodeToByteArray())
        val snapshot = synchronized(lock) { grants }
        var found: AiGrantRecord? = null
        for (g in snapshot) {
            val stored = hexToBytes(g.hash)
            if (stored.size == incoming.size && MessageDigest.isEqual(stored, incoming)) {
                found = g
            }
        }
        return found?.let { VerifiedAiGrant(it.id, it.rider, it.scopes.toList()) }
    }

    fun has(id: String): Boolean = synchronized(lock) { grants.any { it.id == id } }

    fun used(id: String) {
        synchronized(lock) {
            val t = now()
            val g = grants.firstOrNull { it.id == id } ?: return
            if (t - (g.lastUsedAt ?: 0L) < USED_EVERY_MS) return
            runCatching {
                saveLocked(grants.map { if (it.id == id) it.copy(lastUsedAt = t) else it })
            }
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        if (hex.length % 2 != 0) return ByteArray(0)
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    companion object {
        val TOKEN_RE: Regex = Regex("""^dft_[A-Za-z0-9_-]{43}$""")
        private val HASH_RE: Regex = Regex("""^[0-9a-f]{64}$""")
        private val CONTROL_CHARS: Regex = Regex("""[\u0000-\u001f\u007f]""")
        const val MAX_KEYS: Int = 20
        const val USED_EVERY_MS: Long = 60_000L
    }
}
