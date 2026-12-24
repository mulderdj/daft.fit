package fit.daft.feature.ride.layout

import fit.daft.training.history.KeyValueStore
import fit.daft.ui.designsystem.DaftWindowSizeClass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Persists separate ride screen layouts for `COMPACT` (phone portrait),
 * `MEDIUM` (handlebar landscape), and `EXPANDED` (desktop/tablet) via [KeyValueStore].
 */
class RideLayoutStore(
    private val kvStore: KeyValueStore,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val _document = MutableStateFlow(loadOrDefault())
    val document: StateFlow<RideLayoutsDocument> = _document.asStateFlow()

    /** The screens of [sizeClass]: a run's when [run], else a ride's. */
    fun screensFor(sizeClass: DaftWindowSizeClass, run: Boolean = false): List<RideScreenConfig> =
        _document.value.screens(sizeClass, run)

    fun addTile(sizeClass: DaftWindowSizeClass, screenId: String, tileId: String, run: Boolean = false): Boolean {
        val def = RideTileCatalog.find(tileId) ?: return false
        var changed = false
        updateScreens(sizeClass, run) { screens ->
            screens.map { screen ->
                if (screen.id != screenId || screen.tiles.any { it.id == tileId }) {
                    screen
                } else {
                    changed = true
                    val (w, h) = RideTileCatalog.clampSpan(
                        id = tileId,
                        w = def.defaultSize.defaultCols,
                        h = def.defaultSize.defaultRows,
                        sizeClass = sizeClass,
                    )
                    screen.copy(
                        tiles = screen.tiles + RideTilePlacement(
                            id = def.id,
                            size = def.defaultSize.wireName,
                            w = w,
                            h = h,
                        ),
                    )
                }
            }
        }
        return changed
    }

    fun removeTile(sizeClass: DaftWindowSizeClass, screenId: String, tileId: String, run: Boolean = false): Boolean {
        var changed = false
        updateScreens(sizeClass, run) { screens ->
            screens.map { screen ->
                if (screen.id != screenId) {
                    screen
                } else {
                    val next = screen.tiles.filterNot { it.id == tileId }
                    if (next.size != screen.tiles.size) changed = true
                    screen.copy(tiles = next)
                }
            }
        }
        return changed
    }

    fun moveTile(sizeClass: DaftWindowSizeClass, screenId: String, fromIndex: Int, toIndex: Int, run: Boolean = false): Boolean {
        var changed = false
        updateScreens(sizeClass, run) { screens ->
            screens.map { screen ->
                if (screen.id != screenId) {
                    screen
                } else if (fromIndex !in screen.tiles.indices || toIndex !in screen.tiles.indices || fromIndex == toIndex) {
                    screen
                } else {
                    val mutable = screen.tiles.toMutableList()
                    val item = mutable.removeAt(fromIndex)
                    mutable.add(toIndex, item)
                    changed = true
                    screen.copy(tiles = mutable)
                }
            }
        }
        return changed
    }

    fun resizeTile(
        sizeClass: DaftWindowSizeClass,
        screenId: String,
        tileId: String,
        size: RideTileSize,
        w: Int? = null,
        h: Int? = null,
        run: Boolean = false,
    ): Boolean {
        val def = RideTileCatalog.find(tileId) ?: return false
        val safeSize = if (size in def.sizes) size else def.defaultSize
        var changed = false
        updateScreens(sizeClass, run) { screens ->
            screens.map { screen ->
                if (screen.id != screenId) {
                    screen
                } else {
                    screen.copy(
                        tiles = screen.tiles.map { tile ->
                            if (tile.id != tileId) {
                                tile
                            } else {
                                val (cw, ch) = RideTileCatalog.clampSpan(
                                    id = tileId,
                                    w = w ?: safeSize.defaultCols,
                                    h = h ?: safeSize.defaultRows,
                                    sizeClass = sizeClass,
                                )
                                changed = true
                                tile.copy(size = safeSize.wireName, w = cw, h = ch)
                            }
                        },
                    )
                }
            }
        }
        return changed
    }

    fun addScreen(sizeClass: DaftWindowSizeClass, name: String = "", run: Boolean = false): RideScreenConfig? {
        val current = screensFor(sizeClass, run)
        if (current.size >= RideTileCatalog.MAX_SCREENS) return null
        val trimmed = name.trim().take(24).ifEmpty { "Screen ${current.size + 1}" }
        val existingIds = current.map { it.id }.toSet()
        var candidate = trimmed.lowercase().replace(Regex("""[^a-z0-9]+"""), "-").trim('-').ifEmpty { "screen-${current.size + 1}" }
        var suffix = 2
        while (candidate in existingIds) {
            candidate = "screen-${current.size + suffix}"
            suffix++
        }
        val created = RideScreenConfig(id = candidate, name = trimmed, tiles = emptyList())
        updateScreens(sizeClass, run) { it + created }
        return created
    }

    fun removeScreen(sizeClass: DaftWindowSizeClass, screenId: String, run: Boolean = false): Boolean {
        val current = screensFor(sizeClass, run)
        if (current.size <= 1) return false
        var changed = false
        updateScreens(sizeClass, run) { screens ->
            val next = screens.filterNot { it.id == screenId }
            changed = next.size != screens.size
            if (next.isEmpty()) screens else next
        }
        return changed
    }

    fun renameScreen(sizeClass: DaftWindowSizeClass, screenId: String, name: String, run: Boolean = false) {
        updateScreens(sizeClass, run) { screens -> screens.map { if (it.id == screenId) it.copy(name = name) else it } }
    }

    /** Moves the screen [by] places to the right (negative: left). */
    fun moveScreen(sizeClass: DaftWindowSizeClass, screenId: String, by: Int, run: Boolean = false): Boolean {
        val screens = screensFor(sizeClass, run)
        val from = screens.indexOfFirst { it.id == screenId }
        val to = from + by
        if (from < 0 || to !in screens.indices || by == 0) return false
        updateScreens(sizeClass, run) { list -> list.toMutableList().apply { add(to, removeAt(from)) } }
        return true
    }

    /** Moves a tile to the end of another screen; false when that screen already shows it. */
    fun moveTileToScreen(sizeClass: DaftWindowSizeClass, screenId: String, tileId: String, targetScreenId: String, run: Boolean = false): Boolean {
        val screens = screensFor(sizeClass, run)
        val tile = screens.firstOrNull { it.id == screenId }?.tiles?.firstOrNull { it.id == tileId } ?: return false
        val target = screens.firstOrNull { it.id == targetScreenId } ?: return false
        if (target.id == screenId || target.tiles.any { it.id == tileId }) return false
        updateScreens(sizeClass, run) { list ->
            list.map { s ->
                when (s.id) {
                    screenId -> s.copy(tiles = s.tiles.filterNot { it.id == tileId })
                    targetScreenId -> s.copy(tiles = s.tiles + tile)
                    else -> s
                }
            }
        }
        return true
    }

    fun reset(sizeClass: DaftWindowSizeClass, run: Boolean = false) {
        persist(_document.value.with(sizeClass, run, defaults(sizeClass, run)))
    }

    private fun updateScreens(
        sizeClass: DaftWindowSizeClass,
        run: Boolean,
        transform: (List<RideScreenConfig>) -> List<RideScreenConfig>,
    ) {
        val next = sanitizeScreens(transform(screensFor(sizeClass, run)), defaults(sizeClass, run), keepEmpty = true)
        persist(_document.value.with(sizeClass, run, next))
    }

    private fun defaults(sizeClass: DaftWindowSizeClass, run: Boolean): List<RideScreenConfig> =
        if (run) RideTileCatalog.defaultRunScreens(sizeClass) else RideTileCatalog.defaultScreensFor(sizeClass)

    private fun RideLayoutsDocument.screens(sizeClass: DaftWindowSizeClass, run: Boolean): List<RideScreenConfig> = when (sizeClass) {
        DaftWindowSizeClass.COMPACT -> if (run) runCompact else compact
        DaftWindowSizeClass.MEDIUM -> if (run) runMedium else medium
        DaftWindowSizeClass.EXPANDED -> if (run) runExpanded else expanded
    } ?: defaults(sizeClass, run)

    private fun RideLayoutsDocument.with(sizeClass: DaftWindowSizeClass, run: Boolean, screens: List<RideScreenConfig>): RideLayoutsDocument =
        when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> if (run) copy(runCompact = screens) else copy(compact = screens)
            DaftWindowSizeClass.MEDIUM -> if (run) copy(runMedium = screens) else copy(medium = screens)
            DaftWindowSizeClass.EXPANDED -> if (run) copy(runExpanded = screens) else copy(expanded = screens)
        }

    private fun persist(doc: RideLayoutsDocument) {
        _document.value = doc
        kvStore.putString(STORAGE_KEY, json.encodeToString(RideLayoutsDocument.serializer(), doc))
    }

    private fun loadOrDefault(): RideLayoutsDocument {
        val raw = kvStore.getString(STORAGE_KEY) ?: return RideTileCatalog.defaultDocument()
        return runCatching {
            var doc = json.decodeFromString(RideLayoutsDocument.serializer(), raw).copy(version = RideTileCatalog.LAYOUT_VERSION)
            for (sizeClass in DaftWindowSizeClass.entries) for (run in listOf(false, true)) {
                doc = doc.with(sizeClass, run, sanitizeScreens(doc.screens(sizeClass, run), defaults(sizeClass, run)))
            }
            doc
        }.getOrElse { RideTileCatalog.defaultDocument() }
    }

    private fun sanitizeScreens(
        screens: List<RideScreenConfig>,
        fallback: List<RideScreenConfig>,
        keepEmpty: Boolean = false,
    ): List<RideScreenConfig> {
        if (screens.isEmpty()) return fallback
        val ids = HashSet<String>()
        val cleaned = screens.take(RideTileCatalog.MAX_SCREENS).mapIndexed { i, screen ->
            var id = screen.id.trim().take(40).ifEmpty { "screen-${i + 1}" }
            while (!ids.add(id)) id = "$id-${i + 1}"
            val name = screen.name.trim().take(24).ifEmpty { "Screen ${i + 1}" }
            val seenTiles = HashSet<String>()
            val tiles = screen.tiles.mapNotNull { placement ->
                val def = RideTileCatalog.find(placement.id) ?: return@mapNotNull null
                if (!seenTiles.add(def.id)) return@mapNotNull null
                val resolvedSize = RideTileSize.fromWire(placement.size)
                    ?.takeIf { it in def.sizes }
                    ?: def.defaultSize
                val validW = placement.w?.takeIf { it in 1..RideTileCatalog.GRID_COLS }
                val validH = placement.h?.takeIf { it in 1..RideTileCatalog.MAX_ROW_SPAN }
                RideTilePlacement(id = def.id, size = resolvedSize.wireName, w = validW, h = validH)
            }
            RideScreenConfig(id = id, name = name, tiles = tiles)
        }
        val hadAnyTiles = screens.any { it.tiles.isNotEmpty() }
        return if (!keepEmpty && hadAnyTiles && cleaned.all { it.tiles.isEmpty() }) fallback else cleaned
    }

    companion object {
        const val STORAGE_KEY: String = "daft.layout.ride.v2"
    }
}
