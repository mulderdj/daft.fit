package fit.daft.sync.background

import fit.daft.storage.backup.BackupFileCodec
import fit.daft.storage.backup.BackupFolder
import fit.daft.storage.backup.RiderBackupData
import fit.daft.storage.db.DaftStore
import fit.daft.storage.vault.ConnectorVault
import fit.daft.storage.vault.VaultKeyValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

@Serializable
data class BgSettings(
    val on: Boolean = true,
    val everyH: Int = DEFAULT_EVERY_H,
) {
    fun normalized(): BgSettings = copy(
        everyH = if (everyH in EVERY_H) everyH else DEFAULT_EVERY_H,
    )

    companion object {
        val EVERY_H: List<Int> = listOf(1, 3, 6, 12)
        const val DEFAULT_EVERY_H: Int = 3
    }
}

@Serializable
data class BgJobOutcome(
    val name: String,
    val ok: Boolean,
    val skipped: String? = null,
    val error: String? = null,
    val ms: Long = 0L,
    /** What the job reported (e.g. `rides=2`, `linked=1`, `written=false`), for the next jobs and the log. */
    val detail: Map<String, String> = emptyMap(),
)

/**
 * What a job sees of its run: why it runs, what the jobs before it reported, and its own
 * [report] for the jobs after it (the `challenges` job grades when `sync` brought rides).
 */
class BgJobContext(
    val reason: String,
    val deadlineMs: Long,
    private val results: Map<String, Map<String, String>>,
) {
    internal val reported = LinkedHashMap<String, String>()

    fun resultOf(job: String): Map<String, String> = results[job].orEmpty()

    fun report(key: String, value: Any?) {
        reported[key] = value.toString()
    }
}

@Serializable
data class BgRunResult(
    val ran: Boolean,
    val skipped: String? = null, // "off" | "busy" | "no-rider"
    val atMs: Long = 0L,
    val reason: String = "",
    val ms: Long = 0L,
    val jobs: List<BgJobOutcome> = emptyList(),
)

@Serializable
private data class BgLock(
    val token: String,
    val untilMs: Long,
)

/**
 * Per-rider background settings, last-run record, and state store.
 * Ported from `src/background/settings.js`.
 */
class BackgroundSettingsStore(
    private val kv: VaultKeyValue,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    fun getSettings(): BgSettings {
        val raw = kv.getItem(SETTINGS_KEY) ?: return BgSettings()
        return runCatching { json.decodeFromString(BgSettings.serializer(), raw).normalized() }
            .getOrDefault(BgSettings())
    }

    fun setSettings(next: BgSettings): BgSettings {
        val normalized = next.normalized()
        kv.setItem(SETTINGS_KEY, json.encodeToString(BgSettings.serializer(), normalized))
        return normalized
    }

    fun getLastRun(): BgRunResult? {
        val raw = kv.getItem(LAST_KEY) ?: return null
        return runCatching { json.decodeFromString(BgRunResult.serializer(), raw) }.getOrNull()
    }

    fun setLastRun(result: BgRunResult) {
        kv.setItem(LAST_KEY, json.encodeToString(BgRunResult.serializer(), result))
    }

    companion object {
        const val SETTINGS_KEY: String = "bg:settings"
        const val LAST_KEY: String = "bg:last"
    }
}

/**
 * Pure coroutine runner for background jobs (`sync`, `circles`, `plan`,
 * `challenges`, `backup`, `reminder`, `notify`) ready for Android `WorkManager`
 * and Desktop timers in Slice 10.
 *
 * Enforces cross-run locking (`daft:bg:lock` with TTL = `budgetMs + 30s`),
 * per-job timeouts, and full fault isolation between jobs.
 *
 * Ported from `src/background/run.js`.
 */
