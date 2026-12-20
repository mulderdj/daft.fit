package fit.daft.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Single privacy redaction pipeline every outbound shared ride passes through.
 * Ported from `src/daft-protocol/share-privacy.ts`.
 */
@Serializable
data class PrivacyZone(
    val lat: Double,
    val lon: Double,
    val radiusM: Double,
)

@Serializable
data class SharedThresholds(
    val ftpW: Int? = null,
    val cpW: Int? = null,
    val wPrimeJ: Int? = null,
    val lthrBpm: Int? = null,
    val paceSPerKm: Int? = null,
)

@Serializable
data class TimeSpan(
    val start: Long,
    val end: Long,
)

@Serializable
data class ShareLap(
    val start: Long,
    val end: Long,
    val trigger: String? = null,
)

data class RideToShare(
    val sport: String? = null,
    val name: String? = null,
    val startMs: Double,
    val durationS: Double,
    val distanceM: Double? = null,
    val elevationGainM: Double? = null,
    val avgPowerW: Double? = null,
    val normalizedPowerW: Double? = null,
    val avgHrBpm: Double? = null,
    val maxHrBpm: Double? = null,
    val tss: Double? = null,
    val notes: String? = null,
    val laps: List<ShareLap> = emptyList(),
    val pauses: List<TimeSpan> = emptyList(),
    val thresholds: SharedThresholds? = null,
    val gear: String? = null,
)

data class SampleToShare(
    val t: Double,
    val power: Double? = null,
    val heartRate: Double? = null,
    val cadence: Double? = null,
    val speed: Double? = null,
    val distance: Double? = null,
    val altitude: Double? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val extras: Map<String, Double?> = emptyMap(),
)

@Serializable
data class SharedSummary(
    val sport: String,
    val name: String,
    val startMs: Long,
    val durationS: Long,
    val distanceM: Long?,
    val elevationGainM: Long?,
    val avgPowerW: Long? = null,
    val normalizedPowerW: Long? = null,
    val avgHrBpm: Long? = null,
    val maxHrBpm: Long? = null,
    val tss: Long? = null,
    val notes: String? = null,
    val thresholds: SharedThresholds? = null,
    val gear: String? = null,
)

data class RedactedRide(
    val audience: String, // "circle" | "public"
    val summary: SharedSummary,
    val samples: List<Map<String, Double>>,
    val hasRoute: Boolean,
    val laps: List<ShareLap>,
    val pauses: List<TimeSpan>,
)

data class CategorySwitches(
    val power: Boolean,
    val hr: Boolean,
    val load: Boolean,
    val gps: Boolean,
    val file: Boolean,
    val notes: Boolean,
    val wellness: Boolean,
    val plan: Boolean,
    val cadence: Boolean,
    val speed: Boolean,
    val elevation: Boolean,
    val laps: Boolean,
    val dynamics: Boolean,
    val sensors: Boolean,
    val thresholds: Boolean,
    val gear: Boolean,
) {
    operator fun get(category: String): Boolean = when (category) {
        "power" -> power
        "hr" -> hr
        "load" -> load
        "gps" -> gps
        "file" -> file
        "notes" -> notes
        "wellness" -> wellness
        "plan" -> plan
        "cadence" -> cadence
        "speed" -> speed
        "elevation" -> elevation
        "laps" -> laps
        "dynamics" -> dynamics
        "sensors" -> sensors
        "thresholds" -> thresholds
        "gear" -> gear
        else -> false
    }

    fun toMap(): Map<String, Boolean> = linkedMapOf(
        "power" to power,
        "hr" to hr,
        "load" to load,
        "gps" to gps,
        "file" to file,
        "notes" to notes,
        "wellness" to wellness,
        "plan" to plan,
        "cadence" to cadence,
        "speed" to speed,
        "elevation" to elevation,
        "laps" to laps,
        "dynamics" to dynamics,
        "sensors" to sensors,
        "thresholds" to thresholds,
        "gear" to gear,
    )
}

