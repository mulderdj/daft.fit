package fit.daft.feature.social

import fit.daft.protocol.CategorySwitches
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.ShareCategoryMap
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The share switches grouped the way a rider thinks of a ride, and the rules on them.
 * A 1:1 port of `src/views/share-switches.js` (GROUPS, ALL, FILE_ONLY, CIRCLE_ONLY, LIVE_ONLY, HINTS).
 */
object ShareSwitchRules {
    data class Group(val id: String, val labelKey: String, val cats: List<Pair<String, String>>)

    val GROUPS: List<Group> = listOf(
        Group(
            "measured", "share.grpMeasured",
            listOf(
                "power" to "share.catPower", "hr" to "share.catHr", "cadence" to "share.catCadence",
                "speed" to "share.catSpeed", "elevation" to "share.catElevation", "gps" to "share.catGps",
            ),
        ),
        Group(
            "training", "share.grpTraining",
            listOf("load" to "share.catLoad", "thresholds" to "share.catThresholds", "laps" to "share.catLaps", "plan" to "share.catPlan"),
        ),
        Group(
            "more", "share.grpMore",
            listOf("dynamics" to "share.catDynamics", "sensors" to "share.catSensors", "gear" to "share.catGear", "notes" to "share.catNotes"),
        ),
    )

    /** Every switch, the ride file first. */
    val ALL: List<Pair<String, String>> = listOf("file" to "share.catFile") + GROUPS.flatMap { it.cats }

    /** Only in the ride file: nothing of them goes without it. */
    val FILE_ONLY: Set<String> = setOf("cadence", "speed", "elevation", "gps", "laps", "dynamics", "sensors")

    /** The rider's notes (and live workout step) go to circles only. */
    val CIRCLE_ONLY: Set<String> = setOf("notes", "plan")

    /** Only for the live beacon: not offered when sharing one ride. */
    val LIVE_ONLY: Set<String> = setOf("plan")

    /** A hint under a switch, where its name alone doesn't say enough. */
    val HINTS: Map<String, String> = mapOf(
        "elevation" to "share.hintElevation",
        "gps" to "share.hintGps",
        "thresholds" to "share.hintThresholds",
        "sensors" to "share.hintSensors",
        "plan" to "share.hintPlan",
    )

    /** The audience columns of the matrix (`private` shares nothing, so it has no column). */
    val COLUMNS: List<String> = listOf("circle", "mutual", "public")
    val AUDIENCES: List<String> = listOf("private", "mutual", "circle", "public")

    /** Whether [cat] has a switch in [audience]'s column (public has none for circle-only categories). */
    fun isOffered(cat: String, audience: String): Boolean = !(audience == "public" && cat in CIRCLE_ONLY)

    /** Whether [cat]'s switch can be changed: file-only categories need the ride file on. */
    fun isEnabled(cat: String, switches: CategorySwitches): Boolean = !(cat in FILE_ONLY && !switches.file)

    fun with(s: CategorySwitches, cat: String, on: Boolean): CategorySwitches = when (cat) {
        "power" -> s.copy(power = on)
        "hr" -> s.copy(hr = on)
        "load" -> s.copy(load = on)
        "gps" -> s.copy(gps = on)
        "file" -> s.copy(file = on)
        "notes" -> s.copy(notes = on)
        "wellness" -> s.copy(wellness = on)
        "plan" -> s.copy(plan = on)
        "cadence" -> s.copy(cadence = on)
        "speed" -> s.copy(speed = on)
        "elevation" -> s.copy(elevation = on)
        "laps" -> s.copy(laps = on)
        "dynamics" -> s.copy(dynamics = on)
        "sensors" -> s.copy(sensors = on)
        "thresholds" -> s.copy(thresholds = on)
        "gear" -> s.copy(gear = on)
        else -> s
    }

    fun withColumn(m: ShareCategoryMap, audience: String, s: CategorySwitches): ShareCategoryMap = when (audience) {
        "circle" -> m.copy(circle = s)
        "mutual" -> m.copy(mutual = s)
        "public" -> m.copy(public = s)
        else -> m
    }
}

/**
 * State holder for [PrivacyMatrixEditor]: the rider's [ShareSettings] (default audience,
 * per-audience category switches, route trim and privacy zones). [save] persists and returns
 * the normalized settings (wired to `SharePosts.setSettings` in `:app:shared`).
 */
class PrivacyMatrixController(
    load: () -> ShareSettings = { SharePrivacy.defaultShareSettings() },
    private val save: (ShareSettings) -> ShareSettings = { SharePrivacy.normalizeShareSettings(it) },
) {
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<ShareSettings> = _settings.asStateFlow()

    private val _column = MutableStateFlow("circle")
    /** The audience column being edited (`circle`, `mutual` or `public`). */
    val column: StateFlow<String> = _column.asStateFlow()

    fun reload(load: ShareSettings) {
        _settings.value = load
    }

    fun selectColumn(audience: String) {
        if (audience in ShareSwitchRules.COLUMNS) _column.value = audience
    }

    fun setDefaultAudience(audience: String) {
        if (audience !in ShareSwitchRules.AUDIENCES) return
        commit(_settings.value.copy(defaultAudience = audience))
    }

    /**
     * Sets one switch. Refused (returns false) for the always-on summary, for a category the
     * column doesn't offer (public + circle-only) and for a file-only category while the ride file is off.
     */
    fun setSwitch(audience: String, cat: String, on: Boolean): Boolean {
        if (audience !in ShareSwitchRules.COLUMNS) return false
        if (ShareSwitchRules.ALL.none { it.first == cat }) return false
        if (!ShareSwitchRules.isOffered(cat, audience)) return false
        val current = _settings.value
        val col = current.categories[audience]
        if (!ShareSwitchRules.isEnabled(cat, col)) return false
        val next = ShareSwitchRules.withColumn(current.categories, audience, ShareSwitchRules.with(col, cat, on))
        commit(current.copy(categories = next))
        return true
    }

    fun setTrim(meters: Int) {
        commit(_settings.value.copy(trimM = meters.coerceIn(0, SharePrivacy.SHARE_TRIM_MAX_M)))
    }

    fun stepTrim(direction: Int) = setTrim(_settings.value.trimM + direction * TRIM_STEP_M)

    fun addZone(zone: PrivacyZone): Boolean {
        val current = _settings.value
        if (current.zones.size >= SharePrivacy.SHARE_MAX_ZONES) return false
        val before = current.zones.size
        commit(current.copy(zones = current.zones + zone))
        return _settings.value.zones.size > before
    }

    fun removeZone(index: Int) {
        val current = _settings.value
        if (index !in current.zones.indices) return
        commit(current.copy(zones = current.zones.filterIndexed { i, _ -> i != index }))
    }

    private fun commit(next: ShareSettings) {
        _settings.value = save(next)
    }

    companion object {
        const val TRIM_STEP_M = 50
    }
}
