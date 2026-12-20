package fit.daft.connectors

import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-Kotlin port of `src/connectors/backoff.js` supporting both delta-seconds
 * and RFC 1123 / IMF-fixdate (plus RFC 850 and ANSI C asctime) HTTP-date values
 * in `Retry-After` headers for HTTP `429` and `503` responses.
 */
object RetryAfterBackoff {
    const val DEFAULT_BASE_BACKOFF_MS: Long = 1_000L
    const val DEFAULT_MAX_BACKOFF_MS: Long = 60_000L
    const val DEFAULT_MAX_RETRIES: Int = 3
    const val DEFAULT_MIN_SPACING_MS: Long = 250L

    private val MONTH_INDEX: Map<String, Int> = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4,
        "may" to 5, "jun" to 6, "jul" to 7, "aug" to 8,
        "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )

    // RFC 1123 / IMF-fixdate: "Sun, 06 Nov 1994 08:49:37 GMT"
    private val IMF_FIXDATE = Regex(
        """^(?:[A-Za-z]{3},\s+)?(\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\s+(\d{2}):(\d{2}):(\d{2})\s+(?:GMT|UTC)$""",
        RegexOption.IGNORE_CASE,
    )

    // RFC 850: "Sunday, 06-Nov-94 08:49:37 GMT"
    private val RFC_850 = Regex(
        """^[A-Za-z]+,\s+(\d{2})-([A-Za-z]{3})-(\d{2})\s+(\d{2}):(\d{2}):(\d{2})\s+(?:GMT|UTC)$""",
        RegexOption.IGNORE_CASE,
    )

    // asctime: "Sun Nov  6 08:49:37 1994"
    private val ASCTIME = Regex(
        """^[A-Za-z]{3}\s+([A-Za-z]{3})\s+(\d{1,2})\s+(\d{2}):(\d{2}):(\d{2})\s+(\d{4})$""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Parses a `Retry-After` header value into milliseconds to wait relative to [nowMs].
     * Returns `0L` if missing, malformed, or already in the past.
     */
    fun parseRetryAfterMs(headerValue: String?, nowMs: Long): Long {
        val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        // Delta-seconds (integer or decimal)
        val seconds = raw.toDoubleOrNull()
        if (seconds != null) {
            if (!seconds.isFinite() || seconds <= 0.0) return 0L
            return (seconds * 1000.0).toLong().coerceAtLeast(0L)
        }
        val targetMs = parseHttpDateMs(raw) ?: return 0L
        val wait = targetMs - nowMs
        return if (wait > 0L) wait else 0L
    }

    fun askedWaitMs(response: HttpResponse, nowMs: Long): Long =
        parseRetryAfterMs(response.headers[HttpHeaders.RetryAfter], nowMs)

    /**
     * Parses an HTTP-date string into Unix epoch milliseconds (UTC), or `null` if invalid.
     */
    fun parseHttpDateMs(raw: String): Long? {
        val trimmed = raw.trim()
        IMF_FIXDATE.matchEntire(trimmed)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return null
            val month = MONTH_INDEX[m.groupValues[2].lowercase()] ?: return null
            val year = m.groupValues[3].toIntOrNull() ?: return null
            val hour = m.groupValues[4].toIntOrNull() ?: return null
            val minute = m.groupValues[5].toIntOrNull() ?: return null
            val second = m.groupValues[6].toIntOrNull() ?: return null
            return utcEpochMs(year, month, day, hour, minute, second)
        }
        RFC_850.matchEntire(trimmed)?.let { m ->
            val day = m.groupValues[1].toIntOrNull() ?: return null
            val month = MONTH_INDEX[m.groupValues[2].lowercase()] ?: return null
            val yy = m.groupValues[3].toIntOrNull() ?: return null
            val year = if (yy >= 70) 1900 + yy else 2000 + yy
            val hour = m.groupValues[4].toIntOrNull() ?: return null
            val minute = m.groupValues[5].toIntOrNull() ?: return null
            val second = m.groupValues[6].toIntOrNull() ?: return null
            return utcEpochMs(year, month, day, hour, minute, second)
        }
        ASCTIME.matchEntire(trimmed)?.let { m ->
            val month = MONTH_INDEX[m.groupValues[1].lowercase()] ?: return null
            val day = m.groupValues[2].toIntOrNull() ?: return null
            val hour = m.groupValues[3].toIntOrNull() ?: return null
            val minute = m.groupValues[4].toIntOrNull() ?: return null
            val second = m.groupValues[5].toIntOrNull() ?: return null
            val year = m.groupValues[6].toIntOrNull() ?: return null
            return utcEpochMs(year, month, day, hour, minute, second)
        }
        return null
    }

    private fun isLeapYear(y: Int): Boolean = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if (isLeapYear(year)) 29 else 28
        else -> 0
    }

    /** Howard Hinnant's civil-from-days inverse for UTC epoch millis. */
    private fun utcEpochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long? {
        if (month !in 1..12) return null
        if (day !in 1..daysInMonth(year, month)) return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        val y = year.toLong() - if (month <= 2) 1L else 0L
        val era = (if (y >= 0L) y else y - 399L) / 400L
        val yoe = y - era * 400L
        val m = month.toLong()
        val doy = (153L * (m + if (m > 2L) -3L else 9L) + 2L) / 5L + day.toLong() - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        val days = era * 146097L + doe - 719468L
        return (((days * 24L + hour.toLong()) * 60L + minute.toLong()) * 60L + second.toLong()) * 1000L
    }

    data class RetryPolicy(
        val baseBackoffMs: Long = DEFAULT_BASE_BACKOFF_MS,
        val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
        val maxRetries: Int = DEFAULT_MAX_RETRIES,
        val minSpacingMs: Long = DEFAULT_MIN_SPACING_MS,
        val retryStatuses: Set<Int> = setOf(429, 503),
    ) {
        fun computeDelayMs(retryAfterHeader: String?, attempt: Int, nowMs: Long): Long {
            val asked = parseRetryAfterMs(retryAfterHeader, nowMs)
            if (asked > 0L) return asked
            val exp = 2.0.pow((attempt - 1).coerceAtLeast(0).toDouble())
            return min((baseBackoffMs.toDouble() * exp).toLong(), maxBackoffMs)
        }
    }

    /**
     * Executes [block] with bounded retry on [RetryPolicy.retryStatuses] (default `429`/`503`),
     * honoring `Retry-After` (delta-seconds or HTTP-date). Calls [onExhausted] when retries
     * run out or the requested wait exceeds [RetryPolicy.maxBackoffMs].
     */
    suspend fun executeWithRetry(
        policy: RetryPolicy = RetryPolicy(),
        now: () -> Long,
        sleep: (suspend (Long) -> Unit)? = null,
        onExhausted: (status: Int, retryAfterMs: Long) -> Nothing,
        block: suspend () -> HttpResponse,
    ): HttpResponse {
        var attempts = 0
        while (true) {
            val response = block()
            val status = response.status.value
            if (status !in policy.retryStatuses) return response
            attempts += 1
            val retryAfterMs = policy.computeDelayMs(
                retryAfterHeader = response.headers[HttpHeaders.RetryAfter],
                attempt = attempts,
                nowMs = now(),
            )
            if (attempts >= policy.maxRetries || retryAfterMs > policy.maxBackoffMs) {
                onExhausted(status, retryAfterMs)
            }
            if (sleep != null) sleep(retryAfterMs) else delay(retryAfterMs)
        }
    }
}
