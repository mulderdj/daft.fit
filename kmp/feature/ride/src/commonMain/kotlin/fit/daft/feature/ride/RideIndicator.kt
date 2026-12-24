package fit.daft.feature.ride

import fit.daft.ui.charts.ChartMath
import fit.daft.training.history.RunPower
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fit.daft.domain.analytics.AnalyticsConstants
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.daftFocusRing
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The gauges of the Ride screens (Capacitor `ride-indicator.js`); [id] is the tile id without `ind-`. */
enum class IndicatorKind(val id: String) {
    POWER("power"), POWER_3S("power3s"), HR("hr"), CADENCE("cadence"), SPEED("speed"), WBAL("wbal"), GRADE("grade");

    companion object {
        fun ofTile(tileId: String): IndicatorKind? = entries.firstOrNull { "ind-${it.id}" == tileId }
    }
}

enum class IndicatorVariant(val id: String, val labelKey: String) {
    BAR("bar", "ride.variantBar"), ARC("arc", "ride.variantDial"), PILL("pill", "ride.variantMeter");

    fun next(): IndicatorVariant = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(id: String?): IndicatorVariant = entries.firstOrNull { it.id == id } ?: BAR
    }
}

/** The web palette's zone colours by name, as the index of the app's power zones. */
internal enum class GaugeColor(val zone: Int) { GRAY(1), BLUE(2), TEAL(3), GREEN(4), YELLOW(5), ORANGE(6), RED(7), MUTED(0) }

internal data class GaugeSegment(val from: Float, val to: Float, val color: GaugeColor)

/** What a gauge shows. [zone] and [sub] are text keys with their values; [zonePrefix] is not translated (Z4, W2). */
internal data class IndicatorReading(
    val labelKey: String,
    val value: String,
    val unit: String,
    val zoneKey: String,
    val zonePrefix: String = "",
    val subKey: String? = null,
    val subParams: Map<String, Any?> = emptyMap(),
    val subText: String = "",
    val color: GaugeColor,
    val ratio: Float,
    val target: Float? = null,
    val segments: List<GaugeSegment>,
)

private fun segments(bounds: List<Double>, colors: List<GaugeColor>): List<GaugeSegment> {
    val lo = bounds.first()
    val span = bounds.last() - lo
    return colors.mapIndexed { i, c -> GaugeSegment(((bounds[i] - lo) / span).toFloat(), ((bounds[i + 1] - lo) / span).toFloat(), c) }
}

private fun clamp01(v: Double): Float = v.coerceIn(0.0, 1.0).toFloat()

private val ZONE_COLORS = listOf(GaugeColor.GRAY, GaugeColor.BLUE, GaugeColor.TEAL, GaugeColor.GREEN, GaugeColor.YELLOW, GaugeColor.ORANGE, GaugeColor.RED)
/** A run's five zones take the hues of the five heart-rate zones, as on its activity page. */
private val RUN_ZONE_COLORS = listOf(GaugeColor.GRAY, GaugeColor.BLUE, GaugeColor.TEAL, GaugeColor.GREEN, GaugeColor.ORANGE)
internal val RUN_ZONE_KEYS = List(5) { "kmp.run.zone${it + 1}" }

/** Palette zone (1 to 7) of [watts]: against the FTP on a ride, the running threshold on a run; null when that isn't known. */
internal fun RideUiState.powerHue(watts: Double?): Int? = when {
    watts == null -> null
    !activityKind.isRun -> ChartMath.powerZoneFor(watts, ftp)
    else -> runThresholdPower?.let { RUN_ZONE_COLORS[RunPower.zoneIndex(watts, it.toDouble())].zone }
}

internal val POWER_ZONE_KEYS = listOf("ride.zoneRecovery", "ride.zoneEndurance", "ride.zoneTempo", "ride.zoneSweetSpot", "ride.zoneThreshold", "ride.zoneVo2Max", "ride.zoneAnaerobic")
private const val MAX_HR = 190.0

