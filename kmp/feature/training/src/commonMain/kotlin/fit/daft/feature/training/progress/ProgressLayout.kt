package fit.daft.feature.training.progress

import fit.daft.training.history.KeyValueStore
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.DaftWindowSizeClass
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import fit.daft.ui.designsystem.tiles.GridTile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A Progress card: its topics and sport, and its width before the rider changes it. */
enum class ProgressCardDef(val id: String, val titleKey: String, val topics: Set<ProgressTopic>, val sport: String, val size: String) {
    FORM("form", "training.form", setOf(ProgressTopic.LOAD), "all", "narrow"),
    HEALTH("health", "training.health", setOf(ProgressTopic.HEALTH), "", "full"),
    VOLUME("volume", "training.weeklyVolume", setOf(ProgressTopic.LOAD, ProgressTopic.CYCLING, ProgressTopic.RUNNING), "all", "narrow"),
    CURVE("curve", "training.powerCurve", setOf(ProgressTopic.CYCLING), "cycling", "wide"),
    MODEL("model", "training.cpWprime", setOf(ProgressTopic.CYCLING), "cycling", "narrow"),
    PROFILE("profile", "training.powerProfile", setOf(ProgressTopic.CYCLING), "cycling", "narrow"),
    CP_TREND("cp-trend", "training.cpTrend", setOf(ProgressTopic.CYCLING), "cycling", "wide"),
    ZONES("zones", "analysis.timeInZones", setOf(ProgressTopic.CYCLING), "cycling", "wide"),
    FTP("ftp", "training.ftpTrend", setOf(ProgressTopic.CYCLING), "cycling", "wide"),
    EFFICIENCY("efficiency", "training.aerobicEfficiency", setOf(ProgressTopic.CYCLING), "cycling", "full"),
    READINESS_PERF("readiness-perf", "training.readinessPerformance", setOf(ProgressTopic.HEALTH, ProgressTopic.CYCLING), "cycling", "narrow"),
    DECOUPLING("decoupling", "training.aerobicDecoupling", setOf(ProgressTopic.CYCLING), "cycling", "wide"),
    COMPLIANCE("compliance", "training.planCompliance", setOf(ProgressTopic.LOAD), "all", "narrow"),
    DURABILITY("durability", "training.durability", setOf(ProgressTopic.CYCLING), "cycling", "full"),
    WEIGHT("weight", "training.weightWkg", setOf(ProgressTopic.HEALTH, ProgressTopic.CYCLING), "cycling", "narrow"),
    RUNNING("running", "training.running", setOf(ProgressTopic.RUNNING), "running", "wide"),
    RUN_FITNESS("run-fitness", "training.runningFitness", setOf(ProgressTopic.RUNNING), "running", "wide"),
    PACE_CURVE("pace-curve", "training.paceCurve", setOf(ProgressTopic.RUNNING), "running", "narrow"),
    RUN_EFFICIENCY("run-efficiency", "training.runningEfficiency", setOf(ProgressTopic.RUNNING), "running", "wide"),
    RUN_LOAD("run-load", "training.runningLoad", setOf(ProgressTopic.RUNNING, ProgressTopic.LOAD), "running", "narrow"),
    RUN_FORM("run-form", "training.runningForm", setOf(ProgressTopic.RUNNING), "running", "wide"),
    PBS("pbs", "pb.title", setOf(ProgressTopic.CYCLING, ProgressTopic.RUNNING), "all", "wide");

    fun shows(topic: ProgressTopic, sports: SportsChoice): Boolean =
        (topic == ProgressTopic.ALL || topic in topics) && (sport != "cycling" || sports.cycling) && (sport != "running" || sports.running)

    companion object {
        fun of(id: String): ProgressCardDef? = entries.firstOrNull { it.id == id }
    }
}

/** Progress topics, in the Capacitor order. */
enum class ProgressTopic(val key: String) {
    ALL("training.topicAll"),
    CYCLING("training.topicCycling"),
    RUNNING("training.topicRunning"),
    LOAD("training.topicLoad"),
    HEALTH("training.topicHealth"),
}

/** Where a card stands in the rider's layout; [size] is `narrow`, `wide` or `full`, [h] its rows (none: as high as what is in it). */
@Serializable
data class CardPlacement(val id: String, val size: String, val hidden: Boolean = false, val h: Int? = null)

@Serializable
private data class ProgressLayouts(val phone: List<CardPlacement>? = null, val landscape: List<CardPlacement>? = null, val large: List<CardPlacement>? = null)

/** The rows a card needs with its charts at their usual height, and at their lowest. */
internal data class CardRows(val usual: Int, val least: Int)

