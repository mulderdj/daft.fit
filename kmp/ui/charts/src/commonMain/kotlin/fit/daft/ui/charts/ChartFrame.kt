package fit.daft.ui.charts

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The shared chart frame of the Capacitor charts (uPlot look): nice tick steps, time and distance
 * labels, axis text and the rolling mean that sharpens when zoomed. Used by every KMP chart that
 * draws axes.
 */
object ChartFrame {
    /** A "nice" step (1, 2, 2.5, 5 × 10^n) that gives about [target] ticks over [span]. */
    fun niceStep(span: Double, target: Int = 4): Double {
        if (!span.isFinite() || span <= 0) return 1.0
        val raw = span / target.coerceAtLeast(1)
        val mag = 10.0.pow(floor(log10(raw)))
        val norm = raw / mag
        val nice = when {
            norm <= 1.0 -> 1.0
            norm <= 2.0 -> 2.0
            norm <= 2.5 -> 2.5
            norm <= 5.0 -> 5.0
            else -> 10.0
        }
        return nice * mag
    }

    /** Tick values inside [lo, hi] on a nice step. */
    fun ticks(lo: Double, hi: Double, target: Int = 4): List<Double> {
        if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return emptyList()
        val step = niceStep(hi - lo, target)
        val out = ArrayList<Double>()
        var v = kotlin.math.ceil(lo / step) * step
        while (v <= hi + step * 1e-6 && out.size < 50) {
            out.add(if (abs(v) < step * 1e-9) 0.0 else v)
            v += step
        }
        return out
    }

    private val TIME_STEPS = intArrayOf(10, 15, 30, 60, 120, 300, 600, 900, 1200, 1800, 3600, 7200, 10800)

    /** Time ticks (seconds) on whole minutes/hours as uPlot picks them. */
    fun timeTicks(lo: Double, hi: Double, target: Int = 5): List<Double> {
        if (hi <= lo) return emptyList()
        val want = (hi - lo) / target
        val step = TIME_STEPS.firstOrNull { it >= want }?.toDouble() ?: (kotlin.math.ceil(want / 3600.0) * 3600.0)
        val out = ArrayList<Double>()
        var v = kotlin.math.ceil(lo / step) * step
        while (v <= hi + 1e-6 && out.size < 50) { out.add(v); v += step }
        return out
    }

    /** An axis time as in the Capacitor chart: h:mm (0:17, 1:07); m:ss when ticks are under a minute apart. */
    fun clock(seconds: Double, withSeconds: Boolean = false): String {
        val s = seconds.roundToInt().coerceAtLeast(0)
        return if (withSeconds) "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        else "${s / 3600}:${((s % 3600) / 60).toString().padStart(2, '0')}"
    }

    /** h:mm:ss for a read-out. */
    fun exactClock(seconds: Double): String {
        val s = seconds.roundToInt().coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}" else "$m:${sec.toString().padStart(2, '0')}"
    }

    /** A km tick: whole km plain, else one decimal. */
    fun kmLabel(km: Double): String = if (abs(km - km.roundToInt()) < 1e-6) "${km.roundToInt()}" else "${(km * 10).roundToInt() / 10.0}"

    /** A value on an axis or read-out: whole numbers unless [digits] asks for more. */
    fun format(v: Double, digits: Int = 0): String {
        if (digits <= 0) return "${v.roundToInt()}"
        val f = 10.0.pow(digits)
        val r = (v * f).roundToInt() / f
        val s = r.toString()
        val dot = s.indexOf('.')
        return if (dot < 0) s + "." + "0".repeat(digits) else s.padEnd(dot + 1 + digits, '0')
    }

    /** Display smoothing window (s) by the visible span: an overview zoomed out, raw 1 s detail zoomed in. */
    fun smoothWindow(spanSec: Double): Int = when {
        !spanSec.isFinite() || spanSec <= 90 -> 1
        spanSec <= 300 -> 3
        spanSec <= 900 -> 5
        spanSec <= 2400 -> 10
        else -> 15
    }

    /** Seconds per km at a speed; null at a stop or slower than 20:00 (run.js paceOf). */
    fun paceOf(mps: Double?): Double? = mps?.takeIf { it.isFinite() && it >= SLOWEST_MPS }?.let { 1000.0 / it }

    /** Seconds as a pace: "4:52". */
    fun pace(seconds: Double): String {
        val t = seconds.roundToInt()
        return "${t / 60}:${(t % 60).toString().padStart(2, '0')}"
    }

    private const val SLOWEST_MPS = 1000.0 / (20 * 60)

    /** Trailing rolling mean that keeps null gaps (pauses). */
    fun smooth(values: List<Double?>, win: Int): List<Double?> {
        if (win <= 1 || values.size <= win) return values
        val out = ArrayList<Double?>(values.size)
        var sum = 0.0; var count = 0
        for (i in values.indices) {
            val v = values[i]
            if (v != null) { sum += v; count++ }
            if (i >= win) values[i - win]?.let { sum -= it; count-- }
            out.add(if (v != null && count > 0) sum / count else null)
        }
        return out
    }

    /** Text at a point: aligned left, right or centred on x, centred on y. */
    fun DrawScope.label(measurer: TextMeasurer, text: String, x: Float, y: Float, color: Color, sizeSp: Float = 10f, align: Int = -1) {
        val m = measurer.measure(text, TextStyle(fontSize = androidx.compose.ui.unit.TextUnit(sizeSp, androidx.compose.ui.unit.TextUnitType.Sp), color = color))
        val left = when (align) {
            -1 -> x
            1 -> x - m.size.width
            else -> x - m.size.width / 2f
        }
        drawText(m, topLeft = Offset(left, y - m.size.height / 2f))
    }
}
