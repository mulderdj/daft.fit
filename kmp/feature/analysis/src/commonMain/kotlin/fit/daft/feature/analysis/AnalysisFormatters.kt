package fit.daft.feature.analysis

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Deterministic numeric/time formatters for `:feature:analysis` (no JVM String.format, zero emojis).
 */
object AnalysisFormatters {
    fun formatDuration(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) {
            "${h}:${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
        } else {
            "${m}:${sec.toString().padStart(2, '0')}"
        }
    }

    fun formatDurationShort(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return when {
            h > 0 -> "${h}h ${m.toString().padStart(2, '0')}m"
            m > 0 -> "${m}m ${sec.toString().padStart(2, '0')}s"
            else -> "${sec}s"
        }
    }

    fun formatOneDec(v: Double): String {
        val scaled = (v * 10.0).roundToInt()
        val sign = if (scaled < 0) "-" else ""
        val a = abs(scaled)
        return "$sign${a / 10}.${a % 10}"
    }

    fun formatTwoDec(v: Double): String {
        val scaled = (v * 100.0).roundToInt()
        val sign = if (scaled < 0) "-" else ""
        val a = abs(scaled)
        return "$sign${a / 100}.${(a % 100).toString().padStart(2, '0')}"
    }

    fun formatKm(meters: Double?): String {
        if (meters == null || !meters.isFinite() || meters < 0.0) return "--"
        return "${formatOneDec(meters / 1000.0)} km"
    }

    fun formatPaceFromSeconds(secPerKm: Double?): String {
        if (secPerKm == null || !secPerKm.isFinite() || secPerKm <= 0.0) return "--"
        val total = secPerKm.roundToInt()
        val m = total / 60
        val s = total % 60
        return "$m:${s.toString().padStart(2, '0')}"
    }

    fun formatPaceFromSpeed(mps: Double?): String {
        if (mps == null || !mps.isFinite() || mps < 0.5) return "--"
        return formatPaceFromSeconds(1000.0 / mps)
    }

    fun formatBestDuration(seconds: Int): String = when {
        seconds < 60 -> "${seconds}s"
        seconds % 3600 == 0 -> "${seconds / 3600}h"
        seconds % 60 == 0 -> "${seconds / 60}m"
        else -> formatDurationShort(seconds)
    }
}
