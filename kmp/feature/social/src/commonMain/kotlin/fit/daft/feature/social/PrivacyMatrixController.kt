package fit.daft.feature.social

import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.protocol.ShareEndpoints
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
 * State holder for [SharingSettings]: the rider's [ShareSettings] (default audience,
 * per-audience category switches, route trim and privacy zones). [save] persists and returns
 * the normalized settings (wired to `SharePosts.setSettings` in `:app:shared`).
 */
class PrivacyMatrixController(
    load: () -> ShareSettings = { SharePrivacy.defaultShareSettings() },
    private val save: (ShareSettings) -> ShareSettings = { SharePrivacy.normalizeShareSettings(it) },
    /** The rider's own servers and what still waits to be sent to them. */
    private val sharing: SharingController? = null,
    private val outbox: ShareOutbox? = null,
    sharesPhoto: () -> Boolean = { true },
    private val onSharesPhoto: (Boolean) -> Unit = {},
) {
    /** A line on what just happened: a text key, or an error's own words. */
    data class Note(val key: String = "", val params: Map<String, Any?> = emptyMap(), val literal: String? = null)

    /** What waits for the rider's server; [stuck] are the ones that failed before, by event id. */
    data class Waiting(val count: Int = 0, val stuck: List<Pair<String, String>> = emptyList())

    private val _note = MutableStateFlow<Note?>(null)
    val note: StateFlow<Note?> = _note.asStateFlow()

    private val _waiting = MutableStateFlow(Waiting())
    val waiting: StateFlow<Waiting> = _waiting.asStateFlow()

    private val _photo = MutableStateFlow(sharesPhoto())
    val photo: StateFlow<Boolean> = _photo.asStateFlow()

    private val _servers = MutableStateFlow(sharing?.getEndpoints())
    /** The rider's servers; null where this editor has none to edit. */
    val servers: StateFlow<ShareEndpoints?> = _servers.asStateFlow()

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<ShareSettings> = _settings.asStateFlow()

    fun reload(load: ShareSettings) {
        _settings.value = load
    }

    /** Reads what waits and the servers again. */
    suspend fun refresh() {
        _servers.value = sharing?.getEndpoints()
        val all = outbox?.let { it.pending() + it.failed() }.orEmpty()
        _waiting.value = Waiting(all.size, all.filter { it.lastReason.isNotBlank() }.map { it.event.id to it.lastReason })
    }

    suspend fun sendNow() {
        _note.value = runCatching { sharing?.flush() }.exceptionOrNull()?.let { Note(literal = it.message ?: it.toString()) }
        refresh()
    }

    suspend fun dropWaiting(eventId: String) {
        sharing?.drop(eventId)
        refresh()
    }

    fun setPhoto(on: Boolean) {
        onSharesPhoto(on)
        _photo.value = on
        _note.value = Note(if (on) "share.avatarOn" else "share.avatarOff")
    }

    /** Saves the servers, one address per line, comma or space. */
    fun saveServers(relays: String, blossom: String, onlyMyHosts: Boolean, peerRelays: Boolean) {
        val s = sharing ?: return
        val saved = s.saveEndpoints(ShareEndpoints(addresses(relays), addresses(blossom), onlyMyHosts, peerRelays))
        _servers.value = saved.endpoints
        _note.value = if (saved.problems.isEmpty()) Note("rider.savedEndpoints")
        else Note("rider.endpointsSkipped", mapOf("urls" to saved.problems.joinToString(", ") { it.url }))
    }

    /** Saves how much of a route's ends is hidden. */
    fun saveTrim(meters: Int) {
        setTrim(meters)
        _note.value = Note("share.saved")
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

    fun addZone(zone: PrivacyZone): Boolean {
        val current = _settings.value
        val before = current.zones.size
        if (before < SharePrivacy.SHARE_MAX_ZONES) commit(current.copy(zones = current.zones + zone))
        val added = _settings.value.zones.size > before
        _note.value = Note(if (added) "share.zoneAdded" else "share.zoneBad")
        return added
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
        fun addresses(text: String): List<String> = text.split(Regex("[\\s,]+")).filter { it.isNotBlank() }

        /** The rider's own addresses with the suggested ones after them. */
        fun withSuggested(text: String, suggested: List<String>): String = (addresses(text) + suggested).distinct().joinToString("\n")
    }
}
