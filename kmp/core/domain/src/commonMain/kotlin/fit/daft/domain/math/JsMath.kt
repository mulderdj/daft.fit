package fit.daft.domain.math

import kotlin.math.floor
import kotlin.math.pow

/**
 * Matches JavaScript `Math.round(x)` semantics: rounds half towards +Infinity
 * (`floor(x + 0.5)`), NOT banker's rounding or half-away-from-zero.
 *
 * Examples:
 * - `jsRound(0.5) == 1L`
 * - `jsRound(-0.5) == 0L`
 * - `jsRound(-2.5) == -2L`
 * - `jsRound(2.5) == 3L`
 */
fun jsRound(x: Double): Long {
    if (!x.isFinite()) return 0L
    // Avoid -0.0 or IEEE edge case at x = 0.49999999999999994 (where x + 0.5 == 1.0)
    if (x == 0.49999999999999994) return 0L
    return floor(x + 0.5).toLong()
}

fun jsRoundInt(x: Double): Int = jsRound(x).toInt()

/** Rounds [x] to [decimals] decimal places using JS `Math.round` semantics. */
fun jsRoundDecimals(x: Double, decimals: Int): Double {
    if (!x.isFinite()) return x
    val scale = 10.0.pow(decimals)
    return jsRound(x * scale) / scale
}

/** Clamps [value] into `[min, max]`, matching `src/functions.js` `clamp(min, max, value)`. */
fun clamp(min: Double, max: Double, value: Double): Double =
    when {
        value < min -> min
        value > max -> max
        else -> value
    }

/** Formats a Double like JavaScript `String(n)` for clean XML attributes (no trailing `.0`). */
fun formatJsNumber(value: Double): String {
    if (!value.isFinite()) return "0"
    val normalized = if (value == 0.0) 0.0 else value
    val asLong = normalized.toLong()
    if (normalized == asLong.toDouble()) return asLong.toString()
    val s = normalized.toString()
    return if (s.endsWith(".0")) s.dropLast(2) else s
}
