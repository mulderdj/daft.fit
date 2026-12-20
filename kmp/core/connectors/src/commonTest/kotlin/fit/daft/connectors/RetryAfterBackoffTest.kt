package fit.daft.connectors

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RetryAfterBackoffTest {

    @Test
    fun parseDeltaSecondsAndInvalidValues() {
        assertEquals(0L, RetryAfterBackoff.parseRetryAfterMs(null, 1000L))
        assertEquals(0L, RetryAfterBackoff.parseRetryAfterMs("", 1000L))
        assertEquals(0L, RetryAfterBackoff.parseRetryAfterMs("0", 1000L))
        assertEquals(0L, RetryAfterBackoff.parseRetryAfterMs("-5", 1000L))
        assertEquals(5000L, RetryAfterBackoff.parseRetryAfterMs("5", 1000L))
        assertEquals(1500L, RetryAfterBackoff.parseRetryAfterMs("1.5", 1000L))
        assertEquals(0L, RetryAfterBackoff.parseRetryAfterMs("not-a-date", 1000L))
    }

    @Test
    fun parseHttpDatesAllFormats() {
        // Sun, 06 Nov 1994 08:49:37 GMT -> 784111777000
        val expected = 784_111_777_000L
        assertEquals(expected, RetryAfterBackoff.parseHttpDateMs("Sun, 06 Nov 1994 08:49:37 GMT"))
        assertEquals(expected, RetryAfterBackoff.parseHttpDateMs("Sunday, 06-Nov-94 08:49:37 GMT"))
        assertEquals(expected, RetryAfterBackoff.parseHttpDateMs("Sun Nov  6 08:49:37 1994"))
        assertNull(RetryAfterBackoff.parseHttpDateMs("Sun, 32 Nov 1994 08:49:37 GMT"))
        assertNotNull(RetryAfterBackoff.parseHttpDateMs("Wed, 21 Oct 2026 07:28:00 GMT"))

        // Relative wait calculation
        assertEquals(12_000L, RetryAfterBackoff.parseRetryAfterMs("Sun, 06 Nov 1994 08:49:37 GMT", expected - 12_000L))
        // Past date clamps to 0
        assertEquals(0L, RetryAfterBackoff.parseRetryAfterMs("Sun, 06 Nov 1994 08:49:37 GMT", expected + 1000L))
    }

    @Test
    fun policyPrefersRetryAfterOverExponential() = runTest {
        val policy = RetryAfterBackoff.RetryPolicy(baseBackoffMs = 500L, maxBackoffMs = 10_000L, maxRetries = 3)
        val now = 1_700_000_000_000L
        assertEquals(3000L, policy.computeDelayMs("3", attempt = 1, nowMs = now))
        assertEquals(500L, policy.computeDelayMs(null, attempt = 1, nowMs = now))
        assertEquals(1000L, policy.computeDelayMs(null, attempt = 2, nowMs = now))
        assertEquals(2000L, policy.computeDelayMs(null, attempt = 3, nowMs = now))
        assertTrue(policy.computeDelayMs("99", attempt = 1, nowMs = now) > policy.maxBackoffMs)
    }
}
