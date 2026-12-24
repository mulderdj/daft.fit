package fit.daft.feature.training.progress

import fit.daft.training.history.KeyValueStore
import fit.daft.domain.model.SportsChoice
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/** Where a card stands in the rider's layout; [size] is `narrow`, `wide` or `full`. */
@Serializable
data class CardPlacement(val id: String, val size: String, val hidden: Boolean = false)

@Serializable
private data class ProgressLayouts(val phone: List<CardPlacement>? = null, val landscape: List<CardPlacement>? = null, val large: List<CardPlacement>? = null)

/** The rider's Progress cards per kind of screen: their order, widths and which are left out. */
class ProgressLayoutStore(private val kv: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _layouts = MutableStateFlow(load())
    val layouts: StateFlow<Map<DaftWindowSizeClass, List<CardPlacement>>> = _layouts.asStateFlow()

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
                .map { if (it.size in SIZES) it else it.copy(size = "full") }.toMutableList()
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

        /** The cards in rows of [cols] columns, each with the columns it takes; a later card fills a gap it fits in, as on the web. */
        fun rows(cards: List<CardPlacement>, sizeClass: DaftWindowSizeClass, cols: Int): List<List<Pair<CardPlacement, Int>>> {
            val out = ArrayList<MutableList<Pair<CardPlacement, Int>>>()
            for (c in cards) {
                val w = minOf(columns(c.size, sizeClass), cols)
                val row = out.firstOrNull { r -> r.sumOf { it.second } + w <= cols } ?: ArrayList<Pair<CardPlacement, Int>>().also(out::add)
                row.add(c to w)
            }
            return out
        }
    }
}

/** An edit of one layout, with undo and redo. */
internal data class LayoutDraft(
    val now: List<CardPlacement>,
    private val past: List<List<CardPlacement>> = emptyList(),
    private val future: List<List<CardPlacement>> = emptyList(),
) {
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun to(next: List<CardPlacement>) = if (next == now) this else LayoutDraft(next, (past + listOf(now)).takeLast(40))
    fun undo() = if (canUndo) LayoutDraft(past.last(), past.dropLast(1), future + listOf(now)) else this
    fun redo() = if (canRedo) LayoutDraft(future.last(), past + listOf(now), future.dropLast(1)) else this

    fun size(id: String, size: String) = to(now.map { if (it.id == id) it.copy(size = size) else it })
    fun hide(id: String) = to(now.map { if (it.id == id) it.copy(hidden = true) else it })

    /** A card comes back at the end of what shows. */
    fun add(id: String) = now.firstOrNull { it.id == id }?.let { c -> to(now - c + c.copy(hidden = false)) } ?: this

    /** Puts [id] at the place of [target], both among the cards that show. */
    fun move(id: String, target: String): LayoutDraft {
        val card = now.firstOrNull { it.id == id } ?: return this
        val from = now.indexOf(card)
        val at = now.indexOfFirst { it.id == target }
        if (at < 0 || at == from) return this
        return to(now.toMutableList().apply { add(at, removeAt(from)) })
    }

    /** One place up ([by] = -1) or down (1) among the cards that show. */
    fun step(id: String, by: Int): LayoutDraft {
        val shown = now.filterNot { it.hidden }
        val target = shown.getOrNull(shown.indexOfFirst { it.id == id } + by) ?: return this
        return move(id, target.id)
    }
}