/** Port of `computeIndicator` (`src/views/ride-indicator.js`). */
internal fun indicatorReading(kind: IndicatorKind, s: RideUiState, units: DaftUnits): IndicatorReading = when (kind) {
    IndicatorKind.POWER, IndicatorKind.POWER_3S -> {
        val run = s.activityKind.isRun
        // A run without a threshold power has watts but no zone.
        val known = !run || s.runThresholdPower != null
        val ftp = (if (run) s.runThresholdPower?.toDouble() else s.ftp.takeIf { it > 0.0 }) ?: 200.0
        val p = (if (kind == IndicatorKind.POWER) s.power else s.power3s)?.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
        val zone = p?.let { if (run) RunPower.zoneIndex(it, ftp) else AnalyticsConstants.zoneIndex(it, ftp) } ?: 0
        val zoned = p != null && known
        val zoneColors = if (run) RUN_ZONE_COLORS else ZONE_COLORS
        val keys = if (run) RUN_ZONE_KEYS else POWER_ZONE_KEYS
        IndicatorReading(
            labelKey = if (kind == IndicatorKind.POWER) "ride.powerZone" else "ride.power3sZone",
            value = p?.roundToInt()?.toString() ?: "--",
            unit = "W",
            zoneKey = if (zoned) keys[zone] else if (p != null) "kmp.run.noThreshold" else "ride.idle",
            zonePrefix = if (zoned) "Z${zone + 1}" else "",
            subKey = if (!known) null else if (run) (if (p != null) "kmp.run.pctThreshold" else "kmp.run.thresholdW") else if (p != null) "ride.pctFtp" else "ride.ftpW",
            subParams = if (p != null) mapOf("pct" to (p / ftp * 100).roundToInt()) else mapOf("w" to ftp.roundToInt()),
            color = if (zoned) zoneColors[zone] else GaugeColor.MUTED,
            ratio = clamp01((p ?: 0.0) / (ftp * 1.4)),
            target = s.powerTarget.takeIf { it > 0.0 }?.let { clamp01(it / (ftp * 1.4)) },
            segments = segments(listOf(0.0) + (if (run) RunPower.TOPS else AnalyticsConstants.DEFAULT_PERCENTAGES).toList() + 1.4, zoneColors),
        )
    }
    IndicatorKind.HR -> {
        val hr = s.heartRate?.takeIf { it.isFinite() && it > 0.0 }
        val pct = (hr ?: 0.0) / MAX_HR
        val zone = listOf(0.60, 0.70, 0.80, 0.90).count { pct >= it }
        IndicatorReading(
            labelKey = "ride.hrZone",
            value = hr?.roundToInt()?.toString() ?: "--",
            unit = "bpm",
            zoneKey = if (hr != null) listOf("ride.zoneRecovery", "ride.zoneEndurance", "ride.zoneTempo", "ride.zoneThreshold", "ride.zoneVo2Max")[zone] else "ride.noHr",
            zonePrefix = if (hr != null) "Z${zone + 1}" else "",
            subKey = if (hr != null) "ride.pctMax" else "ride.maxHr",
            subParams = mapOf("pct" to (pct * 100).roundToInt(), "n" to MAX_HR.roundToInt()),
            color = if (hr != null) HR_COLORS[zone] else GaugeColor.MUTED,
            ratio = if (hr != null) clamp01((pct - 0.40) / 0.60) else 0f,
            segments = segments(listOf(0.40, 0.60, 0.70, 0.80, 0.90, 1.00), HR_COLORS),
        )
    }
    IndicatorKind.CADENCE -> {
        val cad = s.cadence?.takeIf { it.isFinite() && it > 0.0 }
        val zone = listOf(70.0, 80.0, 95.0, 105.0).count { (cad ?: 0.0) >= it }
        val target = s.cadenceTarget
        IndicatorReading(
            labelKey = "ride.cadence",
            value = cad?.roundToInt()?.toString() ?: "--",
            unit = if (s.activityKind.isRun) "spm" else "rpm",
            zoneKey = if (cad != null) listOf("ride.cadGrind", "ride.cadLow", "ride.cadOptimal", "ride.cadHigh", "ride.cadSpin")[zone] else "ride.idle",
            subKey = if (target != null) "ride.targetRpm" else "ride.cadOptimalRange",
            subParams = mapOf("n" to target?.roundToInt()),
            color = if (cad != null) CADENCE_COLORS[zone] else GaugeColor.MUTED,
            ratio = if (cad != null) clamp01((cad - 40.0) / 85.0) else 0f,
            target = target?.let { clamp01((it - 40.0) / 85.0) },
            segments = segments(listOf(40.0, 70.0, 80.0, 95.0, 105.0, 125.0), CADENCE_COLORS),
        )
    }
    IndicatorKind.SPEED -> {
        val mps = s.speedMps?.takeIf { it.isFinite() && it > 0.0 }
        val kmh = (mps ?: 0.0) * 3.6
        val zone = listOf(20.0, 30.0, 38.0, 46.0).count { kmh >= it }
        val max = if (units == DaftUnits.IMPERIAL) 38.0 else 60.0
        val shown = mps?.let { units.ofMps(it) }
        IndicatorReading(
            labelKey = "ride.speed",
            value = shown?.let(::formatOneDecimal) ?: "--",
            unit = units.speed,
            zoneKey = if (mps != null) listOf("ride.speedEasy", "ride.speedCruise", "ride.speedFast", "ride.speedAero", "ride.speedSprint")[zone] else "ride.speedStopped",
            subText = "0–${max.roundToInt()} ${units.speed}",
            color = if (mps != null) SPEED_COLORS[zone] else GaugeColor.MUTED,
            ratio = clamp01((shown ?: 0.0) / max),
            segments = segments(listOf(0.0, 20.0, 30.0, 38.0, 46.0, 60.0), SPEED_COLORS),
        )
    }
    IndicatorKind.WBAL -> {
        val wprime = s.summary?.wprime?.takeIf { it > 0.0 } ?: AnalyticsConstants.DEFAULT_WPRIME
        val wbal = (s.summary?.wbal ?: wprime).coerceIn(0.0, wprime)
        val pct = (wbal / wprime * 100).roundToInt()
        val zone = listOf(25, 50, 75).count { 100 - pct >= it }
        IndicatorReading(
            labelKey = "ride.wbal",
            value = pct.toString(),
            unit = "%",
            zoneKey = listOf("ride.wFresh", "ride.wModerate", "ride.wHeavy", "ride.wSevere")[zone],
            zonePrefix = "W${zone + 1}",
            subText = "${formatOneDecimal(wbal / 1000.0)} / ${formatOneDecimal(wprime / 1000.0)} kJ",
            color = WBAL_COLORS[3 - zone],
            ratio = clamp01(wbal / wprime),
            segments = segments(listOf(0.0, 25.0, 50.0, 75.0, 100.0), WBAL_COLORS),
        )
    }
    IndicatorKind.GRADE -> {
        val g = (s.gradePct ?: s.slopeTarget).takeIf { it.isFinite() } ?: 0.0
        val zone = if (g <= -3.0) 0 else 1 + listOf(1.0, 5.0, 9.0).count { g >= it }
        IndicatorReading(
            labelKey = "ride.grade",
            value = (if (g > 0) "+" else "") + formatOneDecimal(g),
            unit = "%",
            zoneKey = listOf("ride.gradeDescent", "ride.gradeFlat", "ride.gradeFalseFlat", "ride.gradeClimb", "ride.gradeSteep")[zone],
            subKey = "ride.slope",
            color = GRADE_COLORS[zone],
            ratio = clamp01((g + 10.0) / 25.0),
            target = 0.4f, // the 0 % mark
            segments = segments(listOf(-10.0, -3.0, 1.0, 5.0, 9.0, 15.0), GRADE_COLORS),
        )
    }
}

