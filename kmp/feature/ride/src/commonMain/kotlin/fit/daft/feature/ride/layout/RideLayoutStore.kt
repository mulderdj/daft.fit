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

    fun screensFor(sizeClass: DaftWindowSizeClass): List<RideScreenConfig> = when (sizeClass) {
        DaftWindowSizeClass.COMPACT -> _document.value.compact
        DaftWindowSizeClass.MEDIUM -> _document.value.medium
        DaftWindowSizeClass.EXPANDED -> _document.value.expanded
    }

    fun addTile(sizeClass: DaftWindowSizeClass, screenId: String, tileId: String): Boolean {
        val def = RideTileCatalog.find(tileId) ?: return false
        var changed = false
        updateScreens(sizeClass) { screens ->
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

    fun removeTile(sizeClass: DaftWindowSizeClass, screenId: String, tileId: String): Boolean {
        var changed = false
        updateScreens(sizeClass) { screens ->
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

    fun moveTile(sizeClass: DaftWindowSizeClass, screenId: String, fromIndex: Int, toIndex: Int): Boolean {
        var changed = false
        updateScreens(sizeClass) { screens ->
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
    ): Boolean {
        val def = RideTileCatalog.find(tileId) ?: return false
        val safeSize = if (size in def.sizes) size else def.defaultSize
        var changed = false
        updateScreens(sizeClass) { screens ->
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

    fun addScreen(sizeClass: DaftWindowSizeClass, name: String): RideScreenConfig? {
        val current = screensFor(sizeClass)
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
        updateScreens(sizeClass) { it + created }
        return created
    }

    fun removeScreen(sizeClass: DaftWindowSizeClass, screenId: String): Boolean {
        val current = screensFor(sizeClass)
        if (current.size <= 1) return false
        var changed = false
        updateScreens(sizeClass) { screens ->
            val next = screens.filterNot { it.id == screenId }
            changed = next.size != screens.size
            if (next.isEmpty()) screens else next
        }
        return changed
    }

    fun reset(sizeClass: DaftWindowSizeClass? = null) {
        val next = if (sizeClass == null) {
            RideTileCatalog.defaultDocument()
        } else {
            when (sizeClass) {
                DaftWindowSizeClass.COMPACT -> _document.value.copy(compact = RideTileCatalog.defaultCompactScreens())
                DaftWindowSizeClass.MEDIUM -> _document.value.copy(medium = RideTileCatalog.defaultMediumScreens())
                DaftWindowSizeClass.EXPANDED -> _document.value.copy(expanded = RideTileCatalog.defaultExpandedScreens())
            }
        }
        persist(next)
    }

    private fun updateScreens(
        sizeClass: DaftWindowSizeClass,
        transform: (List<RideScreenConfig>) -> List<RideScreenConfig>,
    ) {
        val cur = _document.value
        val next = when (sizeClass) {
            DaftWindowSizeClass.COMPACT -> cur.copy(compact = sanitizeScreens(transform(cur.compact), RideTileCatalog.defaultCompactScreens()))
            DaftWindowSizeClass.MEDIUM -> cur.copy(medium = sanitizeScreens(transform(cur.medium), RideTileCatalog.defaultMediumScreens()))
            DaftWindowSizeClass.EXPANDED -> cur.copy(expanded = sanitizeScreens(transform(cur.expanded), RideTileCatalog.defaultExpandedScreens()))
        }
        persist(next)
    }

    private fun persist(doc: RideLayoutsDocument) {
        _document.value = doc
        kvStore.putString(STORAGE_KEY, json.encodeToString(RideLayoutsDocument.serializer(), doc))
    }

    private fun loadOrDefault(): RideLayoutsDocument {
        val raw = kvStore.getString(STORAGE_KEY) ?: return RideTileCatalog.defaultDocument()
        return runCatching {
            val decoded = json.decodeFromString(RideLayoutsDocument.serializer(), raw)
            RideLayoutsDocument(
                version = RideTileCatalog.LAYOUT_VERSION,
                compact = sanitizeScreens(decoded.compact, RideTileCatalog.defaultCompactScreens()),
                medium = sanitizeScreens(decoded.medium, RideTileCatalog.defaultMediumScreens()),
                expanded = sanitizeScreens(decoded.expanded, RideTileCatalog.defaultExpandedScreens()),
            )
        }.getOrElse { RideTileCatalog.defaultDocument() }
    }

    private fun sanitizeScreens(
        screens: List<RideScreenConfig>,
        fallback: List<RideScreenConfig>,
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
        return if (hadAnyTiles && cleaned.all { it.tiles.isEmpty() }) fallback else cleaned
    }

    companion object {
        const val STORAGE_KEY: String = "daft.layout.ride.v2"
    }
}
