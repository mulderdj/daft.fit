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
    /** Its group in Add a tile (`tile.cat.<category>`). */
    val category: String = "other",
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
    /** The screens of a run (the Ride tab while a run is picked); null in layouts saved before runs had their own. */
    val runCompact: List<RideScreenConfig>? = null,
    val runMedium: List<RideScreenConfig>? = null,
    val runExpanded: List<RideScreenConfig>? = null,
)

object RideTileCatalog {
    /** 3: tiles stand on a real grid; before, every tile in a row was as high as the highest and the row was filled. */
    const val LAYOUT_VERSION: Int = 3
    const val GRID_COLS: Int = 12
    const val MAX_ROW_SPAN: Int = 6
    const val MAX_SCREENS: Int = 8

    private val ALL_SIZES = listOf(RideTileSize.SMALL, RideTileSize.WIDE, RideTileSize.LARGE)
    private val VISUAL_SIZES = listOf(RideTileSize.WIDE, RideTileSize.LARGE)

    val TILES: List<RideTileDef> = listOf(
        RideTileDef("power", "tile.power.name", "Power", "W", ALL_SIZES, RideTileSize.WIDE, minW = 3, category = "power", maxH = 4),
        RideTileDef("power-3s", "tile.power-3s.name", "3s Power", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-10s", "kmp.ride.power10s", "Power 10s", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-30s", "kmp.ride.power30s", "Power 30s", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-lap", "tile.power-lap.name", "Lap Power", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-avg", "tile.power-avg.name", "Power Lap / Avg", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-np", "tile.power-np.name", "Normalized Power", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-max", "tile.power-max.name", "Max Power", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("power-wkg", "tile.power-wkg.name", "W/kg", "W/kg", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("target", "tile.target.name", "Target", "W", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "power"),
        RideTileDef("heart-rate", "tile.heart-rate.name", "Heart Rate", "bpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "hr"),
        RideTileDef("hr-avg", "tile.hr-avg.name", "Avg HR", "bpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "hr"),
        RideTileDef("hr-lap", "tile.hr-lap.name", "Lap HR", "bpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "hr"),
        RideTileDef("hr-max", "tile.hr-max.name", "Max HR", "bpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "hr"),
        RideTileDef("cadence", "tile.cadence.name", "Cadence", "rpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "cadence"),
        RideTileDef("cadence-avg", "tile.cadence-avg.name", "Avg Cadence", "rpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "cadence"),
        RideTileDef("cadence-lap", "tile.cadence-lap.name", "Lap Cadence", "rpm", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "cadence"),
        RideTileDef("speed", "tile.speed.name", "Speed", "km/h", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("speed-avg", "tile.speed-avg.name", "Avg Speed", "km/h", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("pace", "tile.pace.name", "Pace", "/km", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("pace-avg", "tile.pace-avg.name", "Avg Pace", "/km", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("pace-lap", "tile.pace-lap.name", "Lap Pace", "/km", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("pace-gap", "tile.pace-gap.name", "GAP", "/km", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("distance", "tile.distance.name", "Distance", "km", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("partner-gap", "tile.partner-gap.name", "Virtual partner", "s", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("route-left", "tile.route-left.name", "Route left", "km", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("slope", "tile.slope.name", "Slope", "%", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "speed"),
        RideTileDef("ascent", "tile.ascent.name", "Ascent", "m", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "climbing"),
        RideTileDef("route-climb", "tile.route-climb.name", "Route climbing", "m", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "climbing"),
        RideTileDef("climb-left", "tile.climb-left.name", "Climbing left", "m", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "climbing"),
        RideTileDef("vam", "tile.vam.name", "VAM", "m/h", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "climbing"),
        RideTileDef("vam-3s", "tile.vam-3s.name", "VAM 3s", "m/h", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "climbing"),
        RideTileDef("interval-time", "tile.interval-time.name", "Interval Time", "", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("elapsed-time", "tile.elapsed-time.name", "Elapsed Time", "", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("lap-time", "rideSvc.lap", "Lap Time", "", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("tss", "tile.tss.name", "TSS", "", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("if", "tile.if.name", "IF", "", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("kj", "tile.kj.name", "Work (kJ)", "kJ", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("fuelling", "tile.fuelling.name", "Carbs", "g", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "time"),
        RideTileDef("smo2", "tile.smo2.name", "SmO2", "%", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "sensors"),
        RideTileDef("thb", "tile.thb.name", "THb", "g/dL", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "sensors"),
        RideTileDef("core-body-temperature", "tile.core-body-temperature.name", "Core", "°C", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "sensors"),
        RideTileDef("skin-temperature", "tile.skin-temperature.name", "Skin", "°C", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "sensors"),
        RideTileDef("wbal", "kmp.ride.wBal", "W'bal", "kJ", ALL_SIZES, RideTileSize.SMALL, minW = 3, category = "sensors"),
        RideTileDef("ind-power", "tile.ind-power.name", "Power Zone", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("ind-power3s", "tile.ind-power3s.name", "3s Power Zone", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("ind-hr", "tile.ind-hr.name", "HR Zone", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("ind-cadence", "tile.ind-cadence.name", "Cadence Gauge", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("ind-speed", "tile.ind-speed.name", "Speed Gauge", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("ind-wbal", "tile.ind-wbal.name", "W′ Balance", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("ind-grade", "tile.ind-grade.name", "Grade Gauge", "", ALL_SIZES, RideTileSize.WIDE, minW = 4, category = "indicators", maxH = 3),
        RideTileDef("chart", "tile.chart.name", "Live chart", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = MAX_ROW_SPAN, minWLarge = 5, isVisual = true, category = "graphs"),
        RideTileDef("workout", "tile.workout.name", "Workout", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = MAX_ROW_SPAN, minWLarge = 4, isVisual = true, category = "graphs"),
        RideTileDef("stats", "tile.stats.name", "Statistics", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = MAX_ROW_SPAN, category = "graphs"),
        RideTileDef("map", "tile.map.name", "Map", "", VISUAL_SIZES, RideTileSize.LARGE, minW = 6, minH = 2, maxH = MAX_ROW_SPAN, minWLarge = 5, isVisual = true, category = "graphs"),
        // Optional: in no default layout; the rider adds it in Edit layout.
        RideTileDef("trainer", "sensor.trainer", "Trainer", "", VISUAL_SIZES, RideTileSize.WIDE, minW = 6, minH = 1, maxH = 2, category = "graphs"),
    )

    /** The groups of Add a tile, in the order of the web app (`tile.cat.<id>`). */
    val CATEGORIES: List<String> = TILES.map { it.category }.distinct()

    /** Tile ids of earlier versions of this app, and the web app's id they became. */
    private val RENAMED = mapOf("np" to "power-np", "partner" to "partner-gap", "grade" to "slope", "core-temp" to "core-body-temperature")

    private val BY_ID: Map<String, RideTileDef> = TILES.associateBy { it.id }

    fun find(id: String): RideTileDef? = BY_ID[RENAMED[id] ?: id]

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

    /** Tiles of a layout from before version 3, with the widths and heights they were drawn with. */
    fun asDrawnInRows(tiles: List<RideTilePlacement>, sizeClass: DaftWindowSizeClass): List<RideTilePlacement> {
        val rows = ArrayList<MutableList<RideTilePlacement>>()
        for (t in tiles) {
            val row = rows.lastOrNull()?.takeIf { r -> r.sumOf { effectiveCols(it, sizeClass) } + effectiveCols(t, sizeClass) <= GRID_COLS }
            if (row != null) row += t else rows += mutableListOf(t)
        }
        return rows.flatMap { row ->
            val high = row.maxOf { effectiveRows(it, sizeClass) }
            val total = row.sumOf { effectiveCols(it, sizeClass) }
            var before = 0
            var end = 0
            row.map { t ->
                before += effectiveCols(t, sizeClass)
                val to = (before * GRID_COLS / total.toDouble()).roundToInt()
                val (w, h) = clampSpan(t.id, to - end, high, sizeClass)
                end = to
                t.copy(w = w, h = h)
            }
        }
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
                t("target", w = 6),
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
                t("target", w = 6),
                t("heart-rate", w = 6),
                t("cadence", w = 6),
                t("chart", RideTileSize.LARGE),
            ),
        ),
    )

    private val RUN_BIG = listOf("pace", "heart-rate", "distance", "elapsed-time")

    /** A run's screens: the ride's, with pace in the place of power and speed. */
    fun defaultRunScreens(sizeClass: DaftWindowSizeClass): List<RideScreenConfig> {
        val chart = when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> listOf(t("pace", RideTileSize.WIDE), t("pace-lap", w = 6), t("chart"), t("workout"))
            DaftWindowSizeClass.MEDIUM -> listOf(t("pace", RideTileSize.SMALL, w = 4, h = 2), t("chart", RideTileSize.WIDE, w = 8, h = 2), t("workout"))
            DaftWindowSizeClass.EXPANDED -> listOf(t("pace", RideTileSize.WIDE), t("pace-lap", w = 6), t("heart-rate", w = 6), t("cadence", w = 6), t("chart"))
        }
        val big = if (sizeClass == DaftWindowSizeClass.COMPACT) {
            RUN_BIG.map { t(it, RideTileSize.LARGE) }
        } else {
            RUN_BIG.map { t(it, RideTileSize.WIDE, w = 6, h = 2) }
        }
        val first = defaultScreensFor(sizeClass).first().tiles.filterNot { it.id == "stats" }.map {
            when (it.id) {
                "power" -> it.copy(id = "pace")
                "speed" -> it.copy(id = "pace-avg")
                else -> it
            }
        }
        return listOf(
            RideScreenConfig("run", "Run", first),
            RideScreenConfig("big", "Big numbers", big),
            RideScreenConfig("chart", "Chart", chart),
        )
    }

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
