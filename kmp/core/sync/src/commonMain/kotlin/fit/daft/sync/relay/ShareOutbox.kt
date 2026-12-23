package fit.daft.sync.relay

import fit.daft.protocol.DeviceSync
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.db.SyncOutboxDao
import fit.daft.storage.db.SyncOutboxEntity
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class OutboxEntry(
    val event: NostrEvent,
    val relays: Map<String, String>, // "pending" | "done" | "gaveUp"
    val tries: Int = 0,
    val nextAttemptAt: Long = 0L,
    val createdAt: Long = 0L,
    val failed: Boolean = false,
    val lastReason: String = "",
)

data class OutboxFlushReport(
    val attempted: Int,
    val delivered: Int,
    val failed: Int,
    val remaining: Int,
)

/**
 * Persistent share outbox backed by Room's [SyncOutboxDao] (`sync_outbox` table).
 * Preserves exponential backoff, relay cooldown rests (`SLOW` / `BANNED`), final
 * error classification (`blocked|invalid|pow|restricted|duplicate`), signature
 * verification, and `DeviceSync.assertNoSecrets` checks before persistence.
 *
 * Ported from `src/daft-backend/share-outbox.js`.
 */
class ShareOutbox(
    private val dao: SyncOutboxDao,
    private val clockMs: () -> Long = { fit.daft.sync.identity.currentTimeMillisCompat() },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private data class RelayRest(var untilMs: Long, var strikes: Int)

    private val relayRests = LinkedHashMap<String, RelayRest>()

    private suspend fun loadAll(): MutableList<OutboxEntry> =
        dao.getAll()
            .filter { it.kind == OUTBOX_KIND }
            .mapNotNull { entity ->
                runCatching { json.decodeFromString(OutboxEntry.serializer(), entity.payloadJson) }.getOrNull()
            }
            .toMutableList()

    private suspend fun saveEntry(entry: OutboxEntry) {
        val payload = json.encodeToString(OutboxEntry.serializer(), entry)
        DeviceSync.assertNoSecrets(payload)
        dao.put(
            SyncOutboxEntity(
                id = entry.event.id,
                kind = OUTBOX_KIND,
                payloadJson = payload,
                attempts = entry.tries,
                nextAttemptAt = entry.nextAttemptAt,
                createdAt = entry.createdAt,
            ),
        )
    }

    suspend fun enqueue(event: NostrEvent, relays: List<String>): OutboxEntry {
        val verified = Nip01.verifySignedEvent(event)
            ?: throw IllegalArgumentException("Outbox only accepts validly signed Nostr events")
        val existing = dao.getAll().firstOrNull { it.id == verified.id && it.kind == OUTBOX_KIND }
        if (existing != null) {
            return json.decodeFromString(OutboxEntry.serializer(), existing.payloadJson)
        }
        // Without a relay yet it waits for the first one the rider adds.
        val cleanRelays = relays.distinct()

        val all = loadAll()
        if (all.size >= MAX_ENTRIES) {
            val drop = all.sortedBy { it.createdAt }.first()
            dao.deleteById(drop.event.id)
        }

        val now = clockMs()
        val entry = OutboxEntry(
            event = verified,
            relays = cleanRelays.associateWith { RELAY_PENDING },
            tries = 0,
            nextAttemptAt = now,
            createdAt = now,
        )
        saveEntry(entry)
        return entry
    }

    suspend fun pending(): List<OutboxEntry> =
        loadAll().filter { !it.failed }

    suspend fun failed(): List<OutboxEntry> =
        loadAll().filter { it.failed }

    suspend fun nextDueMs(): Long? =
        pending().minOfOrNull { it.nextAttemptAt }

    suspend fun retry(eventId: String): Boolean {
        val row = dao.getAll().firstOrNull { it.id == eventId && it.kind == OUTBOX_KIND } ?: return false
        val entry = runCatching { json.decodeFromString(OutboxEntry.serializer(), row.payloadJson) }.getOrNull()
            ?: return false
        val resetRelays = entry.relays.mapValues { (_, st) -> if (st == RELAY_DONE) RELAY_DONE else RELAY_PENDING }
        saveEntry(entry.copy(relays = resetRelays, tries = 0, nextAttemptAt = clockMs(), failed = false, lastReason = ""))
        return true
    }

    suspend fun remove(eventId: String) {
        dao.deleteById(eventId)
    }

    suspend fun clear() {
        val mine = dao.getAll().filter { it.kind == OUTBOX_KIND }
        for (row in mine) dao.deleteById(row.id)
        relayRests.clear()
    }

    fun isRelayResting(url: String, nowMs: Long = clockMs()): Boolean {
        val rest = relayRests[url] ?: return false
        return nowMs < rest.untilMs
    }

    private fun noteRelayRest(url: String, reason: String, nowMs: Long) {
        val base = when {
            BANNED_RE.containsMatchIn(reason) -> BANNED_MS
            SLOW_RE.containsMatchIn(reason) -> SLOW_MS
            else -> return
        }
        val prev = relayRests[url]
        val strikes = if (prev != null && nowMs < prev.untilMs + base) prev.strikes + 1 else 0
        val factor = 1L shl strikes.coerceAtMost(6)
        val duration = (base * factor).coerceAtMost(REST_MAX_MS)
        relayRests[url] = RelayRest(untilMs = nowMs + duration, strikes = strikes)
    }

    /** [relays]: the rider's relays now; what still waits goes there too. */
    suspend fun flush(
        relays: List<String> = emptyList(),
        publishFn: suspend (List<String>, NostrEvent) -> List<PublishResult>,
    ): OutboxFlushReport {
        val now = clockMs()
        val due = pending()
            .filter { it.nextAttemptAt <= now }
            .sortedBy { it.createdAt }
            .take(PER_FLUSH)

        var attempted = 0
        var delivered = 0
        var failedCount = 0

        for ((idx, kept) in due.withIndex()) {
            val entry = kept.copy(relays = relays.associateWith { RELAY_PENDING } + kept.relays)
            val targets = entry.relays
                .filter { (url, state) -> state == RELAY_PENDING && !isRelayResting(url, clockMs()) }
                .keys
                .toList()
            if (targets.isEmpty()) continue

            if (idx > 0 && GAP_MS > 0L) delayFn(GAP_MS)
            attempted++

            val results = publishFn(targets, entry.event)
            val resultByUrl = results.associateBy { it.url }
            val nextRelays = LinkedHashMap(entry.relays)
            var lastReason = entry.lastReason
            val afterNow = clockMs()

            for (url in targets) {
                val res = resultByUrl[url] ?: continue
                if (res.ok) {
                    nextRelays[url] = RELAY_DONE
                    relayRests.remove(url)
                } else {
                    lastReason = res.reason
                    if (FINAL_RE.containsMatchIn(res.reason)) {
                        nextRelays[url] = RELAY_GAVE_UP
                    } else {
                        noteRelayRest(url, res.reason, afterNow)
                    }
                }
            }

            val allResolved = nextRelays.values.none { it == RELAY_PENDING }
            val anyDone = nextRelays.values.any { it == RELAY_DONE }
            val nextTries = entry.tries + 1

            when {
                allResolved && anyDone -> {
                    dao.deleteById(entry.event.id)
                    delivered++
                }

                allResolved && !anyDone -> {
                    saveEntry(entry.copy(relays = nextRelays, tries = MAX_TRIES, failed = true, lastReason = lastReason))
                    failedCount++
                }

                nextTries >= MAX_TRIES -> {
                    saveEntry(entry.copy(relays = nextRelays, tries = MAX_TRIES, failed = true, lastReason = lastReason))
                    failedCount++
                }

                else -> {
                    val backoff = BACKOFF_MS[nextTries.coerceIn(0, BACKOFF_MS.lastIndex)]
                    saveEntry(
                        entry.copy(
                            relays = nextRelays,
                            tries = nextTries,
                            nextAttemptAt = afterNow + backoff,
                            lastReason = lastReason,
                        ),
                    )
                }
            }
        }

        return OutboxFlushReport(
            attempted = attempted,
            delivered = delivered,
            failed = failedCount,
            remaining = pending().size,
        )
    }

    companion object {
        const val OUTBOX_KIND: String = "share-event"
        const val RELAY_PENDING: String = "pending"
        const val RELAY_DONE: String = "done"
        const val RELAY_GAVE_UP: String = "gaveUp"

        const val MAX_ENTRIES: Int = 500
        const val MAX_TRIES: Int = 8
        const val SLOW_MS: Long = 60_000L
        const val BANNED_MS: Long = 1_800_000L
        const val REST_MAX_MS: Long = 21_600_000L
        const val PER_FLUSH: Int = 10
        const val GAP_MS: Long = 400L

        val BACKOFF_MS: LongArray = longArrayOf(
            0L,
            30_000L,
            120_000L,
            600_000L,
            1_800_000L,
            3_600_000L,
            21_600_000L,
            86_400_000L,
        )

        val FINAL_RE: Regex = Regex("^(blocked|invalid|pow|restricted|duplicate)", RegexOption.IGNORE_CASE)
        val SLOW_RE: Regex = Regex("^rate-limited|^banned|too many|slow down", RegexOption.IGNORE_CASE)
        val BANNED_RE: Regex = Regex("^banned", RegexOption.IGNORE_CASE)
    }
}