data class ShareCategoryMap(
    val circle: CategorySwitches,
    val mutual: CategorySwitches,
    val public: CategorySwitches,
) {
    operator fun get(audience: String): CategorySwitches = when (audience) {
        "circle" -> circle
        "mutual" -> mutual
        "public" -> public
        else -> public
    }
}

data class ShareSettings(
    val defaultAudience: String, // "private" | "mutual" | "circle" | "public"
    val categories: ShareCategoryMap,
    val zones: List<PrivacyZone>,
    val trimM: Int,
)

object SharePrivacy {
    const val SHARE_NOTES_MAX = 2000
    const val SHARE_TRIM_DEFAULT_M = 300
    const val SHARE_TRIM_MAX_M = 2000
    const val SHARE_MAX_ZONES = 10
    private const val ZONE_MIN_M = 100.0
    private const val ZONE_MAX_M = 5000.0
    private const val MAX_DATE_MS = 8.64e15

    val DYNAMICS_KEYS: List<String> = listOf(
        "stanceTime", "verticalOscillation", "stepLength", "verticalRatio", "stanceTimeBalance",
    )
    val SENSOR_KEYS: List<String> = listOf(
        "leftRightBalance", "smo2", "thb", "coreTemperature", "temperature", "respirationRate",
    )
    val SHARE_CATEGORIES: List<String> = listOf(
        "power", "hr", "load", "gps", "file", "notes", "wellness", "plan",
        "cadence", "speed", "elevation", "laps", "dynamics", "sensors", "thresholds", "gear",
    )

    private val SPORTS = setOf(
        "cycling", "running", "swimming", "walking", "hiking", "rowing", "skiing", "multisport", "other",
    )

    internal fun jsRound(x: Double): Long = floor(x + 0.5).toLong()

    private fun finiteOrNull(x: Double?): Double? = if (x != null && x.isFinite()) x else null