/** The rider's Progress cards per kind of screen: their order, sizes and which are left out. */
class ProgressLayoutStore(private val kv: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _layouts = MutableStateFlow(load())
    val layouts: StateFlow<Map<DaftWindowSizeClass, List<CardPlacement>>> = _layouts.asStateFlow()

    /** What every card needed when it was last drawn, by its name and width: the page stands right at once when it is opened again. */
    internal val needs = mutableStateMapOf<Pair<String, Int>, CardRows>()

    fun save(sizeClass: DaftWindowSizeClass, cards: List<CardPlacement>) {
        _layouts.value = _layouts.value + (sizeClass to clean(cards, sizeClass))
        fun changed(c: DaftWindowSizeClass) = _layouts.value.getValue(c).takeIf { it != defaults(c) }
        kv.putString(
            KEY,
            json.encodeToString(
                ProgressLayouts.serializer(),
                ProgressLayouts(changed(DaftWindowSizeClass.COMPACT), changed(DaftWindowSizeClass.MEDIUM), changed(DaftWindowSizeClass.EXPANDED)),
            ),
        )
    }

    private fun load(): Map<DaftWindowSizeClass, List<CardPlacement>> {
        val saved = kv.getString(KEY)?.let { runCatching { json.decodeFromString(ProgressLayouts.serializer(), it) }.getOrNull() }
        return mapOf(
            DaftWindowSizeClass.COMPACT to clean(saved?.phone, DaftWindowSizeClass.COMPACT),
            DaftWindowSizeClass.MEDIUM to clean(saved?.landscape, DaftWindowSizeClass.MEDIUM),
            DaftWindowSizeClass.EXPANDED to clean(saved?.large, DaftWindowSizeClass.EXPANDED),
        )
    }

    companion object {
        const val KEY = "daft.layout.progress"

        /** The highest a card can be. */
        const val MAX_ROWS = 40
        val SIZES = listOf("narrow", "wide", "full")

        fun defaults(sizeClass: DaftWindowSizeClass): List<CardPlacement> = ProgressCardDef.entries.map {
            CardPlacement(
                it.id,
                when (sizeClass) {
                    DaftWindowSizeClass.COMPACT -> "full"
                    DaftWindowSizeClass.MEDIUM -> if (it.size == "narrow") "wide" else it.size
                    DaftWindowSizeClass.EXPANDED -> it.size
                },
            )
        }

        /** Known cards once each; one that an update adds comes in at its usual place. */
        internal fun clean(saved: List<CardPlacement>?, sizeClass: DaftWindowSizeClass): List<CardPlacement> {
            val defaults = defaults(sizeClass)
            if (saved == null) return defaults
            val out = saved.filter { ProgressCardDef.of(it.id) != null }.distinctBy { it.id }
                .map { if (it.size in SIZES) it else it.copy(size = "full") }
                .map { c -> c.copy(h = c.h?.coerceIn(1, MAX_ROWS)) }.toMutableList()
            defaults.forEachIndexed { i, d -> if (out.none { it.id == d.id }) out.add(minOf(i, out.size), d) }
            return out
        }

        /** How many of 12 columns a size takes (web: widthFor). */
        fun columns(size: String, sizeClass: DaftWindowSizeClass): Int = when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> if (size == "narrow") 6 else 12
            DaftWindowSizeClass.MEDIUM -> if (size == "full") 12 else 6
            DaftWindowSizeClass.EXPANDED -> when (size) { "full" -> 12; "wide" -> 8; else -> 4 }
        }

        /** The columns a page [widthDp] wide has room for (web: gridColsFor). */
        fun gridColumns(widthDp: Float, sizeClass: DaftWindowSizeClass): Int =
            if (sizeClass != DaftWindowSizeClass.EXPANDED || widthDp >= 1080) 12 else if (widthDp >= 720) 8 else 4

        /** The width that is [w] of [cols] columns wide; [now] when that is as wide. */
        internal fun sizeFor(w: Int, now: String, sizeClass: DaftWindowSizeClass, cols: Int): String {
            fun wide(size: String) = minOf(columns(size, sizeClass), cols)
            return if (wide(now) == w) now else SIZES.lastOrNull { wide(it) == w } ?: now
        }

        /**
         * [cards] after an edit: those that were [offered] now show as in [tiles], the rest stays where it was.
         * A card that is as high as [before] keeps following what is in it.
         */
        internal fun arranged(cards: List<CardPlacement>, tiles: List<GridTile>, sizeClass: DaftWindowSizeClass, cols: Int, before: (String) -> Int, offered: (CardPlacement) -> Boolean): List<CardPlacement> {
            val byId = cards.associateBy { it.id }
            val next = ArrayDeque(tiles.mapNotNull { t -> byId[t.id]?.let { it.copy(size = sizeFor(t.w, it.size, sizeClass, cols), hidden = false, h = if (t.h == before(t.id)) it.h else t.h) } })
            val shown = next.map { it.id }.toSet()
            return cards.map { c -> if (c.id in shown) next.removeFirst() else if (offered(c)) c.copy(hidden = true) else c }
        }
    }
}
