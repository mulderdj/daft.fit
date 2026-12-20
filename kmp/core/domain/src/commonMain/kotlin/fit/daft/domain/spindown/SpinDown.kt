package fit.daft.domain.spindown

import kotlin.math.max

data class SpinDownEntry(
    val name: String = "",
    val every: Int = 0,
    val rides: Int = 0,
    val at: String? = null,
)

/**
 * Per-trainer spin-down reminder rules ported from `src/spin-down.js`.
 */
object SpinDown {
    val STEPS: List<Int> = listOf(0, 5, 10, 15, 20, 30)
    const val DEFAULT_EVERY: Int = 10
    const val MIN_RIDE_SEC: Int = 10 * 60

    private val NEEDS_SPIN_DOWN_REGEX = Regex("""\b(flux|flow|vortex|bushido|satori|genius|kickr|novo|qubo)\b""", RegexOption.IGNORE_CASE)
    private val NEO_REGEX = Regex("""\bneo\b""", RegexOption.IGNORE_CASE)

    fun needsSpinDown(name: String?): Boolean {
        val n = name ?: ""
        return NEEDS_SPIN_DOWN_REGEX.containsMatchIn(n) && !NEO_REGEX.containsMatchIn(n)
    }

    fun resolveEntry(stored: SpinDownEntry?, name: String = ""): SpinDownEntry {
        val effectiveName = stored?.name?.takeIf { it.isNotEmpty() } ?: name
        val every = if (stored != null && stored.every in STEPS) {
            stored.every
        } else if (needsSpinDown(effectiveName)) {
            DEFAULT_EVERY
        } else {
            0
        }
        return SpinDownEntry(
            name = effectiveName,
            every = every,
            rides = max(0, stored?.rides ?: 0),
            at = stored?.at,
        )
    }

    fun nextSetting(current: Int): Int {
        val idx = STEPS.indexOf(current).let { if (it < 0) 0 else it }
        return STEPS[(idx + 1) % STEPS.size]
    }

    fun reminderDue(entry: SpinDownEntry?): Boolean =
        entry != null && entry.every > 0 && entry.rides >= entry.every

    fun recordSavedRide(entry: SpinDownEntry, elapsedSec: Double): SpinDownEntry =
        if (elapsedSec >= MIN_RIDE_SEC) entry.copy(rides = entry.rides + 1) else entry

    fun markDone(entry: SpinDownEntry, localDateIso: String): SpinDownEntry =
        entry.copy(rides = 0, at = localDateIso)
}