private val HR_COLORS = listOf(GaugeColor.GRAY, GaugeColor.BLUE, GaugeColor.TEAL, GaugeColor.YELLOW, GaugeColor.RED)
private val CADENCE_COLORS = listOf(GaugeColor.ORANGE, GaugeColor.YELLOW, GaugeColor.GREEN, GaugeColor.TEAL, GaugeColor.BLUE)
private val SPEED_COLORS = listOf(GaugeColor.GRAY, GaugeColor.BLUE, GaugeColor.TEAL, GaugeColor.GREEN, GaugeColor.ORANGE)
private val WBAL_COLORS = listOf(GaugeColor.RED, GaugeColor.ORANGE, GaugeColor.BLUE, GaugeColor.GREEN)
private val GRADE_COLORS = listOf(GaugeColor.BLUE, GaugeColor.GREEN, GaugeColor.TEAL, GaugeColor.YELLOW, GaugeColor.RED)

/** A gauge tile. A tap changes how it is drawn: bar, dial, meter. */
@Composable
internal fun RideIndicatorTile(kind: IndicatorKind, state: RideUiState, onIntent: (RideIntent) -> Unit, modifier: Modifier = Modifier) {
    val units = LocalDaftUnits.current
    val r = indicatorReading(kind, state, units)
    val variant = state.indicatorVariants[kind] ?: IndicatorVariant.BAR
    val colors = DaftThemeTokens.colors
    val zones = DaftThemeTokens.zones
    fun fill(c: GaugeColor): Color = if (c == GaugeColor.MUTED) colors.muted else zones.fillColor(c.zone)
    val textColor = if (r.color == GaugeColor.MUTED) colors.muted else zones.textColor(r.color.zone)
    val label = daftString(r.labelKey)
    val zone = listOf(r.zonePrefix, daftString(r.zoneKey)).filter { it.isNotEmpty() }.joinToString(" ")
    val sub = r.subKey?.let { daftString(it, r.subParams) } ?: r.subText
    val aria = daftString("ride.indicatorAria", mapOf("label" to label, "value" to r.value, "unit" to r.unit, "zone" to zone, "style" to daftString(variant.labelKey)))
    val hint = daftString("ride.indicatorTitle")
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val cycle = { onIntent(RideIntent.CycleIndicator(kind)) }
    Box(
        modifier
            .daftFocusRing(shape)
            .clip(shape)
            .background(colors.surface, shape)
            .clickable(onClick = cycle)
            .clearAndSetSemantics {
                contentDescription = aria
                role = Role.Button
                onClick(hint) { cycle(); true }
            }
            .padding(horizontal = DaftThemeTokens.spacing.s3, vertical = DaftThemeTokens.spacing.s1),
    ) {
        val value: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(r.value, style = DaftNumericStyles.tile(DaftThemeTokens.displayFont), color = textColor, maxLines = 1)
                Text(r.unit, style = MaterialTheme.typography.labelSmall, color = colors.muted, modifier = Modifier.padding(bottom = 5.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val roomy = maxHeight >= 78.dp
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, style = DaftNumericStyles.label(DaftThemeTokens.labelFont), color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (variant != IndicatorVariant.PILL) Text(zone, style = MaterialTheme.typography.labelSmall, color = textColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (variant == IndicatorVariant.ARC) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            val stroke = 7.dp.toPx()
                            // 220 degrees: the dial is as wide as 2 radii and 1.35 radii high.
                            val radius = min(size.width / 2f - stroke, (size.height - 1.5f * stroke) / 1.35f).coerceAtLeast(1f)
                            val c = Offset(size.width / 2f, stroke + radius)
                            val box = Size(radius * 2, radius * 2)
                            for (seg in r.segments) {
                                drawArc(fill(seg.color), 160f + seg.from * 220f, (seg.to - seg.from) * 220f, false, c - Offset(radius, radius), box, style = Stroke(stroke))
                            }
                            fun at(ratio: Float, rad: Float): Offset {
                                val a = (160f + ratio * 220f) * PI.toFloat() / 180f
                                return c + Offset(cos(a) * rad, sin(a) * rad)
                            }
                            r.target?.let { drawLine(colors.ink, at(it, radius - stroke), at(it, radius + stroke), 2.dp.toPx()) }
                            drawCircle(colors.surface, 7.dp.toPx(), at(r.ratio, radius))
                            drawCircle(fill(r.color), 5.dp.toPx(), at(r.ratio, radius))
                        }
                        value()
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
                        value()
                        Text(
                            if (variant == IndicatorVariant.PILL) zone else sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (variant == IndicatorVariant.PILL) textColor else colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 5.dp, start = 4.dp),
                        )
                    }
                    Canvas(Modifier.fillMaxWidth().height(if (roomy) 14.dp else 10.dp).padding(bottom = 2.dp)) {
                        val h = if (variant == IndicatorVariant.BAR) size.height * 0.6f else size.height * 0.45f
                        val y = (size.height - h) / 2f
                        val round = CornerRadius(h / 2f)
                        if (variant == IndicatorVariant.BAR) {
                            val gap = 1.dp.toPx()
                            for (seg in r.segments) {
                                drawRect(fill(seg.color), Offset(seg.from * size.width, y), Size((seg.to - seg.from) * size.width - gap, h))
                            }
                            val x = (r.ratio * size.width).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
                            drawLine(colors.surface, Offset(x, 0f), Offset(x, size.height), 6.dp.toPx(), StrokeCap.Round)
                            drawLine(colors.ink, Offset(x, 0f), Offset(x, size.height), 3.dp.toPx(), StrokeCap.Round)
                        } else {
                            drawRoundRect(colors.line, Offset(0f, y), Size(size.width, h), round)
                            drawRoundRect(fill(r.color), Offset(0f, y), Size(size.width * r.ratio, h), round)
                        }
                        r.target?.let {
                            val x = it * size.width
                            drawLine(colors.accent, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
                        }
                    }
                }
            }
        }
    }
}

internal fun formatOneDecimal(v: Double): String {
    val scaled = (v * 10.0).roundToInt()
    val a = abs(scaled)
    return "${if (scaled < 0) "-" else ""}${a / 10}.${a % 10}"
}