    private fun finiteJsonNum(el: JsonElement?): Double? =
        (el as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    fun shareSport(value: String?): String {
        val v = (value ?: "").lowercase().trim()
        if (v.isEmpty()) return "cycling"
        if (v in SPORTS) return v
        return when {
            v.contains("run") || v.contains("jog") -> "running"
            v.contains("walk") -> "walking"
            v.contains("hik") -> "hiking"
            v.contains("swim") -> "swimming"
            v.contains("row") -> "rowing"
            v.contains("ski") -> "skiing"
            v.contains("cycl") || v.contains("bik") || v.contains("ride") -> "cycling"
            else -> "other"
        }
    }

    fun defaultShareSettings(): ShareSettings = ShareSettings(
        defaultAudience = "private",
        categories = ShareCategoryMap(
            circle = CategorySwitches(
                power = true, hr = true, load = true, gps = false, file = true, notes = false, wellness = false, plan = false,
                cadence = true, speed = true, elevation = false, laps = true, dynamics = true, sensors = false, thresholds = false, gear = false,
            ),
            mutual = CategorySwitches(
                power = true, hr = true, load = true, gps = false, file = true, notes = false, wellness = false, plan = false,
                cadence = true, speed = true, elevation = false, laps = false, dynamics = false, sensors = false, thresholds = false, gear = false,
            ),
            public = CategorySwitches(
                power = false, hr = false, load = false, gps = false, file = false, notes = false, wellness = false, plan = false,
                cadence = true, speed = true, elevation = false, laps = false, dynamics = false, sensors = false, thresholds = false, gear = false,
            ),
        ),
        zones = emptyList(),
        trimM = SHARE_TRIM_DEFAULT_M,
    )

    fun shareSwitches(value: JsonElement?, base: CategorySwitches): CategorySwitches {
        val obj = value as? JsonObject ?: return base
        val m = base.toMap().toMutableMap()
        val legacy = (obj["powerHr"] as? JsonPrimitive)?.booleanOrNull
        if (legacy != null) {
            m["power"] = legacy
            m["hr"] = legacy
            m["load"] = legacy
        }
        for (c in SHARE_CATEGORIES) {
            val b = (obj[c] as? JsonPrimitive)?.booleanOrNull
            if (b != null) m[c] = b
        }
        return CategorySwitches(
            power = m["power"]!!, hr = m["hr"]!!, load = m["load"]!!, gps = m["gps"]!!,
            file = m["file"]!!, notes = m["notes"]!!, wellness = m["wellness"]!!, plan = m["plan"]!!,
            cadence = m["cadence"]!!, speed = m["speed"]!!, elevation = m["elevation"]!!, laps = m["laps"]!!,
            dynamics = m["dynamics"]!!, sensors = m["sensors"]!!, thresholds = m["thresholds"]!!, gear = m["gear"]!!,
        )
    }

    fun normalizeShareSettings(settings: ShareSettings): ShareSettings {
        val d = defaultShareSettings()
        val aud = if (settings.defaultAudience in setOf("private", "mutual", "circle", "public")) {
            settings.defaultAudience
        } else {
            d.defaultAudience
        }
        val zones = ArrayList<PrivacyZone>()
        for (z in settings.zones) {
            if (!z.lat.isFinite() || !z.lon.isFinite() || !z.radiusM.isFinite()) continue
            if (kotlin.math.abs(z.lat) > 90.0 || kotlin.math.abs(z.lon) > 180.0) continue
            if (zones.size >= SHARE_MAX_ZONES) break
            zones.add(PrivacyZone(z.lat, z.lon, z.radiusM.coerceIn(ZONE_MIN_M, ZONE_MAX_M)))
        }
        val trimM = settings.trimM.coerceIn(0, SHARE_TRIM_MAX_M)
        return ShareSettings(aud, settings.categories, zones, trimM)
    }

    fun normalizeShareSettings(value: JsonElement?): ShareSettings {
        val d = defaultShareSettings()
        val obj = value as? JsonObject ?: return d
        val audRaw = (obj["defaultAudience"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val aud = if (audRaw in setOf("private", "mutual", "circle", "public")) audRaw!! else d.defaultAudience
        val catsObj = obj["categories"] as? JsonObject
        val zones = ArrayList<PrivacyZone>()
        val zArr = obj["zones"] as? kotlinx.serialization.json.JsonArray
        if (zArr != null) {
            for (el in zArr) {
                val zo = el as? JsonObject ?: continue
                val lat = finiteJsonNum(zo["lat"]) ?: continue
                val lon = finiteJsonNum(zo["lon"]) ?: continue
                val r = finiteJsonNum(zo["radiusM"]) ?: continue
                if (kotlin.math.abs(lat) > 90.0 || kotlin.math.abs(lon) > 180.0) continue
                if (zones.size >= SHARE_MAX_ZONES) break
                zones.add(PrivacyZone(lat, lon, r.coerceIn(ZONE_MIN_M, ZONE_MAX_M)))
            }
        }
        val trim = finiteJsonNum(obj["trimM"])
        val trimM = if (trim == null) d.trimM else jsRound(trim).toInt().coerceIn(0, SHARE_TRIM_MAX_M)
        return ShareSettings(
            defaultAudience = aud,
            categories = ShareCategoryMap(
                circle = shareSwitches(catsObj?.get("circle"), d.categories.circle),
                mutual = shareSwitches(catsObj?.get("mutual"), d.categories.mutual),
                public = shareSwitches(catsObj?.get("public"), d.categories.public),
            ),
            zones = zones,
            trimM = trimM,
        )
    }

    private fun readThresholds(th: SharedThresholds?): SharedThresholds? {
        if (th == null) return null
        val ftpW = th.ftpW?.takeIf { it in 30..2500 }
        val cpW = th.cpW?.takeIf { it in 30..2500 }
        val wPrimeJ = th.wPrimeJ?.takeIf { it in 1000..100_000 }
        val lthrBpm = th.lthrBpm?.takeIf { it in 60..230 }
        val paceSPerKm = th.paceSPerKm?.takeIf { it in 90..1200 }
        if (ftpW == null && cpW == null && wPrimeJ == null && lthrBpm == null && paceSPerKm == null) return null
        return SharedThresholds(ftpW = ftpW, cpW = cpW, wPrimeJ = wPrimeJ, lthrBpm = lthrBpm, paceSPerKm = paceSPerKm)
    }

    fun readSharedSummary(value: JsonElement?): SharedSummary? {
        val obj = value as? JsonObject ?: return null
        val startMs = finiteJsonNum(obj["startMs"]) ?: return null
        val durationS = finiteJsonNum(obj["durationS"]) ?: return null
        if (startMs < 0 || startMs > MAX_DATE_MS || durationS < 0) return null
        val sportRaw = (obj["sport"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
        val sport = if (sportRaw in SPORTS) sportRaw else "other"
        val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(120) ?: ""
        val notes = (obj["notes"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(SHARE_NOTES_MAX)?.takeIf { it.isNotEmpty() }
        val gear = (obj["gear"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
        val thObj = obj["thresholds"] as? JsonObject
        val th = thObj?.let { t ->
            readThresholds(
                SharedThresholds(
                    ftpW = finiteJsonNum(t["ftpW"])?.let { jsRound(it).toInt() },
                    cpW = finiteJsonNum(t["cpW"])?.let { jsRound(it).toInt() },
                    wPrimeJ = finiteJsonNum(t["wPrimeJ"])?.let { jsRound(it).toInt() },
                    lthrBpm = finiteJsonNum(t["lthrBpm"])?.let { jsRound(it).toInt() },
                    paceSPerKm = finiteJsonNum(t["paceSPerKm"])?.let { jsRound(it).toInt() },
                ),
            )
        }
        return SharedSummary(
            sport = sport,
            name = name,
            startMs = startMs.toLong(),
            durationS = durationS.toLong(),
            distanceM = finiteJsonNum(obj["distanceM"])?.toLong(),
            elevationGainM = finiteJsonNum(obj["elevationGainM"])?.toLong(),
            avgPowerW = finiteJsonNum(obj["avgPowerW"])?.toLong(),
            normalizedPowerW = finiteJsonNum(obj["normalizedPowerW"])?.toLong(),
            avgHrBpm = finiteJsonNum(obj["avgHrBpm"])?.toLong(),
            maxHrBpm = finiteJsonNum(obj["maxHrBpm"])?.toLong(),
            tss = finiteJsonNum(obj["tss"])?.toLong(),
            notes = notes,
            thresholds = th,
            gear = gear,
        )
    }

    fun haversineM(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val r = 6371008.8
        val rad = PI / 180.0
        val dLat = (bLat - aLat) * rad
        val dLon = (bLon - aLon) * rad
        val s1 = sin(dLat / 2.0)
        val s2 = sin(dLon / 2.0)
        val s = s1 * s1 + cos(aLat * rad) * cos(bLat * rad) * s2 * s2
        return 2.0 * r * asin(min(1.0, sqrt(s)))
    }

    private fun hasFix(s: SampleToShare): Boolean {
        val lat = finiteOrNull(s.lat)
        val lon = finiteOrNull(s.lon)
        return lat != null && lon != null && !(lat == 0.0 && lon == 0.0)
    }

    private fun routeMask(samples: List<SampleToShare>, trimM: Int, zones: List<PrivacyZone>): BooleanArray {
        val keep = BooleanArray(samples.size) { hasFix(samples[it]) }
        val idx = samples.indices.filter { keep[it] }

        fun along(order: List<Int>) {
            var d = 0.0
            for (k in order.indices) {
                val curr = order[k]
                if (k > 0) {
                    val a = samples[order[k - 1]]
                    val b = samples[curr]
                    d += haversineM(a.lat!!, a.lon!!, b.lat!!, b.lon!!)
                }
                if (d >= trimM) break
                keep[curr] = false
            }
        }
        if (trimM > 0) {
            along(idx)
            along(idx.asReversed())
        }
        for (i in idx) {
            val s = samples[i]
            if (zones.any { haversineM(it.lat, it.lon, s.lat!!, s.lon!!) <= it.radiusM }) {
                keep[i] = false
            }
        }
        if (keep.count { it } < 2) {
            keep.fill(false)
        }
        return keep
    }

    /**
     * The only way a ride leaves the device. Returns `null` for `"private"`.
     * Fields the audience may not see are omitted (not zeroed).
     */
    fun redactForShare(
        ride: RideToShare,
        samples: List<SampleToShare>,
        audience: String,
        settings: ShareSettings,
    ): RedactedRide? {
        if (audience == "private") return null
        val s = normalizeShareSettings(settings)
        val cats = s.categories[audience]
        val sport = shareSport(ride.sport)
        val roundOpt: (Double?) -> Long? = { finiteOrNull(it)?.let(::jsRound) }

        val notesRaw = ride.notes?.trim()?.take(SHARE_NOTES_MAX) ?: ""
        val thresholds = if (cats.thresholds) {
            val t = ride.thresholds
            t?.let {
                readThresholds(
                    SharedThresholds(
                        ftpW = if (cats.power) it.ftpW else null,
                        cpW = if (cats.power) it.cpW else null,
                        wPrimeJ = if (cats.power) it.wPrimeJ else null,
                        lthrBpm = if (cats.hr) it.lthrBpm else null,
                        paceSPerKm = it.paceSPerKm,
                    ),
                )
            }
        } else {
            null
        }
        val gearRaw = ride.gear?.trim()?.take(80) ?: ""

        val summary = SharedSummary(
            sport = sport,
            name = (ride.name ?: "").trim().take(120),
            startMs = jsRound(ride.startMs),
            durationS = maxOf(0L, jsRound(ride.durationS)),
            distanceM = roundOpt(ride.distanceM),
            elevationGainM = roundOpt(ride.elevationGainM),
            avgPowerW = if (cats.power) roundOpt(ride.avgPowerW) else null,
            normalizedPowerW = if (cats.power) roundOpt(ride.normalizedPowerW) else null,
            avgHrBpm = if (cats.hr) roundOpt(ride.avgHrBpm) else null,
            maxHrBpm = if (cats.hr) roundOpt(ride.maxHrBpm) else null,
            tss = if (cats.load) roundOpt(ride.tss) else null,
            notes = if (audience == "circle" && cats.notes && notesRaw.isNotEmpty()) notesRaw else null,
            thresholds = thresholds,
            gear = if (cats.gear && gearRaw.isNotEmpty()) gearRaw else null,
        )

        val list = samples.filter { it.t.isFinite() }
        val mask = if (cats.gps) routeMask(list, s.trimM, s.zones) else BooleanArray(list.size)
        val out = list.mapIndexed { i, x ->
            val o = linkedMapOf<String, Double>("t" to x.t)
            if (cats.cadence) finiteOrNull(x.cadence)?.let { o["cadence"] = it }
            if (cats.speed) {
                finiteOrNull(x.speed)?.let { o["speed"] = it }
                finiteOrNull(x.distance)?.let { o["distance"] = it }
            }
            if (cats.power) finiteOrNull(x.power)?.let { o["power"] = it }
            if (cats.hr) finiteOrNull(x.heartRate)?.let { o["heartRate"] = it }
            if (cats.dynamics) {
                for (k in DYNAMICS_KEYS) finiteOrNull(x.extras[k])?.let { o[k] = it }
            }
            if (cats.sensors) {
                for (k in SENSOR_KEYS) finiteOrNull(x.extras[k])?.let { o[k] = it }
            }
            // Altitude goes where the position goes; without GPS, everywhere when elevation switch is on.
            if (if (cats.gps) mask[i] else cats.elevation) {
                finiteOrNull(x.altitude)?.let { o["altitude"] = it }
            }
            if (mask[i]) {
                o["lat"] = x.lat!!
                o["lon"] = x.lon!!
            }
            o
        }

        val pauses = ride.pauses
            .filter { it.start >= 0 && it.end > it.start }
            .map { TimeSpan(it.start, it.end) }
        val laps = if (!cats.laps) {
            emptyList()
        } else {
            ride.laps
                .filter { it.start >= 0 && it.end > it.start }
                .map { ShareLap(it.start, it.end, it.trigger?.take(40)) }
        }
        return RedactedRide(
            audience = audience,
            summary = summary,
            samples = out,
            hasRoute = mask.any { it },
            laps = laps,
            pauses = pauses,
        )
    }
}
