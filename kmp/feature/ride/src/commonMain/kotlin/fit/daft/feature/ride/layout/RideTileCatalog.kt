package fit.daft.feature.ride.layout

import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * Ride screen tile sizes and 12-column responsive grid catalog ported from `src/layout/tiles.js`.
 */
enum class RideTileSize(val wireName: String, val defaultCols: Int, val defaultRows: Int) {
    SMALL("small", 4, 1),
    WIDE("wide", 6, 1),
    LARGE("large", 12, 2);

    fun next(allowed: List<RideTileSize>): RideTileSize {
        if (allowed.isEmpty()) return this
        val idx = allowed.indexOf(this)
        return allowed[(idx + 1).mod(allowed.size)]
    }

    companion object {
        fun fromWire(value: String?): RideTileSize? =
            entries.firstOrNull { it.wireName == value }
    }
}

data class TileSpanBounds(
    val minW: Int,
    val maxW: Int,
    val minH: Int,
    val maxH: Int,
)

data class RideTileDef(
    val id: String,
    val labelKey: String,
    val fallbackLabel: String,
    val unit: String = "",
    val sizes: List<RideTileSize> = listOf(RideTileSize.SMALL, RideTileSize.WIDE, RideTileSize.LARGE),
    val defaultSize: RideTileSize = RideTileSize.SMALL,
    val minW: Int = 3,
    val maxW: Int = RideTileCatalog.GRID_COLS,
    val minH: Int = 1,
    val maxH: Int = RideTileCatalog.MAX_ROW_SPAN,
    val minWLarge: Int? = null,
    val isVisual: Boolean = false,
)

@Serializable
data class RideTilePlacement(
    val id: String,
    val size: String,
    val w: Int? = null,
    val h: Int? = null,
)

@Serializable
data class RideScreenConfig(
    val id: String,
    val name: String,
    val tiles: List<RideTilePlacement>,
)

@Serializable
data class RideLayoutsDocument(
    val version: Int = RideTileCatalog.LAYOUT_VERSION,
    val compact: List<RideScreenConfig>,
    val medium: List<RideScreenConfig>,
    val expanded: List<RideScreenConfig>,
)

object RideTileCatalog {
    const val LAYOUT_VERSION: Int = 2
    const val GRID_COLS: Int = 12
    const val MAX_ROW_SPAN: Int = 4
    const val MAX_SCREENS: Int = 6

    private val ALL_SIZES = listOf(RideTileSize.SMALL, RideTileSize.WIDE, RideTileSize.LARGE)
    private val VISUAL_SIZES = listOf(RideTileSize.WIDE, RideTileSize.LARGE)