class BackgroundJobRunner(
    private val kv: VaultKeyValue,
    private val settingsStore: BackgroundSettingsStore,
    private val jobs: Map<String, suspend BgJobContext.() -> Unit>,
    private val riderReady: () -> Boolean = { true },
    private val clockMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val inProcess = Mutex()

    private fun takeLock(token: String, ttlMs: Long): Boolean {
        val now = clockMs()
        val raw = kv.getItem(LOCK_KEY)
        if (raw != null) {
            val existing = runCatching { json.decodeFromString(BgLock.serializer(), raw) }.getOrNull()
            if (existing != null && existing.untilMs > now) return false
        }
        kv.setItem(LOCK_KEY, json.encodeToString(BgLock.serializer(), BgLock(token, now + ttlMs)))
        return true
    }

    private fun releaseLock(token: String) {
        val raw = kv.getItem(LOCK_KEY) ?: return
        val existing = runCatching { json.decodeFromString(BgLock.serializer(), raw) }.getOrNull()
        if (existing?.token == token) kv.removeItem(LOCK_KEY)
    }

    suspend fun run(
        reason: String,
        budgetMs: Long = DEFAULT_BUDGET_MS,
        ignoreSetting: Boolean = false,
    ): BgRunResult {
        val settings = settingsStore.getSettings()
        // The reminder follows the notifications' own switch, not the background one (run.js).
        if (!ignoreSetting && reason != "reminder" && !settings.on) {
            return BgRunResult(ran = false, skipped = "off", reason = reason)
        }
        if (!riderReady()) {
            return BgRunResult(ran = false, skipped = "no-rider", reason = reason)
        }
        if (!inProcess.tryLock()) {
            return BgRunResult(ran = false, skipped = "busy", reason = reason)
        }
        val token = "bg-${clockMs()}"
        try {
            if (!takeLock(token, budgetMs + LOCK_EXTRA_MS)) {
                return BgRunResult(ran = false, skipped = "busy", reason = reason)
            }
            val start = clockMs()
            val selectedOrder = when (reason) {
                "reminder" -> listOf("reminder", "notify")
                "timer", "focus" -> JOBS.filterNot { it == "reminder" }
                else -> JOBS
            }
            val outcomes = ArrayList<BgJobOutcome>()
            val results = LinkedHashMap<String, Map<String, String>>()
            for (name in selectedOrder) {
                val handler = jobs[name]
                if (handler == null) {
                    outcomes.add(BgJobOutcome(name = name, ok = true, skipped = "unregistered"))
                    continue
                }
                val elapsed = clockMs() - start
                val remaining = budgetMs - elapsed - if (name != "notify") NOTIFY_RESERVE_MS else 0L
                if (remaining <= 0L) {
                    outcomes.add(BgJobOutcome(name = name, ok = false, skipped = "budget"))
                    continue
                }
                val jobStart = clockMs()
                val ctx = BgJobContext(reason = reason, deadlineMs = jobStart + remaining, results = results)
                try {
                    withTimeout(remaining) { handler(ctx) }
                    results[name] = ctx.reported.toMap()
                    outcomes.add(BgJobOutcome(name = name, ok = true, ms = clockMs() - jobStart, detail = ctx.reported.toMap()))
                } catch (t: CancellationException) {
                    // A job that outran its budget is a job error; the run (and the jobs after it) go on.
                    if (t !is TimeoutCancellationException) throw t
                    outcomes.add(BgJobOutcome(name = name, ok = false, error = "timeout", ms = clockMs() - jobStart))
                } catch (t: Throwable) {
                    outcomes.add(
                        BgJobOutcome(
                            name = name,
                            ok = false,
                            error = t.message ?: t::class.simpleName ?: "error",
                            ms = clockMs() - jobStart,
                        ),
                    )
                }
            }
            val result = BgRunResult(
                ran = true,
                atMs = start,
                reason = reason,
                ms = clockMs() - start,
                jobs = outcomes,
            )
            runCatching { settingsStore.setLastRun(result) }
            return result
        } finally {
            releaseLock(token)
            inProcess.unlock()
        }
    }

    companion object {
        val JOBS: List<String> = listOf("sync", "circles", "plan", "challenges", "backup", "reminder", "notify")
        const val LOCK_KEY: String = "daft:bg:lock"
        const val DEFAULT_BUDGET_MS: Long = 60_000L
        const val LOCK_EXTRA_MS: Long = 30_000L
        const val NOTIFY_RESERVE_MS: Long = 3_000L
    }
}

/**
 * Suspend use-case for scheduled encrypted `.daftbackup` v1 exports into a [BackupFolder].
 */
