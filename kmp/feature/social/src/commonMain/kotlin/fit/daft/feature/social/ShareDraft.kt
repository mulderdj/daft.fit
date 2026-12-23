package fit.daft.feature.social

import fit.daft.protocol.RedactedRide
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class ShareAudience(val key: String, val name: String)

/** The switches of what a share carries, as the web app groups and explains them. */
object ShareSwitches {
    val GROUPS: List<Pair<String, List<String>>> = listOf(
        "share.grpMeasured" to listOf("power", "hr", "cadence", "speed", "elevation", "gps"),
        "share.grpTraining" to listOf("load", "thresholds", "laps", "plan"),
        "share.grpMore" to listOf("dynamics", "sensors", "gear", "notes"),
    )
    val HINTS: Map<String, String> = mapOf(
        "elevation" to "share.hintElevation", "gps" to "share.hintGps", "thresholds" to "share.hintThresholds",
        "sensors" to "share.hintSensors", "plan" to "share.hintPlan",
    )

    /** Only in the ride's file: without it, they say nothing. */
    val FILE_ONLY: Set<String> = setOf("cadence", "speed", "elevation", "gps", "laps", "dynamics", "sensors")
    val CIRCLE_ONLY: Set<String> = setOf("notes", "plan")

    /** For a live ride, never for one already ridden. */
    val LIVE_ONLY: Set<String> = setOf("plan")

    fun label(cat: String): String = "share.cat" + cat.replaceFirstChar { it.uppercase() }

    private val ALL = GROUPS.flatMap { it.second } + "file"
    val COACH: Map<String, Boolean> = ALL.associateWith { true }
    val BUDDIES: Map<String, Boolean> =
        (ALL - "plan").associateWith { it in setOf("gps", "file", "cadence", "speed", "elevation", "laps", "gear") }
}

/** What the Share dialog of one ride works with. */
class ShareDraft(
    val rideId: String,
    val ride: RideForShare?,
    val onPhone: Boolean,
    val noServer: Boolean,
    val audiences: List<ShareAudience>,
    val start: Set<String>,
    val shared: List<SharedTo>,
    private val settings: ShareSettings,
    private val own: Map<String, Map<String, Boolean>>,
) {
    /** The switches that mean something for this ride; null when it is the phone's and unknown here. */
    val relevant: Set<String>? = ride?.let { r ->
        val s = r.samples
        fun has(keys: List<String>) = s.any { x -> keys.any { x.extras[it] != null } }
        buildSet {
            add("load")
            if (s.isNotEmpty()) add("file")
            if (s.any { it.power != null } || (r.ride.avgPowerW ?: 0.0) > 0) add("power")
            if (s.any { it.heartRate != null } || (r.ride.avgHrBpm ?: 0.0) > 0) add("hr")
            if (s.any { it.cadence != null }) add("cadence")
            if (s.any { it.speed != null || it.distance != null }) add("speed")
            if (s.any { it.altitude != null }) add("elevation")
            if (s.any { it.lat != null }) add("gps")
            if (r.ride.laps.isNotEmpty() || r.workout != null) add("laps")
            if (has(SharePrivacy.DYNAMICS_KEYS)) add("dynamics")
            if (has(SharePrivacy.SENSOR_KEYS)) add("sensors")
            if ("power" in this || "hr" in this) add("thresholds")
            if (r.ride.gear != null) add("gear")
            if (!r.ride.notes.isNullOrBlank()) add("notes")
        }
    }

    private fun isCircle(key: String) = key.startsWith("circle:")

    /** An audience's switches for this ride: its own, then what was [set] in the dialog. */
    fun switchesFor(key: String, set: Map<String, Boolean>): Map<String, Boolean> {
        val out = (own[key].orEmpty() + set).toMutableMap()
        if (!isCircle(key)) ShareSwitches.CIRCLE_ONLY.forEach { out[it] = false }
        if (relevant != null && "file" !in relevant) out["file"] = false
        return out
    }

    /** On, off, or null where the chosen audiences differ. */
    fun stateOf(cat: String, to: Collection<String>, set: Map<String, Boolean>): Boolean? {
        val vals = to.map { switchesFor(it, set)[cat] == true }
        return if (vals.isEmpty() || vals.none { it }) false else if (vals.all { it }) true else null
    }

    fun shows(cat: String, to: Collection<String>): Boolean =
        cat == "file" || ((relevant == null || cat in relevant) && cat !in ShareSwitches.LIVE_ONLY && !(cat in ShareSwitches.CIRCLE_ONLY && onlyPublic(to)))

    fun enabled(cat: String, to: Collection<String>, set: Map<String, Boolean>): Boolean {
        if (to.isEmpty()) return false
        if (cat == "file") return relevant == null || "file" in relevant
        return !(cat in ShareSwitches.FILE_ONLY && to.all { switchesFor(it, set)["file"] != true })
    }

    private fun onlyPublic(to: Collection<String>) = to.isNotEmpty() && to.none(::isCircle)

    /** What an audience gets, from the redaction itself. */
    fun preview(key: String, set: Map<String, Boolean>): RedactedRide? {
        val r = ride ?: return null
        val audience = if (isCircle(key)) "circle" else "public"
        val base = if (isCircle(key)) settings.categories.circle else settings.categories.public
        val cats = SharePrivacy.shareSwitches(JsonObject(switchesFor(key, set).mapValues { JsonPrimitive(it.value) }), base)
        val all = if (isCircle(key)) settings.categories.copy(circle = cats) else settings.categories.copy(public = cats)
        return SharePrivacy.redactForShare(r.ride, r.samples, audience, settings.copy(categories = all))
    }

    /** The keys of the words for what [preview] shares; the ride file's fields apart. */
    fun partsOf(r: RedactedRide, withFile: Boolean): SharedParts {
        val s = r.summary
        val parts = buildList {
            if (r.audience == "circle") add("share.partName")
            add("share.partSummary")
            if (s.avgPowerW != null) add("share.partPower")
            if (s.avgHrBpm != null) add("share.partHr")
            if (s.tss != null) add("share.partLoad")
            if (s.thresholds != null) add("share.partThresholds")
            if (s.gear != null) add("share.partGear")
            if (s.notes != null) add("share.partNotes")
            if (r.hasRoute) add("share.partRoute")
        }
        if (!withFile || r.samples.isEmpty()) return SharedParts(parts, null)
        fun has(vararg keys: String) = r.samples.any { x -> keys.any { it in x } }
        val file = buildList {
            if (has("power")) add("share.partPower")
            if (has("heartRate")) add("share.partHr")
            if (has("cadence")) add("share.partCadence")
            if (has("speed", "distance")) add("share.partSpeed")
            if (has("altitude")) add("share.partElevation")
            if (has(*SharePrivacy.DYNAMICS_KEYS.toTypedArray())) add("share.partDynamics")
            if (has(*SharePrivacy.SENSOR_KEYS.toTypedArray())) add("share.partSensors")
            if (r.laps.isNotEmpty()) add("share.partLaps")
        }
        return SharedParts(parts, file)
    }
}

/** @property file what the ride's file carries; null when it stays here */
data class SharedParts(val summary: List<String>, val file: List<String>?)