    val TILES: List<RideTileDef> = listOf(
        RideTileDef("power", "metric.power", "Power", "W", ALL_SIZES, RideTileSize.WIDE, minW = 3, minH = 1, maxH = 3),
        RideTileDef("power-3s", "metric.power3s", "Power 3s", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("power-10s", "metric.power10s", "Power 10s", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("power-30s", "metric.power30s", "Power 30s", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("np", "metric.np", "NP", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("heart-rate", "metric.hr", "Heart Rate", "bpm", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("cadence", "metric.cadence", "Cadence", "rpm", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("speed", "metric.speed", "Speed", "km/h", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("distance", "metric.distance", "Distance", "km", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("elapsed-time", "metric.elapsed", "Elapsed", "", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("lap-time", "metric.lap", "Lap Time", "", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("interval-time", "metric.interval", "Interval", "", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("target", "metric.target", "Target", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("wbal", "metric.wbal", "W'bal", "kJ", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("tss", "metric.tss", "TSS", "", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("if", "metric.if", "IF", "", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("grade", "metric.grade", "Grade", "%", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("smo2", "metric.smo2", "SmO2", "%", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("core-temp", "metric.coreTemp", "Core Temp", "°C", ALL_SIZES, RideTileSize.SMALL, minW = 3),
        RideTileDef("fuelling", "metric.fuelling", "Fuelling", "g/h", ALL_SIZES, RideTileSize.SMALL, minW = 4),
        // Optional: in no default layout; the rider adds it in Edit layout.
        RideTileDef("trainer", "sensor.trainer", "Trainer", "", VISUAL_SIZES, RideTileSize.WIDE, minW = 6, minH = 1, maxH = 2),
        RideTileDef("partner", "metric.partner", "Partner", "s", ALL_SIZES, RideTileSize.SMALL, minW = 4),
        RideTileDef("stats", "metric.stats", "Session Stats", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 1, maxH = 3),
        RideTileDef("chart", "metric.chart", "Live Chart", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = 4, minWLarge = 5, isVisual = true),
        RideTileDef("workout", "metric.workout", "Workout", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = 4, minWLarge = 4, isVisual = true),
        RideTileDef("map", "metric.map", "Route Map", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = 4, minWLarge = 5, isVisual = true),
    )

    private val BY_ID: Map<String, RideTileDef> = TILES.associateBy { it.id }

    fun find(id: String): RideTileDef? = BY_ID[id]

    fun boundsFor(id: String, sizeClass: DaftWindowSizeClass = DaftWindowSizeClass.COMPACT): TileSpanBounds {
        val def = BY_ID[id] ?: return TileSpanBounds(minW = 2, maxW = GRID_COLS, minH = 1, maxH = MAX_ROW_SPAN)
        val minW = if (sizeClass == DaftWindowSizeClass.EXPANDED && def.minWLarge != null) {
            def.minWLarge
        } else {
            def.minW
        }
        return TileSpanBounds(minW = minW, maxW = def.maxW, minH = def.minH, maxH = def.maxH)
    }

    fun clampSpan(
        id: String,
        w: Int?,
        h: Int?,
        sizeClass: DaftWindowSizeClass = DaftWindowSizeClass.COMPACT,
        maxCols: Int = GRID_COLS,
    ): Pair<Int, Int> {
        val b = boundsFor(id, sizeClass)
        val effMaxW = b.maxW.coerceAtMost(maxCols).coerceAtLeast(1)
        val effMinW = b.minW.coerceAtMost(effMaxW)
        val cw = (w ?: effMinW).toDouble().roundToInt().coerceIn(effMinW, effMaxW)
        val ch = (h ?: b.minH).toDouble().roundToInt().coerceIn(b.minH, b.maxH)
        return cw to ch
    }

    fun effectiveCols(placement: RideTilePlacement, sizeClass: DaftWindowSizeClass): Int {
        val raw = placement.w ?: RideTileSize.fromWire(placement.size)?.defaultCols ?: 4
        return clampSpan(placement.id, raw, placement.h, sizeClass).first
    }

    fun effectiveRows(placement: RideTilePlacement, sizeClass: DaftWindowSizeClass): Int {
        val raw = placement.h ?: RideTileSize.fromWire(placement.size)?.defaultRows ?: 1
        return clampSpan(placement.id, placement.w, raw, sizeClass).second
    }

    private fun t(id: String, size: RideTileSize? = null, w: Int? = null, h: Int? = null): RideTilePlacement {
        val def = BY_ID[id]
        val resolvedSize = size ?: def?.defaultSize ?: RideTileSize.SMALL
        return RideTilePlacement(id = id, size = resolvedSize.wireName, w = w, h = h)
    }

    fun defaultCompactScreens(): List<RideScreenConfig> = listOf(
        RideScreenConfig(
            id = "ride",
            name = "Ride",
            tiles = listOf(
                t("power", RideTileSize.WIDE, w = 8, h = 2),
                t("target", RideTileSize.SMALL, w = 4, h = 1),
                t("interval-time", RideTileSize.SMALL, w = 4, h = 1),
                t("heart-rate", RideTileSize.SMALL, w = 4),
                t("cadence", RideTileSize.SMALL, w = 4),
                t("elapsed-time", RideTileSize.SMALL, w = 4),
                t("speed", RideTileSize.SMALL, w = 6),
                t("distance", RideTileSize.SMALL, w = 6),
                t("chart", RideTileSize.LARGE, w = 12, h = 2),
            ),
        ),
        RideScreenConfig(
            id = "big",
            name = "Big numbers",
            tiles = listOf("power", "heart-rate", "cadence", "interval-time").map { t(it, RideTileSize.LARGE) },
        ),
        RideScreenConfig(
            id = "chart",
            name = "Chart",
            tiles = listOf(
                t("power", RideTileSize.WIDE),
                t("target"),
                t("chart", RideTileSize.LARGE),
                t("workout", RideTileSize.LARGE),
                t("stats", RideTileSize.LARGE),
            ),
        ),
    )

    fun defaultMediumScreens(): List<RideScreenConfig> = listOf(
        RideScreenConfig(
            id = "ride",
            name = "Ride",
            tiles = listOf(
                t("power", RideTileSize.WIDE, w = 6, h = 2),
                t("target", RideTileSize.SMALL, w = 3, h = 1),
                t("heart-rate", RideTileSize.SMALL, w = 3, h = 1),
                t("cadence", RideTileSize.SMALL, w = 3, h = 1),
                t("interval-time", RideTileSize.SMALL, w = 3, h = 1),
                t("elapsed-time", RideTileSize.SMALL, w = 3, h = 1),
                t("speed", RideTileSize.SMALL, w = 3, h = 1),
                t("chart", RideTileSize.WIDE, w = 6, h = 2),
                t("distance", RideTileSize.SMALL, w = 6, h = 1),
            ),
        ),
        RideScreenConfig(
            id = "big",
            name = "Big numbers",
            tiles = listOf("power", "heart-rate", "cadence", "interval-time").map { t(it, RideTileSize.WIDE, w = 6, h = 2) },
        ),
        RideScreenConfig(
            id = "chart",
            name = "Chart",
            tiles = listOf(
                t("power", RideTileSize.SMALL, w = 4, h = 2),
                t("chart", RideTileSize.WIDE, w = 8, h = 2),
                t("workout", RideTileSize.LARGE),
                t("stats", RideTileSize.LARGE),
            ),
        ),
    )

    fun defaultExpandedScreens(): List<RideScreenConfig> = listOf(
        RideScreenConfig(
            id = "ride",
            name = "Ride",
            tiles = listOf(
                t("power", RideTileSize.WIDE, w = 6, h = 2),
                t("target", RideTileSize.SMALL, w = 3, h = 1),
                t("interval-time", RideTileSize.SMALL, w = 3, h = 1),
                t("heart-rate", RideTileSize.SMALL, w = 3, h = 1),
                t("cadence", RideTileSize.SMALL, w = 3, h = 1),
                t("elapsed-time", RideTileSize.SMALL, w = 4, h = 1),
                t("speed", RideTileSize.SMALL, w = 4, h = 1),
                t("distance", RideTileSize.SMALL, w = 4, h = 1),
                t("chart", RideTileSize.WIDE, w = 7, h = 3),
                t("workout", RideTileSize.WIDE, w = 5, h = 3),
                t("stats", RideTileSize.LARGE),
            ),
        ),
        RideScreenConfig(
            id = "big",
            name = "Big numbers",
            tiles = listOf("power", "heart-rate", "cadence", "interval-time").map { t(it, RideTileSize.WIDE, w = 6, h = 2) },
        ),
        RideScreenConfig(
            id = "chart",
            name = "Chart",
            tiles = listOf(
                t("power", RideTileSize.WIDE),
                t("target"),
                t("heart-rate"),
                t("cadence"),
                t("chart", RideTileSize.LARGE),
            ),
        ),
    )

    fun defaultScreensFor(sizeClass: DaftWindowSizeClass): List<RideScreenConfig> = when (sizeClass) {
        DaftWindowSizeClass.COMPACT -> defaultCompactScreens()
        DaftWindowSizeClass.MEDIUM -> defaultMediumScreens()
        DaftWindowSizeClass.EXPANDED -> defaultExpandedScreens()
    }

    fun defaultDocument(): RideLayoutsDocument = RideLayoutsDocument(
        version = LAYOUT_VERSION,
        compact = defaultCompactScreens(),
        medium = defaultMediumScreens(),
        expanded = defaultExpandedScreens(),
    )
}