class ScheduledBackupCoordinator(
    private val localKv: VaultKeyValue,
    private val store: DaftStore,
    private val folder: BackupFolder,
    private val getSecretKey: () -> ByteArray,
    /** The account key locked with the rider's backup passphrase; null until they set one. */
    private val getNcryptsec: () -> String?,
    private val getRiderName: () -> String = { "Rider" },
    private val getRiderAvatar: () -> String? = { null },
    private val riderId: String = "default",
    private val connectorVault: ConnectorVault? = null,
    private val nowMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    /** Time between backups; null when the rider turned them off. */
    private val intervalMs: suspend () -> Long? = { 24L * 3600L * 1000L },
) {

    suspend fun runIfDue(force: Boolean = false): String? {
        val now = nowMs()
        if (!force) {
            val interval = intervalMs() ?: return null
            val last = store.kvGet(LAST_AT_KV_KEY)?.toLongOrNull() ?: 0L
            if (last > 0L && now - last in 0 until interval) return null
        }
        if (getNcryptsec() == null || !folder.ready()) return null
        return writeNow()
    }

    /** Whether a backup can be written without asking: a passphrase was set and the folder is there. */
    suspend fun ready(): Boolean = getNcryptsec() != null && folder.ready()

    /** Writes a backup to the folder and remembers it, or why it failed. */
    suspend fun writeNow(): String {
        try {
            val (name, bytes) = create()
            folder.write(name, bytes)
            noteWritten(bytes.size)
            prune(name)
            return name
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            store.kvPut(LAST_ERROR_KV_KEY, t.message ?: t::class.simpleName.orEmpty())
            throw t
        }
    }

    /** A copy of what is here before a restore replaces it; its name, or null without a passphrase or folder. */
    suspend fun keepBeforeRestore(): String? {
        if (!ready()) return null
        val (name, bytes) = create(suffix = "before-restore")
        folder.write(name, bytes)
        return name
    }

    suspend fun noteWritten(size: Int) {
        store.kvPut(LAST_AT_KV_KEY, nowMs().toString())
        store.kvPut(LAST_SIZE_KV_KEY, size.toString())
        store.kvDelete(LAST_ERROR_KV_KEY)
    }

    /** An encrypted backup of the rider as it is now: its file name and bytes. */
    suspend fun create(suffix: String = ""): Pair<String, ByteArray> {
        val ncryptsec = checkNotNull(getNcryptsec()) { "No backup passphrase set" }
        val payload: JsonObject = RiderBackupData.collectRider(
            local = localKv,
            store = store,
            connectorVault = connectorVault,
            riderId = riderId,
            riderName = getRiderName(),
            riderAvatar = getRiderAvatar(),
        )
        val sk = getSecretKey()
        try {
            val pubkey = fit.daft.protocol.crypto.Nip01.derivePublicKey(sk)
            val written = BackupFileCodec.writeBackupFile(
                secretKey = sk,
                pubkey = pubkey,
                ncryptsec = ncryptsec,
                payload = payload,
                riderName = getRiderName(),
            )
            return BackupFileCodec.backupFileName(riderName = getRiderName(), pubkey = pubkey, epochMs = nowMs(), suffix = suffix) to written.bytes
        } finally {
            sk.fill(0)
        }
    }

    /** Keeps this rider's newest [KEEP] backups, as the web app; other riders' and before-restore files stay. */
    private suspend fun prune(written: String) {
        val key = Regex("-([0-9a-f]{8})-\\d{4}-").find(written)?.groupValues?.get(1) ?: return
        val mine = Regex("-$key-(\\d{4}-\\d{2}-\\d{2}-\\d{6})\\.daftbackup$")
        runCatching {
            folder.list().filter { BackupFileCodec.BACKUP_NAME.matches(it) }
                .mapNotNull { name -> mine.find(name)?.let { it.groupValues[1] to name } }
                .sortedByDescending { it.first }
                .drop(KEEP)
                .forEach { (_, name) -> runCatching { folder.remove(name) } }
        }
    }

    companion object {
        const val KEEP: Int = 7
        const val LAST_AT_KV_KEY: String = "daft.backup.lastAt"
        const val LAST_SIZE_KV_KEY: String = "daft.backup.lastSize"
        const val LAST_ERROR_KV_KEY: String = "daft.backup.lastError"
    }
}
