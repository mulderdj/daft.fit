package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Challenges (`kind 30009`), awards (`kind 8`), Trophy Case (`kind 10008`),
 * club cards (`kind 30078`), witnesses, polylines, binary QR forms, and invite links.
 * Ported from `src/daft-protocol/challenges.ts`.
 */
data class StageStep(val durationS: Int, val pct: Int)
data class ChallengeEmblem(val shape: String, val color: String)

data class MedalThresholds(
    val bronze: Double? = null,
    val silver: Double? = null,
    val gold: Double? = null,
    val signature: Double? = null,
) {
    operator fun get(tier: String): Double? = when (tier) {
        "bronze" -> bronze
        "silver" -> silver
        "gold" -> gold
        "signature" -> signature
        else -> null
    }
}

sealed interface DateWindow {
    val countEarlierInWindow: Boolean
    data class Dates(val from: String, val to: String, override val countEarlierInWindow: Boolean = false) : DateWindow
    data class Rolling(val days: Int, override val countEarlierInWindow: Boolean = false) : DateWindow
}

data class RideLimits(
    val minDurationS: Int? = null,
    val maxAvgHrBpm: Int? = null,
    val maxAvgHrPctLthr: Int? = null,
    val maxDriftTenths: Int? = null,
    val minWbalPct: Int? = null,
)

data class WorkoutStepV2(
    val d: Int,
    val from: Double,
    val to: Double? = null,
    val unit: String = "pct", // "pct" | "w" | "spk"
)

data class QuestBranch(
    val after: String,
    val whenTiers: List<String>,
    val unlocks: String,
)

sealed interface BlockSpec {
    val kind: String

    data class Totals(
        val metric: String,
        val medals: MedalThresholds,
        val minSessionS: Int? = null,
    ) : BlockSpec {
        override val kind: String = "totals"
    }

    data class Segment(
        val polyline: String? = null,
        val lengthM: Int,
        val startBearingDeg: Int,
        val finishBearingDeg: Int,
        val gateM: Int,
        val corridorM: Int,
        val minCoveragePct: Int,
        val elevation: List<Int>? = null,
        val medals: MedalThresholds,
    ) : BlockSpec {
        override val kind: String = "segment"
    }

    data class BestEffort(
        val scale: String,
        val metric: String,
        val targetWindow: Int,
        val medals: MedalThresholds,
    ) : BlockSpec {
        override val kind: String = "best_effort"
    }

    data class Workout(
        val scale: String,
        val targetType: String,
        val steps: List<WorkoutStepV2>? = null,
        val workoutSha256: String,
        val medals: MedalThresholds,
        val minCompletedPct: Int? = null,
    ) : BlockSpec {
        override val kind: String = "workout"
    }

    data class Quest(
        val mode: String,
        val sameRide: Boolean = false,
        val minParts: Int? = null,
        val parts: List<String>,
        val medalRule: String,
        val fixedTier: String? = null,
        val branches: List<QuestBranch>? = null,
    ) : BlockSpec {
        override val kind: String = "quest"
    }
}

data class ChallengeSpecV2(
    val v: Int = Challenges.CHALLENGE_V2,
    val gv: Int = Challenges.GRADER_V2,
    val env: String? = null,
    val window: DateWindow? = null,
    val limits: RideLimits? = null,
    val block: BlockSpec,
)

data class ChallengeBlobRef(val sha256: String, val kind: String)

data class ChallengeV2Input(
    val id: String,
    val title: String,
    val description: String? = null,
    val sport: String,
    val emblem: ChallengeEmblem? = null,
    val blob: ChallengeBlobRef? = null,
    val spec: ChallengeSpecV2,
)

data class ChallengeRules(
    val id: String,
    val title: String,
    val description: String? = null,
    val tier: String,
    val sport: String,
    val minDurationS: Int? = null,
    val minDistanceM: Int? = null,
    val minClimbM: Int? = null,
    val minSessions: Int? = null,
    val windowDays: Int? = null,
    val minCompliancePct: Int? = null,
    val maxDriftTenths: Int? = null,
    val unlocks: String? = null,
    val emblem: ChallengeEmblem? = null,
    val steps: List<StageStep>? = null,
)

data class Challenge(
    val issuer: String,
    val d: String,
    val coordinate: String,
    val rules: ChallengeRules,
    val event: NostrEvent,
    val version: Int? = null,
    val graderVersion: Int? = null,
    val spec: ChallengeSpecV2? = null,
    val blob: ChallengeBlobRef? = null,
)

data class Proof(
    val v: Int = Challenges.PROOF_VERSION,
    val gv: Int? = null,
    val medal: String? = null,
    val fitSha256Prefix: String,
    val completedAt: String,
    val durationS: Int,
    val compliancePct: Int?,
    val cardiacDriftPct: Double?,
    val minWbalPct: Int?,
    val distanceM: Int? = null,
    val distancePresent: Boolean = false,
    val climbM: Int? = null,
    val climbPresent: Boolean = false,
    val sessions: Int? = null,
    val segmentTimeS: Double? = null,
    val startOffsetS: Double? = null,
    val finishOffsetS: Double? = null,
    val coveragePct: Int? = null,
    val bestValue: Double? = null,
    val totalValue: Double? = null,
    val completedPct: Int? = null,
    val avgHrBpm: Int? = null,
    val sessionHashes: List<String>? = null,
)

data class Witness(val pubkey: String, val sig: String)

data class Award(
    val id: String,
    val athlete: String,
    val coordinate: String,
    val issuer: String,
    val d: String,
    val proof: Proof,
    val proofJson: String,
    val witnesses: List<Witness>,
    val createdAt: Long,
    val event: NostrEvent,
)

data class ClubCardFields(val id: String, val name: String, val emblem: ChallengeEmblem? = null)
data class ClubCard(val issuer: String, val d: String, val card: ClubCardFields, val event: NostrEvent)

data class ChallengePointer(
    val issuer: String,
    val id: String,
    val d: String,
    val coordinate: String,
    val eventId: String,
    val title: String,
    val sport: String,
    val blockKind: String,
    val relayHint: String? = null,
)

sealed interface Invite {
    data class ChallengeInvite(val challenge: Challenge) : Invite
    data class PointerInvite(val pointer: ChallengePointer) : Invite
    data class ClubInvite(val club: ClubCard) : Invite
}

data class LatLon(val lat: Double, val lon: Double)

object Challenges {
    const val CHALLENGE_KIND = 30009
    const val AWARD_KIND = 8
    const val PROFILE_BADGES_KIND = 10008
    const val FOLLOW_SET_KIND = 30000
    const val CLUB_CARD_KIND = 30078
    const val CHALLENGE_D_PREFIX = "daft.fit:challenge:"
    const val CLUB_CARD_D_PREFIX = "daft.fit:club:"
    const val CLUBS_LIST_D = "daft.fit:clubs"
    const val PROOF_VERSION = 1
    const val PROOF_V2 = 2
    const val CHALLENGE_V2 = 2
    const val GRADER_V2 = 2
    const val CONTENT_MAX_BYTES = 8192
    const val INLINE_ASSET_MAX_BYTES = 4096
    const val TITLE_MAX_BYTES = 64
    const val TITLE_MAX_CHARS = 32
    const val DESCRIPTION_MAX_BYTES = 120
    const val DESCRIPTION_V2_MAX_BYTES = 240
    const val MAX_STEPS = 16
    const val MAX_V2_STEPS = 200
    const val CHALLENGE_LINK = "daftfit://challenge?"
    const val CHALLENGE_POINTER_LINK = "daftfit://cp?"
    const val CLUB_LINK = "daftfit://club?"
    const val INVITE_LINK_MAX = 520

    val TIERS = listOf("bronze", "silver", "gold", "signature")
    val SPORTS = listOf("cycling", "running", "multisport")
    val ENVS = listOf("any", "indoor", "outdoor")
    val EMBLEMS = listOf("circle", "hexagon", "shield", "diamond", "chevron", "triangle")
    val BLOCK_KINDS = listOf("totals", "segment", "best_effort", "workout", "quest")
    val TOTAL_METRICS = listOf("distance_m", "duration_s", "climb_m", "work_kj", "tss", "sessions", "streak_days")
    val BEST_METRICS = listOf("power_w", "power_wkg", "power_pct_ftp", "run_distance_s", "run_gap_pct_cs")
    val SCALES = listOf("absolute", "personal")
    val QUEST_MODES = listOf("all", "any", "ordered")
    val MEDAL_RULES = listOf("lowest", "fixed")

    private const val COMPACT_VERSION = 1
    private const val COMPACT_V2_VERSION = 2
    private const val POINTER_VERSION = 1
    private const val CLUB_COMPACT_VERSION = 1

    private const val F_DURATION = 1
    private const val F_SESSIONS = 2
    private const val F_COMPLIANCE = 4
    private const val F_DRIFT = 8
    private const val F_UNLOCKS = 16
    private const val F_EMBLEM = 32
    private const val F_STEPS = 64
    private const val F_DESCRIPTION = 128
    private const val F_DISTANCE = 256
    private const val F_CLIMB = 512

    private const val F2_EMBLEM = 1
    private const val F2_DESCRIPTION = 2
    private const val F2_RAW_JSON = 4
    private const val F2_ENV = 8
    private const val F2_WINDOW_DATES = 16
    private const val F2_WINDOW_ROLLING = 32
    private const val F2_COUNT_EARLIER = 64
    private const val F2_LIMITS = 128

    private const val FLIM_DURATION = 1
    private const val FLIM_HR_BPM = 2
    private const val FLIM_HR_LTHR = 4
    private const val FLIM_DRIFT = 8
    private const val FLIM_WBAL = 16

    private val COLOR_RE = Regex("""^#[0-9a-f]{6}$""")
    private val HEX12_RE = Regex("""^[0-9a-f]{12}$""")
    private val UINT_RE = Regex("""^(0|[1-9][0-9]*)$""")
    private val DRIFT_RE = Regex("""^(0|[1-9][0-9]*)(\.[1-9])?$""")
    private val ISO_RE = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$""")
    private val DAY_RE = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val COORD_RE = Regex("""^30009:([0-9a-f]{64}):(daft\.fit:challenge:[0-9a-f]{16})$""")
    private val RELAY_HINT_RE = Regex("""^wss?://[^\s/?#@]+$""", RegexOption.IGNORE_CASE)

    private class ChallengeError(msg: String) : IllegalArgumentException(msg)
    private fun bad(m: String): Nothing = throw ChallengeError(m)
    private fun utf8Len(s: String): Int = s.encodeToByteArray().size
    private fun codePointCount(s: String): Int {
        var count = 0
        var i = 0
        while (i < s.length) {
            i += if (s[i].isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 2 else 1
            count++
        }
        return count
    }

    private fun jsNum(x: Double): String {
        if (x == 0.0) return "0"
        return if (x % 1.0 == 0.0 && kotlin.math.abs(x) < 1e15) x.toLong().toString() else x.toString()
    }

    private fun driftText(tenths: Int): String =
        if (tenths % 10 == 0) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"

    private fun numIn(x: Double?, lo: Double, hi: Double, scale: Double = 10.0): Boolean =
        x != null && x.isFinite() && x >= lo && x <= hi && SharePrivacy.jsRound(x * scale) / scale == x

    fun readCoordinate(coordinate: String?): Pair<String, String>? {
        val m = COORD_RE.matchEntire(coordinate ?: return null) ?: return null
        return m.groupValues[1] to m.groupValues[2]
    }

    fun checkRules(r: ChallengeRules): ChallengeRules {
        if (!ProtocolValidation.isHex16(r.id)) bad("Bad challenge id")
        if (r.title.isBlank() || r.title != r.title.trim() || utf8Len(r.title) > TITLE_MAX_BYTES || codePointCount(r.title) > TITLE_MAX_CHARS) {
            bad("Bad title")
        }
        if (r.description != null && (r.description.isEmpty() || utf8Len(r.description) > DESCRIPTION_MAX_BYTES)) {
            bad("Bad description")
        }
        if (r.tier !in TIERS) bad("Bad tier")
        if (r.sport !in SPORTS) bad("Bad sport")
        if (r.minDurationS != null && r.minDurationS !in 60..86_400) bad("Bad minimum duration")
        if (r.minDistanceM != null && r.minDistanceM !in 1000..1_000_000) bad("Bad minimum distance")
        if (r.minClimbM != null && r.minClimbM !in 50..20_000) bad("Bad minimum climb")
        if ((r.minSessions == null) != (r.windowDays == null)) bad("Sessions need a window")
        if (r.minSessions != null && r.minSessions !in 2..60) bad("Bad session count")
        if (r.windowDays != null && r.windowDays !in 1..365) bad("Bad window")
        if (r.minCompliancePct != null && r.minCompliancePct !in 1..100) bad("Bad compliance")
        if (r.maxDriftTenths != null && r.maxDriftTenths !in 0..500) bad("Bad drift")
        if (r.unlocks != null && (!ProtocolValidation.isHex16(r.unlocks) || r.unlocks == r.id)) bad("Bad next stage")
        if (r.emblem != null && (r.emblem.shape !in EMBLEMS || !COLOR_RE.matches(r.emblem.color))) bad("Bad emblem")
        if (r.steps != null && (r.steps.isEmpty() || r.steps.size > MAX_STEPS || r.steps.any { it.durationS !in 10..7200 || it.pct !in 30..200 })) {
            bad("Bad stage workout")
        }
        if (r.minDurationS == null && r.minDistanceM == null && r.minClimbM == null &&
            r.minSessions == null && r.minCompliancePct == null && r.maxDriftTenths == null
        ) bad("A challenge needs at least one goal")
        return r
    }

    fun buildChallengeTemplate(rules: ChallengeRules, createdAt: Long): NostrEventTemplate {
        val r = checkRules(rules)
        if (createdAt !in 0L..0xFFFFFFFFL) bad("Bad time")
        val tags = ArrayList<List<String>>()
        tags.add(listOf("d", "$CHALLENGE_D_PREFIX${r.id}"))
        tags.add(listOf("name", r.title))
        r.description?.let { tags.add(listOf("description", it)) }
        tags.add(listOf("tier", r.tier))
        tags.add(listOf("sport", r.sport))
        r.minDurationS?.let { tags.add(listOf("min_duration_s", it.toString())) }
        r.minDistanceM?.let { tags.add(listOf("min_distance_m", it.toString())) }
        r.minClimbM?.let { tags.add(listOf("min_climb_m", it.toString())) }
        r.minSessions?.let {
            tags.add(listOf("min_sessions", it.toString()))
            tags.add(listOf("window_days", r.windowDays.toString()))
        }
        r.minCompliancePct?.let { tags.add(listOf("min_compliance_pct", it.toString())) }
        r.maxDriftTenths?.let { tags.add(listOf("max_drift_pct", driftText(it))) }
        r.unlocks?.let { tags.add(listOf("unlocks", it)) }
        r.emblem?.let { tags.add(listOf("emblem", it.shape, it.color)) }
        for (s in r.steps ?: emptyList()) tags.add(listOf("step", s.durationS.toString(), s.pct.toString()))
        return NostrEventTemplate(CHALLENGE_KIND, createdAt, tags, "")
    }

    fun encodePolyline(points: List<LatLon>): String {
        if (points.size < 2) bad("Segment needs at least 2 points")
        var prevLat = 0
        var prevLon = 0
        val out = StringBuilder()
        fun put(delta: Int) {
            var v = if (delta < 0) (delta shl 1).inv() else (delta shl 1)
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1F)) + 63).toChar())
                v = v ushr 5
            }
            out.append((v + 63).toChar())
        }
        for (p in points) {
            if (!p.lat.isFinite() || !p.lon.isFinite() || kotlin.math.abs(p.lat) > 90.0 || kotlin.math.abs(p.lon) > 180.0 || (p.lat == 0.0 && p.lon == 0.0)) {
                bad("Bad coordinate")
            }
            val lat = SharePrivacy.jsRound(p.lat * 1e5).toInt()
            val lon = SharePrivacy.jsRound(p.lon * 1e5).toInt()
            put(lat - prevLat)
            put(lon - prevLon)
            prevLat = lat
            prevLon = lon
        }
        return out.toString()
    }

    fun decodePolyline(encoded: String): List<LatLon> {
        if (encoded.length < 2) bad("Bad polyline")
        val out = ArrayList<LatLon>()
        var i = 0
        var lat = 0
        var lon = 0
        fun next(): Int {
            var result = 0
            var shift = 0
            var b: Int
            do {
                if (i >= encoded.length) bad("Truncated polyline")
                b = encoded[i++].code - 63
                if (b !in 0..63) bad("Bad polyline character")
                result = result or ((b and 0x1F) shl shift)
                shift += 5
                if (shift > 35) bad("Polyline overflow")
            } while (b >= 0x20)
            return if ((result and 1) != 0) (result ushr 1).inv() else (result ushr 1)
        }
        while (i < encoded.length) {
            lat += next()
            lon += next()
            val pLat = lat / 1e5
            val pLon = lon / 1e5
            if (kotlin.math.abs(pLat) > 90.0 || kotlin.math.abs(pLon) > 180.0 || (pLat == 0.0 && pLon == 0.0)) {
                bad("Out-of-range polyline point")
            }
            out.add(LatLon(pLat, pLon))
        }
        if (out.size < 2) bad("Segment needs at least 2 points")
        return out
    }

    fun bearingDeg(a: LatLon, b: LatLon): Int {
        val rad = PI / 180.0
        val dLon = (b.lon - a.lon) * rad
        val y = sin(dLon) * cos(b.lat * rad)
        val x = cos(a.lat * rad) * sin(b.lat * rad) - sin(a.lat * rad) * cos(b.lat * rad) * cos(dLon)
        val deg = ((atan2(y, x) * 180.0) / PI + 360.0) % 360.0
        return (SharePrivacy.jsRound(deg) % 360L).toInt()
    }

    private fun workoutStepJson(s: WorkoutStepV2): String = buildString {
        append("{\"d\":").append(s.d).append(",\"from\":").append(jsNum(s.from))
        if (s.to != null && s.to != s.from) append(",\"to\":").append(jsNum(s.to))
        if (s.unit != "pct") append(",\"unit\":").append(Nip01.escapeJsonString(s.unit))
        append('}')
    }

    /** Workout steps as they are hashed and stored as a file. */
    fun workoutStepsJson(steps: List<WorkoutStepV2>): String = "[" + steps.joinToString(",") { workoutStepJson(it) } + "]"

    fun workoutStepsSha256(steps: List<WorkoutStepV2>): String =
        ByteEncoding.bytesToHex(CryptoPrimitives.sha256(workoutStepsJson(steps).encodeToByteArray()))

    private fun canonicalMedals(m: MedalThresholds, lowerIsBetter: Boolean = false, scale: Double = 1.0): MedalThresholds {
        val lo = if (scale == 1.0) 1.0 else 1.0 / scale
        val b = m.bronze?.also { if (!numIn(it, lo, 100_000_000.0, scale)) bad("Bad bronze threshold") }
        val s = m.silver?.also { if (!numIn(it, lo, 100_000_000.0, scale)) bad("Bad silver threshold") }
        val g = m.gold?.also { if (!numIn(it, lo, 100_000_000.0, scale)) bad("Bad gold threshold") }
        val sig = m.signature?.also { if (!numIn(it, lo, 100_000_000.0, scale)) bad("Bad signature threshold") }
        val count = listOfNotNull(b, s, g, sig).size
        if (count == 0) bad("At least one medal threshold is required")
        if (sig != null && count > 1) bad("Signature medal stands alone")
        val ordered = listOfNotNull(b, s, g)
        for (i in 1 until ordered.size) {
            if (lowerIsBetter) {
                if (!(ordered[i] < ordered[i - 1])) bad("Medal thresholds out of order")
            } else {
                if (!(ordered[i] > ordered[i - 1])) bad("Medal thresholds out of order")
            }
        }
        return MedalThresholds(b, s, g, sig)
    }

    private fun medalsJson(m: MedalThresholds): String = buildString {
        append('{')
        var first = true
        fun put(k: String, v: Double?) {
            if (v == null) return
            if (!first) append(',')
            first = false
            append('"').append(k).append("\":").append(jsNum(v))
        }
        put("bronze", m.bronze); put("silver", m.silver); put("gold", m.gold); put("signature", m.signature)
        append('}')
    }

    private fun validIsoDay(day: String): Boolean {
        if (!DAY_RE.matches(day)) return false
        val y = day.substring(0, 4).toIntOrNull() ?: return false
        val m = day.substring(5, 7).toIntOrNull() ?: return false
        val d = day.substring(8, 10).toIntOrNull() ?: return false
        if (m !in 1..12 || d < 1) return false
        val leap = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)
        val dim = when (m) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        return d <= dim
    }

    private fun checkBlock(b: BlockSpec, blob: ChallengeBlobRef?): BlockSpec = when (b) {
        is BlockSpec.Totals -> {
            if (b.metric !in TOTAL_METRICS) bad("Bad totals metric")
            if (b.minSessionS != null && b.minSessionS !in 60..86_400) bad("Bad minSessionS")
            b.copy(medals = canonicalMedals(b.medals, lowerIsBetter = false, scale = 1.0))
        }
        is BlockSpec.Segment -> {
            if (b.polyline != null) {
                if (utf8Len(b.polyline) > INLINE_ASSET_MAX_BYTES) bad("Inline polyline exceeds 4 KB budget: use blob reference")
                decodePolyline(b.polyline)
            } else if (blob?.kind != "segment") {
                bad("Segment needs inline polyline or segment blob")
            }
            if (b.lengthM !in 50..200_000) bad("Bad segment length")
            if (b.startBearingDeg !in 0..359 || b.finishBearingDeg !in 0..359) bad("Bad segment bearing")
            if (b.gateM !in 10..50 || b.corridorM !in 10..80 || b.minCoveragePct !in 80..100) bad("Bad segment tolerances")
            if (b.elevation != null && (b.elevation.size !in 2..120 || b.elevation.any { it !in -500..9000 })) bad("Bad segment elevation")
            b.copy(medals = canonicalMedals(b.medals, lowerIsBetter = true, scale = 10.0))
        }
        is BlockSpec.BestEffort -> {
            if (b.scale !in SCALES || b.metric !in BEST_METRICS) bad("Bad best_effort scale or metric")
            val personalMetric = b.metric == "power_pct_ftp" || b.metric == "run_gap_pct_cs"
            if ((b.scale == "personal") != personalMetric) bad("Scale does not match best_effort metric")
            val winRange = if (b.metric == "run_distance_s") 100..100_000 else 5..86_400
            if (b.targetWindow !in winRange) bad("Bad targetWindow")
            val lowerIsBetter = b.metric == "run_distance_s"
            val decScale = if (b.metric == "power_wkg") 100.0 else 10.0
            b.copy(medals = canonicalMedals(b.medals, lowerIsBetter, decScale))
        }
        is BlockSpec.Workout -> {
            if (b.scale !in SCALES || b.targetType !in setOf("power", "pace")) bad("Bad workout scale or targetType")
            if (!ProtocolValidation.isSha256Hex(b.workoutSha256)) bad("Bad workoutSha256")
            val cleanSteps = b.steps?.let { list ->
                if (list.isEmpty() || list.size > MAX_V2_STEPS) bad("Bad workout steps")
                val mapped = list.map { s ->
                    if (s.unit !in setOf("pct", "w", "spk")) bad("Bad step unit")
                    if ((b.scale == "personal") != (s.unit == "pct")) bad("Step unit does not match workout scale")
                    if (s.unit == "w" && b.targetType != "power") bad("Watt step requires power workout")
                    if (s.unit == "spk" && b.targetType != "pace") bad("Pace step requires pace workout")
                    val hi = when (s.unit) { "pct" -> 250.0; "w" -> 2500.0; else -> 1200.0 }
                    val lo = if (s.unit == "spk") 90.0 else 20.0
                    if (s.d !in 5..14_400 || !numIn(s.from, lo, hi, 10.0)) bad("Step out of range")
                    if (s.to != null && !numIn(s.to, lo, hi, 10.0)) bad("Ramp target out of range")
                    WorkoutStepV2(s.d, s.from, s.to?.takeIf { it != s.from }, s.unit)
                }
                val stepsJson = "[" + mapped.joinToString(",") { workoutStepJson(it) } + "]"
                if (utf8Len(stepsJson) > INLINE_ASSET_MAX_BYTES) bad("Inline workout steps exceed 4 KB budget: use blob reference")
                if (workoutStepsSha256(mapped) != b.workoutSha256) bad("workoutSha256 does not match steps")
                mapped
            } ?: run {
                if (blob?.kind != "workout") bad("Workout needs inline steps or workout blob")
                null
            }
            if (b.minCompletedPct != null && b.minCompletedPct !in 50..100) bad("Bad minCompletedPct")
            val medals = canonicalMedals(b.medals, lowerIsBetter = false, scale = 1.0)
            listOfNotNull(medals.bronze, medals.silver, medals.gold, medals.signature).forEach {
                if (it !in 1.0..100.0) bad("Workout compliance medal must be 1..100")
            }
            b.copy(steps = cleanSteps, medals = medals)
        }
        is BlockSpec.Quest -> {
            if (b.mode !in QUEST_MODES || b.medalRule !in MEDAL_RULES) bad("Bad quest mode or medalRule")
            if (b.parts.size !in 2..12 || b.parts.toSet().size != b.parts.size || b.parts.any { !COORD_RE.matches(it) }) {
                bad("Bad quest parts")
            }
            if (b.sameRide && b.mode != "all") bad("sameRide is only valid on mode=all quests")
            if (b.mode == "any") {
                if (b.minParts == null || b.minParts !in 1..b.parts.size) bad("Quest mode=any needs minParts")
            } else if (b.minParts != null) {
                bad("minParts only allowed on mode=any")
            }
            if (b.medalRule == "fixed") {
                if (b.fixedTier == null || b.fixedTier !in TIERS) bad("fixed medalRule requires fixedTier")
            } else if (b.fixedTier != null) {
                bad("fixedTier only allowed when medalRule=fixed")
            }
            val cleanBranches = b.branches?.let { list ->
                if (list.isEmpty() || list.size > 24) bad("Bad quest branches")
                list.map { br ->
                    if (br.after !in b.parts || !COORD_RE.matches(br.unlocks)) bad("Bad branch target")
                    if (br.whenTiers.isEmpty() || br.whenTiers.any { it !in TIERS }) bad("Bad branch condition")
                    QuestBranch(br.after, br.whenTiers.distinct(), br.unlocks)
                }
            }
            b.copy(branches = cleanBranches)
        }
    }

    fun checkSpecV2(spec: ChallengeSpecV2, blob: ChallengeBlobRef? = null): ChallengeSpecV2 {
        if (spec.v != CHALLENGE_V2 || spec.gv != GRADER_V2) bad("Bad spec version")
        if (spec.env != null && spec.env !in ENVS) bad("Bad env")
        if (spec.limits != null && spec.block is BlockSpec.Quest) bad("Quests cannot carry per-ride limits")
        val env = spec.env?.takeIf { it != "any" }
        val window = when (val w = spec.window) {
            null -> null
            is DateWindow.Dates -> {
                if (!validIsoDay(w.from) || !validIsoDay(w.to) || w.to < w.from) bad("Bad date range")
                w
            }
            is DateWindow.Rolling -> {
                if (w.days !in 1..365) bad("Bad rolling window")
                w
            }
        }
        val limits = spec.limits?.let { l ->
            l.minDurationS?.let { if (it !in 60..86_400) bad("Bad minDurationS") }
            l.maxAvgHrBpm?.let { if (it !in 60..230) bad("Bad maxAvgHrBpm") }
            l.maxAvgHrPctLthr?.let { if (it !in 50..120) bad("Bad maxAvgHrPctLthr") }
            l.maxDriftTenths?.let { if (it !in 0..500) bad("Bad maxDriftTenths") }
            l.minWbalPct?.let { if (it !in 0..100) bad("Bad minWbalPct") }
            if (l.minDurationS == null && l.maxAvgHrBpm == null && l.maxAvgHrPctLthr == null && l.maxDriftTenths == null && l.minWbalPct == null) {
                bad("Empty limits")
            }
            l
        }
        return ChallengeSpecV2(v = 2, gv = 2, env = env, window = window, limits = limits, block = checkBlock(spec.block, blob))
    }

    fun canonicalSpecV2(spec: ChallengeSpecV2, blob: ChallengeBlobRef? = null): String {
        val n = checkSpecV2(spec, blob)
        val s = buildString {
            append("{\"v\":2,\"gv\":2")
            n.env?.let { append(",\"env\":").append(Nip01.escapeJsonString(it)) }
            n.window?.let { w ->
                append(",\"window\":")
                when (w) {
                    is DateWindow.Dates -> {
                        append("{\"kind\":\"dates\",\"from\":").append(Nip01.escapeJsonString(w.from))
                        append(",\"to\":").append(Nip01.escapeJsonString(w.to))
                        if (w.countEarlierInWindow) append(",\"countEarlierInWindow\":true")
                        append('}')
                    }
                    is DateWindow.Rolling -> {
                        append("{\"kind\":\"rolling\",\"days\":").append(w.days)
                        if (w.countEarlierInWindow) append(",\"countEarlierInWindow\":true")
                        append('}')
                    }
                }
            }
            n.limits?.let { l ->
                append(",\"limits\":{")
                var first = true
                fun put(k: String, v: Int?) {
                    if (v == null) return
                    if (!first) append(',')
                    first = false
                    append('"').append(k).append("\":").append(v)
                }
                put("minDurationS", l.minDurationS)
                put("maxAvgHrBpm", l.maxAvgHrBpm)
                put("maxAvgHrPctLthr", l.maxAvgHrPctLthr)
                put("maxDriftTenths", l.maxDriftTenths)
                put("minWbalPct", l.minWbalPct)
                append('}')
            }
            append(",\"block\":")
            when (val b = n.block) {
                is BlockSpec.Totals -> {
                    append("{\"kind\":\"totals\",\"metric\":").append(Nip01.escapeJsonString(b.metric))
                    append(",\"medals\":").append(medalsJson(b.medals))
                    b.minSessionS?.let { append(",\"minSessionS\":").append(it) }
                    append('}')
                }
                is BlockSpec.Segment -> {
                    append("{\"kind\":\"segment\"")
                    b.polyline?.let { append(",\"polyline\":").append(Nip01.escapeJsonString(it)) }
                    append(",\"lengthM\":").append(b.lengthM)
                    append(",\"startBearingDeg\":").append(b.startBearingDeg)
                    append(",\"finishBearingDeg\":").append(b.finishBearingDeg)
                    append(",\"gateM\":").append(b.gateM)
                    append(",\"corridorM\":").append(b.corridorM)
                    append(",\"minCoveragePct\":").append(b.minCoveragePct)
                    b.elevation?.let { append(",\"elevation\":[").append(it.joinToString(",")).append(']') }
                    append(",\"medals\":").append(medalsJson(b.medals))
                    append('}')
                }
                is BlockSpec.BestEffort -> {
                    append("{\"kind\":\"best_effort\",\"scale\":").append(Nip01.escapeJsonString(b.scale))
                    append(",\"metric\":").append(Nip01.escapeJsonString(b.metric))
                    append(",\"targetWindow\":").append(b.targetWindow)
                    append(",\"medals\":").append(medalsJson(b.medals))
                    append('}')
                }
                is BlockSpec.Workout -> {
                    append("{\"kind\":\"workout\",\"scale\":").append(Nip01.escapeJsonString(b.scale))
                    append(",\"targetType\":").append(Nip01.escapeJsonString(b.targetType))
                    b.steps?.let { append(",\"steps\":[").append(it.joinToString(",") { st -> workoutStepJson(st) }).append(']') }
                    append(",\"workoutSha256\":").append(Nip01.escapeJsonString(b.workoutSha256))
                    append(",\"medals\":").append(medalsJson(b.medals))
                    b.minCompletedPct?.let { append(",\"minCompletedPct\":").append(it) }
                    append('}')
                }
                is BlockSpec.Quest -> {
                    append("{\"kind\":\"quest\",\"mode\":").append(Nip01.escapeJsonString(b.mode))
                    if (b.sameRide) append(",\"sameRide\":true")
                    b.minParts?.let { append(",\"minParts\":").append(it) }
                    append(",\"parts\":[").append(b.parts.joinToString(",") { Nip01.escapeJsonString(it) }).append(']')
                    append(",\"medalRule\":").append(Nip01.escapeJsonString(b.medalRule))
                    b.fixedTier?.let { append(",\"fixedTier\":").append(Nip01.escapeJsonString(it)) }
                    b.branches?.let { list ->
                        append(",\"branches\":[")
                        append(list.joinToString(",") { br ->
                            "{\"after\":${Nip01.escapeJsonString(br.after)},\"when\":[${br.whenTiers.joinToString(",") { Nip01.escapeJsonString(it) }}],\"unlocks\":${Nip01.escapeJsonString(br.unlocks)}}"
                        })
                        append(']')
                    }
                    append('}')
                }
            }
            append('}')
        }
        if (utf8Len(s) >= CONTENT_MAX_BYTES) bad("Challenge definition exceeds 8 KB content limit")
        return s
    }

    fun primaryTierOf(spec: ChallengeSpecV2): String = when (val b = spec.block) {
        is BlockSpec.Quest -> if (b.medalRule == "fixed" && b.fixedTier != null) b.fixedTier else "gold"
        is BlockSpec.Totals -> tierFromMedals(b.medals)
        is BlockSpec.Segment -> tierFromMedals(b.medals)
        is BlockSpec.BestEffort -> tierFromMedals(b.medals)
        is BlockSpec.Workout -> tierFromMedals(b.medals)
    }

    private fun tierFromMedals(m: MedalThresholds): String = when {
        m.signature != null -> "signature"
        m.gold != null -> "gold"
        m.silver != null -> "silver"
        else -> "bronze"
    }

    fun buildChallengeV2Template(input: ChallengeV2Input, createdAt: Long): NostrEventTemplate {
        if (!ProtocolValidation.isHex16(input.id)) bad("Bad challenge id")
        if (input.title.isBlank() || input.title != input.title.trim() || utf8Len(input.title) > TITLE_MAX_BYTES || codePointCount(input.title) > TITLE_MAX_CHARS) {
            bad("Bad title")
        }
        if (input.description != null && (input.description.isEmpty() || utf8Len(input.description) > DESCRIPTION_V2_MAX_BYTES)) {
            bad("Bad description")
        }
        if (input.sport !in SPORTS) bad("Bad sport")
        if (input.emblem != null && (input.emblem.shape !in EMBLEMS || !COLOR_RE.matches(input.emblem.color))) bad("Bad emblem")
        if (input.blob != null && (!ProtocolValidation.isSha256Hex(input.blob.sha256) || input.blob.kind !in setOf("segment", "workout"))) {
            bad("Bad blob reference")
        }
        if (createdAt !in 0L..0xFFFFFFFFL) bad("Bad time")
        val normalized = checkSpecV2(input.spec, input.blob)
        val content = canonicalSpecV2(normalized, input.blob)
        val tags = ArrayList<List<String>>()
        tags.add(listOf("d", "$CHALLENGE_D_PREFIX${input.id}"))
        tags.add(listOf("v", "2"))
        tags.add(listOf("grader_v", "2"))
        tags.add(listOf("name", input.title))
        input.description?.let { tags.add(listOf("description", it)) }
        tags.add(listOf("block", normalized.block.kind))
        tags.add(listOf("sport", input.sport))
        normalized.env?.let { tags.add(listOf("env", it)) }
        input.emblem?.let { tags.add(listOf("emblem", it.shape, it.color)) }
        input.blob?.let { tags.add(listOf("blob", it.sha256, it.kind)) }
        return NostrEventTemplate(CHALLENGE_KIND, createdAt, tags, content)
    }

    private fun parseMedals(el: JsonElement?): MedalThresholds {
        val obj = el as? JsonObject ?: bad("Bad medals")
        val allowed = setOf("bronze", "silver", "gold", "signature")
        for (k in obj.keys) if (k !in allowed) bad("Unknown medals field: $k")
        fun d(k: String) = (obj[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        return MedalThresholds(d("bronze"), d("silver"), d("gold"), d("signature"))
    }

    /** A v2 spec from its JSON; throws when it isn't one. Values are checked by [checkSpecV2]. */
    fun parseSpecV2(jsonText: String): ChallengeSpecV2 {
        val obj = Nip01.json.parseToJsonElement(jsonText) as? JsonObject ?: bad("Bad v2 spec")
        val allowed = setOf("v", "gv", "env", "window", "limits", "block")
        for (k in obj.keys) if (k !in allowed) bad("Unknown spec field: $k")
        val v = (obj["v"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: bad("Bad spec version")
        val gv = (obj["gv"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: bad("Bad spec version")
        val env = (obj["env"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val window = (obj["window"] as? JsonObject)?.let { wo ->
            when ((wo["kind"] as? JsonPrimitive)?.contentOrNull) {
                "dates" -> {
                    for (k in wo.keys) if (k !in setOf("kind", "from", "to", "countEarlierInWindow")) bad("Unknown window field: $k")
                    DateWindow.Dates(
                        from = (wo["from"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad date range"),
                        to = (wo["to"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad date range"),
                        countEarlierInWindow = (wo["countEarlierInWindow"] as? JsonPrimitive)?.booleanOrNull == true,
                    )
                }
                "rolling" -> {
                    for (k in wo.keys) if (k !in setOf("kind", "days", "countEarlierInWindow")) bad("Unknown window field: $k")
                    DateWindow.Rolling(
                        days = (wo["days"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: bad("Bad rolling window"),
                        countEarlierInWindow = (wo["countEarlierInWindow"] as? JsonPrimitive)?.booleanOrNull == true,
                    )
                }
                else -> bad("Bad window kind")
            }
        }
        val limits = (obj["limits"] as? JsonObject)?.let { lo ->
            val lAllowed = setOf("minDurationS", "maxAvgHrBpm", "maxAvgHrPctLthr", "maxDriftTenths", "minWbalPct")
            for (k in lo.keys) if (k !in lAllowed) bad("Unknown limits field: $k")
            RideLimits(
                minDurationS = (lo["minDurationS"] as? JsonPrimitive)?.intOrNull,
                maxAvgHrBpm = (lo["maxAvgHrBpm"] as? JsonPrimitive)?.intOrNull,
                maxAvgHrPctLthr = (lo["maxAvgHrPctLthr"] as? JsonPrimitive)?.intOrNull,
                maxDriftTenths = (lo["maxDriftTenths"] as? JsonPrimitive)?.intOrNull,
                minWbalPct = (lo["minWbalPct"] as? JsonPrimitive)?.intOrNull,
            )
        }
        val bo = obj["block"] as? JsonObject ?: bad("Bad block")
        val block: BlockSpec = when ((bo["kind"] as? JsonPrimitive)?.contentOrNull) {
            "totals" -> {
                for (k in bo.keys) if (k !in setOf("kind", "metric", "medals", "minSessionS")) bad("Unknown totals field: $k")
                BlockSpec.Totals(
                    metric = (bo["metric"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad totals metric"),
                    medals = parseMedals(bo["medals"]),
                    minSessionS = (bo["minSessionS"] as? JsonPrimitive)?.intOrNull,
                )
            }
            "segment" -> {
                for (k in bo.keys) if (k !in setOf("kind", "polyline", "lengthM", "startBearingDeg", "finishBearingDeg", "gateM", "corridorM", "minCoveragePct", "elevation", "medals")) bad("Unknown segment field: $k")
                BlockSpec.Segment(
                    polyline = (bo["polyline"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull,
                    lengthM = (bo["lengthM"] as? JsonPrimitive)?.intOrNull ?: bad("Bad segment length"),
                    startBearingDeg = (bo["startBearingDeg"] as? JsonPrimitive)?.intOrNull ?: bad("Bad segment bearing"),
                    finishBearingDeg = (bo["finishBearingDeg"] as? JsonPrimitive)?.intOrNull ?: bad("Bad segment bearing"),
                    gateM = (bo["gateM"] as? JsonPrimitive)?.intOrNull ?: bad("Bad segment tolerances"),
                    corridorM = (bo["corridorM"] as? JsonPrimitive)?.intOrNull ?: bad("Bad segment tolerances"),
                    minCoveragePct = (bo["minCoveragePct"] as? JsonPrimitive)?.intOrNull ?: bad("Bad segment tolerances"),
                    elevation = (bo["elevation"] as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull ?: bad("Bad segment elevation") },
                    medals = parseMedals(bo["medals"]),
                )
            }
            "best_effort" -> {
                for (k in bo.keys) if (k !in setOf("kind", "scale", "metric", "targetWindow", "medals")) bad("Unknown best_effort field: $k")
                BlockSpec.BestEffort(
                    scale = (bo["scale"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad best_effort scale"),
                    metric = (bo["metric"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad best_effort metric"),
                    targetWindow = (bo["targetWindow"] as? JsonPrimitive)?.intOrNull ?: bad("Bad targetWindow"),
                    medals = parseMedals(bo["medals"]),
                )
            }
            "workout" -> {
                for (k in bo.keys) if (k !in setOf("kind", "scale", "targetType", "steps", "workoutSha256", "medals", "minCompletedPct")) bad("Unknown workout field: $k")
                val steps = (bo["steps"] as? JsonArray)?.map { el ->
                    val so = el as? JsonObject ?: bad("Bad workout step")
                    for (k in so.keys) if (k !in setOf("d", "from", "to", "unit")) bad("Unknown step field: $k")
                    WorkoutStepV2(
                        d = (so["d"] as? JsonPrimitive)?.intOrNull ?: bad("Bad step duration"),
                        from = (so["from"] as? JsonPrimitive)?.doubleOrNull ?: bad("Bad step from"),
                        to = (so["to"] as? JsonPrimitive)?.doubleOrNull,
                        unit = (so["unit"] as? JsonPrimitive)?.contentOrNull ?: "pct",
                    )
                }
                BlockSpec.Workout(
                    scale = (bo["scale"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad workout scale"),
                    targetType = (bo["targetType"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad targetType"),
                    steps = steps,
                    workoutSha256 = (bo["workoutSha256"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad workoutSha256"),
                    medals = parseMedals(bo["medals"]),
                    minCompletedPct = (bo["minCompletedPct"] as? JsonPrimitive)?.intOrNull,
                )
            }
            "quest" -> {
                for (k in bo.keys) if (k !in setOf("kind", "mode", "sameRide", "minParts", "parts", "medalRule", "fixedTier", "branches")) bad("Unknown quest field: $k")
                val branches = (bo["branches"] as? JsonArray)?.map { el ->
                    val bro = el as? JsonObject ?: bad("Bad branch")
                    for (k in bro.keys) if (k !in setOf("after", "when", "unlocks")) bad("Unknown branch field: $k")
                    QuestBranch(
                        after = (bro["after"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad branch"),
                        whenTiers = (bro["when"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull ?: bad("Bad branch") } ?: bad("Bad branch"),
                        unlocks = (bro["unlocks"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad branch"),
                    )
                }
                BlockSpec.Quest(
                    mode = (bo["mode"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad quest mode"),
                    sameRide = (bo["sameRide"] as? JsonPrimitive)?.booleanOrNull == true,
                    minParts = (bo["minParts"] as? JsonPrimitive)?.intOrNull,
                    parts = (bo["parts"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull ?: bad("Bad quest parts") } ?: bad("Bad quest parts"),
                    medalRule = (bo["medalRule"] as? JsonPrimitive)?.contentOrNull ?: bad("Bad medalRule"),
                    fixedTier = (bo["fixedTier"] as? JsonPrimitive)?.contentOrNull,
                    branches = branches,
                )
            }
            else -> bad("Bad block kind")
        }
        return ChallengeSpecV2(v, gv, env, window, limits, block)
    }

    private fun parseChallengeV2(checked: NostrEvent): Challenge? {
        if (checked.content.isEmpty() || utf8Len(checked.content) >= CONTENT_MAX_BYTES) return null
        fun one(name: String): List<String>? {
            val hits = checked.tags.filter { it.firstOrNull() == name }
            if (hits.size > 1) bad("Repeated tag")
            return hits.firstOrNull()
        }
        val d = one("d")?.getOrNull(1) ?: ""
        if (!d.startsWith(CHALLENGE_D_PREFIX)) return null
        if (one("v")?.getOrNull(1) != "2" || one("grader_v")?.getOrNull(1) != "2") return null
        val blobTag = one("blob")
        val blob = blobTag?.let {
            val sha = it.getOrNull(1)
            val kind = it.getOrNull(2)
            if (it.size == 3 && ProtocolValidation.isSha256Hex(sha) && kind in setOf("segment", "workout")) {
                ChallengeBlobRef(sha!!, kind!!)
            } else bad("Bad blob tag")
        }
        val normalized = checkSpecV2(parseSpecV2(checked.content), blob)
        if (canonicalSpecV2(normalized, blob) != checked.content) return null
        val id = d.removePrefix(CHALLENGE_D_PREFIX)
        if (normalized.block is BlockSpec.Quest && "$CHALLENGE_KIND:${checked.pubkey}:$d" in normalized.block.parts) return null
        val title = one("name")?.getOrNull(1) ?: ""
        val description = one("description")?.getOrNull(1)
        val sport = one("sport")?.getOrNull(1) ?: return null
        val emblem = one("emblem")?.let { ChallengeEmblem(it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
        val again = buildChallengeV2Template(ChallengeV2Input(id, title, description, sport, emblem, blob, normalized), checked.createdAt)
        if (again.tags != checked.tags || again.content != checked.content) return null
        val rules = ChallengeRules(id = id, title = title, description = description, tier = primaryTierOf(normalized), sport = sport, emblem = emblem)
        return Challenge(checked.pubkey, d, "$CHALLENGE_KIND:${checked.pubkey}:$d", rules, checked, 2, 2, normalized, blob)
    }

    fun parseChallenge(event: NostrEvent): Challenge? = try {
        if (event.kind != CHALLENGE_KIND) null
        else {
            val checked = Nip01.verifySignedEvent(event) ?: return null
            if (checked.tags.any { it.size >= 2 && it[0] == "v" && it[1] == "2" }) {
                parseChallengeV2(checked)
            } else if (checked.content.isNotEmpty()) {
                null
            } else {
                fun one(name: String): List<String>? {
                    val hits = checked.tags.filter { it.firstOrNull() == name }
                    if (hits.size > 1) bad("Repeated tag")
                    return hits.firstOrNull()
                }
                fun num(name: String): Int? {
                    val t = one(name) ?: return null
                    val v = t.getOrNull(1)
                    return if (t.size == 2 && v != null && UINT_RE.matches(v)) v.toIntOrNull() ?: bad("Bad $name") else bad("Bad $name")
                }
                val d = one("d")?.getOrNull(1) ?: ""
                if (!d.startsWith(CHALLENGE_D_PREFIX)) return null
                val drift = one("max_drift_pct")
                val driftTenths = drift?.let {
                    val v = it.getOrNull(1)
                    if (it.size != 2 || v == null || !DRIFT_RE.matches(v)) bad("Bad drift")
                    SharePrivacy.jsRound(v.toDouble() * 10.0).toInt()
                }
                val steps = checked.tags.filter { it.firstOrNull() == "step" }.takeIf { it.isNotEmpty() }?.map { t ->
                    val dur = t.getOrNull(1)
                    val pct = t.getOrNull(2)
                    if (t.size == 3 && dur != null && pct != null && UINT_RE.matches(dur) && UINT_RE.matches(pct)) {
                        StageStep(dur.toInt(), pct.toInt())
                    } else bad("Bad step")
                }
                val emblem = one("emblem")?.let { ChallengeEmblem(it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
                val rules = ChallengeRules(
                    id = d.removePrefix(CHALLENGE_D_PREFIX),
                    title = one("name")?.getOrNull(1) ?: "",
                    description = one("description")?.getOrNull(1),
                    tier = one("tier")?.getOrNull(1) ?: "",
                    sport = one("sport")?.getOrNull(1) ?: "",
                    minDurationS = num("min_duration_s"),
                    minDistanceM = num("min_distance_m"),
                    minClimbM = num("min_climb_m"),
                    minSessions = num("min_sessions"),
                    windowDays = num("window_days"),
                    minCompliancePct = num("min_compliance_pct"),
                    maxDriftTenths = driftTenths,
                    unlocks = one("unlocks")?.getOrNull(1),
                    emblem = emblem,
                    steps = steps,
                )
                val again = buildChallengeTemplate(rules, checked.createdAt)
                if (again.tags != checked.tags) null
                else Challenge(checked.pubkey, d, "$CHALLENGE_KIND:${checked.pubkey}:$d", rules, checked)
            }
        }
    } catch (_: ChallengeError) {
        null
    }

    // --- Proofs ---

    private val PROOF_V1_KEYS = setOf("v", "fit_sha256_prefix", "completed_at", "duration_s", "compliance_pct", "cardiac_drift_pct", "min_w_bal_pct", "distance_m", "climb_m", "sessions")
    private val PROOF_KEYS = PROOF_V1_KEYS + setOf(
        "gv", "medal", "segment_time_s", "start_offset_s", "finish_offset_s", "coverage_pct",
        "best_value", "total_value", "completed_pct", "avg_hr_bpm", "session_hashes",
    )

    fun checkProof(p: Proof): Proof {
        if (p.v != PROOF_VERSION && p.v != PROOF_V2) bad("Bad proof version")
        if (!HEX12_RE.matches(p.fitSha256Prefix)) bad("Bad file fingerprint")
        if (!ISO_RE.matches(p.completedAt)) bad("Bad time")
        if (p.durationS !in 0..(60 * 86_400)) bad("Bad duration")
        if (p.compliancePct != null && p.compliancePct !in 0..100) bad("Bad compliance")
        if (p.cardiacDriftPct != null && (!p.cardiacDriftPct.isFinite() || kotlin.math.abs(p.cardiacDriftPct) > 100.0 || SharePrivacy.jsRound(p.cardiacDriftPct * 10.0).toDouble() != p.cardiacDriftPct * 10.0)) {
            bad("Bad drift")
        }
        if (p.minWbalPct != null && p.minWbalPct !in 0..100) bad("Bad W'bal")
        if (p.distanceM != null && p.distanceM !in 0..60_000_000) bad("Bad distance")
        if (p.climbM != null && p.climbM !in 0..1_000_000) bad("Bad climb")
        if (p.v == PROOF_VERSION) {
            if (p.sessions != null && p.sessions !in 2..60) bad("Bad sessions")
            return p
        }
        if (p.gv != GRADER_V2) bad("Bad grader version")
        if (p.medal == null || p.medal !in TIERS) bad("Bad proof medal")
        if (p.sessions != null && p.sessions !in 1..365) bad("Bad sessions")
        p.segmentTimeS?.let { if (!numIn(it, 1.0, 86_400.0, 10.0)) bad("Bad segment_time_s") }
        p.startOffsetS?.let { if (!numIn(it, 0.0, 60 * 86_400.0, 10.0)) bad("Bad start_offset_s") }
        p.finishOffsetS?.let {
            if (!numIn(it, 0.0, 60 * 86_400.0, 10.0) || (p.startOffsetS != null && it <= p.startOffsetS)) bad("Bad finish_offset_s")
        }
        p.coveragePct?.let { if (it !in 0..100) bad("Bad coverage_pct") }
        p.bestValue?.let { if (!numIn(it, 0.0, 100_000_000.0, 100.0)) bad("Bad best_value") }
        p.totalValue?.let { if (!numIn(it, 0.0, 100_000_000.0, 10.0)) bad("Bad total_value") }
        p.completedPct?.let { if (it !in 0..100) bad("Bad completed_pct") }
        p.avgHrBpm?.let { if (it !in 30..250) bad("Bad avg_hr_bpm") }
        p.sessionHashes?.let { list ->
            if (list.isEmpty() || list.size > 60 || list.any { !HEX12_RE.matches(it) }) bad("Bad session_hashes")
        }
        return p
    }

    fun canonicalProof(p: Proof): String {
        checkProof(p)
        return buildString {
            append('{')
            append("\"v\":").append(p.v)
            p.gv?.let { append(",\"gv\":").append(it) }
            p.medal?.let { append(",\"medal\":").append(Nip01.escapeJsonString(it)) }
            append(",\"fit_sha256_prefix\":").append(Nip01.escapeJsonString(p.fitSha256Prefix))
            append(",\"completed_at\":").append(Nip01.escapeJsonString(p.completedAt))
            append(",\"duration_s\":").append(p.durationS)
            append(",\"compliance_pct\":").append(p.compliancePct?.toString() ?: "null")
            append(",\"cardiac_drift_pct\":").append(p.cardiacDriftPct?.let(::jsNum) ?: "null")
            append(",\"min_w_bal_pct\":").append(p.minWbalPct?.toString() ?: "null")
            if (p.distancePresent || p.distanceM != null) append(",\"distance_m\":").append(p.distanceM?.toString() ?: "null")
            if (p.climbPresent || p.climbM != null) append(",\"climb_m\":").append(p.climbM?.toString() ?: "null")
            p.sessions?.let { append(",\"sessions\":").append(it) }
            p.segmentTimeS?.let { append(",\"segment_time_s\":").append(jsNum(it)) }
            p.startOffsetS?.let { append(",\"start_offset_s\":").append(jsNum(it)) }
            p.finishOffsetS?.let { append(",\"finish_offset_s\":").append(jsNum(it)) }
            p.coveragePct?.let { append(",\"coverage_pct\":").append(it) }
            p.bestValue?.let { append(",\"best_value\":").append(jsNum(it)) }
            p.totalValue?.let { append(",\"total_value\":").append(jsNum(it)) }
            p.completedPct?.let { append(",\"completed_pct\":").append(it) }
            p.avgHrBpm?.let { append(",\"avg_hr_bpm\":").append(it) }
            p.sessionHashes?.let { list ->
                append(",\"session_hashes\":[").append(list.joinToString(",") { Nip01.escapeJsonString(it) }).append(']')
            }
            append('}')
        }
    }

    fun parseProof(jsonText: String): Proof? = try {
        val obj = Nip01.json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        val allowed = if ((obj["v"] as? JsonPrimitive)?.intOrNull == PROOF_VERSION) PROOF_V1_KEYS else PROOF_KEYS
        if (obj.keys.any { it !in allowed }) return null
        val p = Proof(
            v = (obj["v"] as? JsonPrimitive)?.intOrNull ?: return null,
            gv = (obj["gv"] as? JsonPrimitive)?.intOrNull,
            medal = (obj["medal"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull,
            fitSha256Prefix = (obj["fit_sha256_prefix"] as? JsonPrimitive)?.contentOrNull ?: return null,
            completedAt = (obj["completed_at"] as? JsonPrimitive)?.contentOrNull ?: return null,
            durationS = (obj["duration_s"] as? JsonPrimitive)?.intOrNull ?: return null,
            compliancePct = (obj["compliance_pct"] as? JsonPrimitive)?.intOrNull,
            cardiacDriftPct = (obj["cardiac_drift_pct"] as? JsonPrimitive)?.doubleOrNull,
            minWbalPct = (obj["min_w_bal_pct"] as? JsonPrimitive)?.intOrNull,
            distanceM = (obj["distance_m"] as? JsonPrimitive)?.intOrNull,
            distancePresent = "distance_m" in obj,
            climbM = (obj["climb_m"] as? JsonPrimitive)?.intOrNull,
            climbPresent = "climb_m" in obj,
            sessions = (obj["sessions"] as? JsonPrimitive)?.intOrNull,
            segmentTimeS = (obj["segment_time_s"] as? JsonPrimitive)?.doubleOrNull,
            startOffsetS = (obj["start_offset_s"] as? JsonPrimitive)?.doubleOrNull,
            finishOffsetS = (obj["finish_offset_s"] as? JsonPrimitive)?.doubleOrNull,
            coveragePct = (obj["coverage_pct"] as? JsonPrimitive)?.intOrNull,
            bestValue = (obj["best_value"] as? JsonPrimitive)?.doubleOrNull,
            totalValue = (obj["total_value"] as? JsonPrimitive)?.doubleOrNull,
            completedPct = (obj["completed_pct"] as? JsonPrimitive)?.intOrNull,
            avgHrBpm = (obj["avg_hr_bpm"] as? JsonPrimitive)?.intOrNull,
            sessionHashes = (obj["session_hashes"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull ?: return null },
        )
        if (canonicalProof(p) == jsonText) p else null
    } catch (_: Throwable) {
        null
    }

    // --- Witnesses & Awards ---

    fun witnessDigest(athlete: String, coordinate: String, proofJson: String): ByteArray =
        CryptoPrimitives.sha256("daft.fit:witness:v1\n$athlete\n$coordinate\n$proofJson".encodeToByteArray())

    fun signWitness(secretKey: ByteArray, athlete: String, coordinate: String, proofJson: String): String =
        ByteEncoding.bytesToHex(CryptoPrimitives.secp256k1SignSchnorr(witnessDigest(athlete, coordinate, proofJson), secretKey))

    fun verifyWitness(w: Witness, athlete: String, coordinate: String, proofJson: String): Boolean {
        if (!ProtocolValidation.isPubkeyHex(w.pubkey) || !ProtocolValidation.isSigHex(w.sig) || w.pubkey == athlete) return false
        return try {
            CryptoPrimitives.secp256k1VerifySchnorr(
                ByteEncoding.hexToBytes(w.sig),
                witnessDigest(athlete, coordinate, proofJson),
                ByteEncoding.hexToBytes(w.pubkey),
            )
        } catch (_: Throwable) {
            false
        }
    }

    fun buildAwardTemplate(
        athlete: String,
        coordinate: String,
        proof: Proof,
        witnesses: List<Witness> = emptyList(),
        createdAt: Long,
    ): NostrEventTemplate {
        if (!ProtocolValidation.isPubkeyHex(athlete) || readCoordinate(coordinate) == null) bad("Bad award")
        val proofJson = canonicalProof(proof)
        val seen = HashSet<String>()
        val tags = ArrayList<List<String>>()
        tags.add(listOf("a", coordinate))
        tags.add(listOf("p", athlete))
        tags.add(listOf("proof", proofJson))
        for (w in witnesses) {
            if (!seen.add(w.pubkey) || !verifyWitness(w, athlete, coordinate, proofJson)) bad("Bad witness")
            tags.add(listOf("witness", w.pubkey, w.sig))
        }
        return NostrEventTemplate(AWARD_KIND, createdAt, tags, "")
    }

    fun parseAward(event: NostrEvent): Award? {
        if (event.kind != AWARD_KIND) return null
        val checked = Nip01.verifySignedEvent(event) ?: return null
        val a = checked.tags.filter { it.firstOrNull() == "a" }
        val p = checked.tags.filter { it.firstOrNull() == "p" }
        val proofTag = checked.tags.filter { it.firstOrNull() == "proof" }
        if (a.size != 1 || p.size != 1 || proofTag.size != 1) return null
        val coordVal = a[0].getOrNull(1) ?: return null
        val pVal = p[0].getOrNull(1) ?: return null
        val proofVal = proofTag[0].getOrNull(1) ?: return null
        if (pVal != checked.pubkey) return null
        val (issuer, d) = readCoordinate(coordVal) ?: return null
        val proof = parseProof(proofVal) ?: return null
        val seen = HashSet<String>()
        val witnesses = checked.tags
            .filter { it.size == 3 && it[0] == "witness" }
            .map { Witness(it[1], it[2]) }
            .filter { seen.add(it.pubkey) && verifyWitness(it, checked.pubkey, coordVal, proofVal) }
        return Award(checked.id, checked.pubkey, coordVal, issuer, d, proof, proofVal, witnesses, checked.createdAt, checked)
    }

    fun buildTrophyCaseTemplate(awards: List<Award>, createdAt: Long): NostrEventTemplate {
        val tags = ArrayList<List<String>>()
        tags.add(listOf("d", "profile_badges"))
        for (w in awards) {
            tags.add(listOf("a", w.coordinate))
            tags.add(listOf("e", w.id))
        }
        return NostrEventTemplate(PROFILE_BADGES_KIND, createdAt, tags, "")
    }

    // --- Compact Binary QR Forms & Invite Links ---

    private fun writeUint(out: MutableList<Byte>, v: Long, bytes: Int) {
        for (i in bytes - 1 downTo 0) out.add(((v ushr (8 * i)) and 0xFFL).toByte())
    }

    private fun writeBytes(out: MutableList<Byte>, b: ByteArray) {
        for (x in b) out.add(x)
    }

    private fun writeDay(out: MutableList<Byte>, day: String) {
        val parts = day.split('-').map { it.toLong() }
        writeUint(out, parts[0], 2); writeUint(out, parts[1], 1); writeUint(out, parts[2], 1)
    }

    private class Reader(private val data: ByteArray) {
        var i = 0
        fun take(n: Int): ByteArray {
            if (i + n > data.size) bad("Short")
            val b = data.copyOfRange(i, i + n)
            i += n
            return b
        }
        fun u(n: Int): Long {
            val b = take(n)
            var v = 0L
            for (x in b) v = (v shl 8) or (x.toLong() and 0xFFL)
            return v
        }
        fun rest(): ByteArray = data.copyOfRange(i, data.size)
        fun readDay(): String {
            val y = u(2).toString().padStart(4, '0')
            val m = u(1).toString().padStart(2, '0')
            val d = u(1).toString().padStart(2, '0')
            return "$y-$m-$d"
        }
    }

    fun encodeChallenge(event: NostrEvent): ByteArray {
        val c = parseChallenge(event) ?: bad("Not a challenge")
        val out = ArrayList<Byte>()
        if (c.version == 2 && c.spec != null) {
            if (c.blob != null) bad("Blob-backed challenge uses a pointer link")
            val r = c.rules
            val sp = c.spec
            out.add(COMPACT_V2_VERSION.toByte())
            writeBytes(out, ByteEncoding.hexToBytes(event.pubkey))
            writeBytes(out, ByteEncoding.hexToBytes(event.sig))
            writeUint(out, event.createdAt, 4)
            writeBytes(out, ByteEncoding.hexToBytes(r.id))
            out.add(SPORTS.indexOf(r.sport).toByte())
            val binaryBlock = sp.block is BlockSpec.Totals || sp.block is BlockSpec.BestEffort
            var flags = 0
            if (r.emblem != null) flags = flags or F2_EMBLEM
            if (r.description != null) flags = flags or F2_DESCRIPTION
            if (!binaryBlock) {
                flags = flags or F2_RAW_JSON
                writeUint(out, flags.toLong(), 1)
                r.emblem?.let { out.add(EMBLEMS.indexOf(it.shape).toByte()); writeBytes(out, ByteEncoding.hexToBytes(it.color.drop(1))) }
                r.description?.let { val b = it.encodeToByteArray(); writeUint(out, b.size.toLong(), 1); writeBytes(out, b) }
                val tb = r.title.encodeToByteArray()
                writeUint(out, tb.size.toLong(), 1)
                writeBytes(out, tb)
                writeBytes(out, event.content.encodeToByteArray())
                return out.toByteArray()
            }
            if (sp.env != null) flags = flags or F2_ENV
            if (sp.window is DateWindow.Dates) flags = flags or F2_WINDOW_DATES
            if (sp.window is DateWindow.Rolling) flags = flags or F2_WINDOW_ROLLING
            if (sp.window?.countEarlierInWindow == true) flags = flags or F2_COUNT_EARLIER
            if (sp.limits != null) flags = flags or F2_LIMITS
            writeUint(out, flags.toLong(), 1)
            r.emblem?.let { out.add(EMBLEMS.indexOf(it.shape).toByte()); writeBytes(out, ByteEncoding.hexToBytes(it.color.drop(1))) }
            r.description?.let { val b = it.encodeToByteArray(); writeUint(out, b.size.toLong(), 1); writeBytes(out, b) }
            sp.env?.let { writeUint(out, ENVS.indexOf(it).toLong(), 1) }
            when (val w = sp.window) {
                is DateWindow.Dates -> { writeDay(out, w.from); writeDay(out, w.to) }
                is DateWindow.Rolling -> writeUint(out, w.days.toLong(), 2)
                null -> {}
            }
            sp.limits?.let { l ->
                var lf = 0
                if (l.minDurationS != null) lf = lf or FLIM_DURATION
                if (l.maxAvgHrBpm != null) lf = lf or FLIM_HR_BPM
                if (l.maxAvgHrPctLthr != null) lf = lf or FLIM_HR_LTHR
                if (l.maxDriftTenths != null) lf = lf or FLIM_DRIFT
                if (l.minWbalPct != null) lf = lf or FLIM_WBAL
                writeUint(out, lf.toLong(), 1)
                l.minDurationS?.let { writeUint(out, it.toLong(), 4) }
                l.maxAvgHrBpm?.let { writeUint(out, it.toLong(), 1) }
                l.maxAvgHrPctLthr?.let { writeUint(out, it.toLong(), 1) }
                l.maxDriftTenths?.let { writeUint(out, it.toLong(), 2) }
                l.minWbalPct?.let { writeUint(out, it.toLong(), 1) }
            }
            when (val b = sp.block) {
                is BlockSpec.Totals -> {
                    writeUint(out, 0, 1)
                    writeUint(out, TOTAL_METRICS.indexOf(b.metric).toLong(), 1)
                    var mm = if (b.minSessionS != null) 16 else 0
                    TIERS.forEachIndexed { idx, tier -> if (b.medals[tier] != null) mm = mm or (1 shl idx) }
                    writeUint(out, mm.toLong(), 1)
                    for (tier in TIERS) b.medals[tier]?.let { writeUint(out, it.toLong(), 4) }
                    b.minSessionS?.let { writeUint(out, it.toLong(), 4) }
                }
                is BlockSpec.BestEffort -> {
                    writeUint(out, 1, 1)
                    writeUint(out, ((SCALES.indexOf(b.scale) shl 4) or BEST_METRICS.indexOf(b.metric)).toLong(), 1)
                    writeUint(out, b.targetWindow.toLong(), 4)
                    var mm = 0
                    TIERS.forEachIndexed { idx, tier -> if (b.medals[tier] != null) mm = mm or (1 shl idx) }
                    writeUint(out, mm.toLong(), 1)
                    for (tier in TIERS) b.medals[tier]?.let { writeUint(out, SharePrivacy.jsRound(it * 100.0), 4) }
                }
            }
            writeBytes(out, r.title.encodeToByteArray())
            return out.toByteArray()
        }

        val r = c.rules
        out.add(COMPACT_VERSION.toByte())
        writeBytes(out, ByteEncoding.hexToBytes(event.pubkey))
        writeBytes(out, ByteEncoding.hexToBytes(event.sig))
        writeUint(out, event.createdAt, 4)
        writeBytes(out, ByteEncoding.hexToBytes(r.id))
        out.add(TIERS.indexOf(r.tier).toByte())
        out.add(SPORTS.indexOf(r.sport).toByte())
        var flags = 0
        if (r.minDurationS != null) flags = flags or F_DURATION
        if (r.minSessions != null) flags = flags or F_SESSIONS
        if (r.minCompliancePct != null) flags = flags or F_COMPLIANCE
        if (r.maxDriftTenths != null) flags = flags or F_DRIFT
        if (r.unlocks != null) flags = flags or F_UNLOCKS
        if (r.emblem != null) flags = flags or F_EMBLEM
        if (r.steps != null) flags = flags or F_STEPS
        if (r.description != null) flags = flags or F_DESCRIPTION
        if (r.minDistanceM != null) flags = flags or F_DISTANCE
        if (r.minClimbM != null) flags = flags or F_CLIMB
        writeUint(out, flags.toLong(), 2)
        r.minDurationS?.let { writeUint(out, it.toLong(), 4) }
        r.minDistanceM?.let { writeUint(out, it.toLong(), 4) }
        r.minClimbM?.let { writeUint(out, it.toLong(), 2) }
        r.minSessions?.let { writeUint(out, it.toLong(), 1); writeUint(out, r.windowDays!!.toLong(), 2) }
        r.minCompliancePct?.let { writeUint(out, it.toLong(), 1) }
        r.maxDriftTenths?.let { writeUint(out, it.toLong(), 2) }
        r.unlocks?.let { writeBytes(out, ByteEncoding.hexToBytes(it)) }
        r.emblem?.let { out.add(EMBLEMS.indexOf(it.shape).toByte()); writeBytes(out, ByteEncoding.hexToBytes(it.color.drop(1))) }
        r.steps?.let { list ->
            writeUint(out, list.size.toLong(), 1)
            for (s in list) { writeUint(out, s.durationS.toLong(), 2); writeUint(out, s.pct.toLong(), 1) }
        }
        r.description?.let { val b = it.encodeToByteArray(); writeUint(out, b.size.toLong(), 1); writeBytes(out, b) }
        writeBytes(out, r.title.encodeToByteArray())
        return out.toByteArray()
    }

    fun decodeChallenge(data: ByteArray): Challenge? = try {
        val rd = Reader(data)
        val ver = rd.u(1).toInt()
        if (ver == COMPACT_V2_VERSION) {
            val pubkey = ByteEncoding.bytesToHex(rd.take(32))
            val sig = ByteEncoding.bytesToHex(rd.take(64))
            val createdAt = rd.u(4)
            val id = ByteEncoding.bytesToHex(rd.take(8))
            val sport = SPORTS.getOrNull(rd.u(1).toInt()) ?: return null
            val flags = rd.u(1).toInt()
            val emblem = if ((flags and F2_EMBLEM) != 0) {
                val shape = EMBLEMS.getOrNull(rd.u(1).toInt()) ?: return null
                ChallengeEmblem(shape, "#" + ByteEncoding.bytesToHex(rd.take(3)))
            } else null
            val desc = if ((flags and F2_DESCRIPTION) != 0) rd.take(rd.u(1).toInt()).decodeToString(throwOnInvalidSequence = true) else null
            if ((flags and F2_RAW_JSON) != 0) {
                val title = rd.take(rd.u(1).toInt()).decodeToString(throwOnInvalidSequence = true)
                val content = rd.rest().decodeToString(throwOnInvalidSequence = true)
                val spec = parseSpecV2(content)
                val t = buildChallengeV2Template(ChallengeV2Input(id, title, desc, sport, emblem, null, spec), createdAt)
                if (t.content != content) return null
                val eventId = Nip01.getEventHash(pubkey, t.createdAt, t.kind, t.tags, t.content)
                return parseChallenge(NostrEvent(eventId, pubkey, t.createdAt, t.kind, t.tags, t.content, sig))
            }
            val env = if ((flags and F2_ENV) != 0) ENVS.getOrNull(rd.u(1).toInt()) else null
            val window = when {
                (flags and F2_WINDOW_DATES) != 0 -> DateWindow.Dates(rd.readDay(), rd.readDay(), (flags and F2_COUNT_EARLIER) != 0)
                (flags and F2_WINDOW_ROLLING) != 0 -> DateWindow.Rolling(rd.u(2).toInt(), (flags and F2_COUNT_EARLIER) != 0)
                else -> null
            }
            val limits = if ((flags and F2_LIMITS) != 0) {
                val lf = rd.u(1).toInt()
                RideLimits(
                    minDurationS = if ((lf and FLIM_DURATION) != 0) rd.u(4).toInt() else null,
                    maxAvgHrBpm = if ((lf and FLIM_HR_BPM) != 0) rd.u(1).toInt() else null,
                    maxAvgHrPctLthr = if ((lf and FLIM_HR_LTHR) != 0) rd.u(1).toInt() else null,
                    maxDriftTenths = if ((lf and FLIM_DRIFT) != 0) rd.u(2).toInt() else null,
                    minWbalPct = if ((lf and FLIM_WBAL) != 0) rd.u(1).toInt() else null,
                )
            } else null
            val bKind = rd.u(1).toInt()
            val block: BlockSpec = when (bKind) {
                0 -> {
                    val metric = TOTAL_METRICS.getOrNull(rd.u(1).toInt()) ?: return null
                    val mm = rd.u(1).toInt()
                    val m = HashMap<String, Double>()
                    TIERS.forEachIndexed { idx, tier -> if ((mm and (1 shl idx)) != 0) m[tier] = rd.u(4).toDouble() }
                    val minS = if ((mm and 16) != 0) rd.u(4).toInt() else null
                    BlockSpec.Totals(metric, MedalThresholds(m["bronze"], m["silver"], m["gold"], m["signature"]), minS)
                }
                1 -> {
                    val sm = rd.u(1).toInt()
                    val scale = SCALES.getOrNull(sm ushr 4) ?: return null
                    val metric = BEST_METRICS.getOrNull(sm and 0x0F) ?: return null
                    val targetWindow = rd.u(4).toInt()
                    val mm = rd.u(1).toInt()
                    val m = HashMap<String, Double>()
                    TIERS.forEachIndexed { idx, tier -> if ((mm and (1 shl idx)) != 0) m[tier] = rd.u(4).toDouble() / 100.0 }
                    BlockSpec.BestEffort(scale, metric, targetWindow, MedalThresholds(m["bronze"], m["silver"], m["gold"], m["signature"]))
                }
                else -> return null
            }
            val title = rd.rest().decodeToString(throwOnInvalidSequence = true)
            val spec = ChallengeSpecV2(2, 2, env, window, limits, block)
            val t = buildChallengeV2Template(ChallengeV2Input(id, title, desc, sport, emblem, null, spec), createdAt)
            val eventId = Nip01.getEventHash(pubkey, t.createdAt, t.kind, t.tags, t.content)
            return parseChallenge(NostrEvent(eventId, pubkey, t.createdAt, t.kind, t.tags, t.content, sig))
        }
        if (ver != COMPACT_VERSION) return null
        val pubkey = ByteEncoding.bytesToHex(rd.take(32))
        val sig = ByteEncoding.bytesToHex(rd.take(64))
        val createdAt = rd.u(4)
        val id = ByteEncoding.bytesToHex(rd.take(8))
        val tier = TIERS.getOrNull(rd.u(1).toInt()) ?: return null
        val sport = SPORTS.getOrNull(rd.u(1).toInt()) ?: return null
        val flags = rd.u(2).toInt()
        val minDur = if ((flags and F_DURATION) != 0) rd.u(4).toInt() else null
        val minDist = if ((flags and F_DISTANCE) != 0) rd.u(4).toInt() else null
        val minClimb = if ((flags and F_CLIMB) != 0) rd.u(2).toInt() else null
        val minSess = if ((flags and F_SESSIONS) != 0) rd.u(1).toInt() else null
        val winDays = if ((flags and F_SESSIONS) != 0) rd.u(2).toInt() else null
        val minComp = if ((flags and F_COMPLIANCE) != 0) rd.u(1).toInt() else null
        val maxDrift = if ((flags and F_DRIFT) != 0) rd.u(2).toInt() else null
        val unlocks = if ((flags and F_UNLOCKS) != 0) ByteEncoding.bytesToHex(rd.take(8)) else null
        val emblem = if ((flags and F_EMBLEM) != 0) {
            val shape = EMBLEMS.getOrNull(rd.u(1).toInt()) ?: return null
            ChallengeEmblem(shape, "#" + ByteEncoding.bytesToHex(rd.take(3)))
        } else null
        val steps = if ((flags and F_STEPS) != 0) {
            val n = rd.u(1).toInt()
            List(n) { StageStep(rd.u(2).toInt(), rd.u(1).toInt()) }
        } else null
        val desc = if ((flags and F_DESCRIPTION) != 0) rd.take(rd.u(1).toInt()).decodeToString(throwOnInvalidSequence = true) else null
        val title = rd.rest().decodeToString(throwOnInvalidSequence = true)
        val rules = ChallengeRules(id, title, desc, tier, sport, minDur, minDist, minClimb, minSess, winDays, minComp, maxDrift, unlocks, emblem, steps)
        val t = buildChallengeTemplate(rules, createdAt)
        val eventId = Nip01.getEventHash(pubkey, t.createdAt, t.kind, t.tags, t.content)
        parseChallenge(NostrEvent(eventId, pubkey, t.createdAt, t.kind, t.tags, t.content, sig))
    } catch (_: Throwable) {
        null
    }

    // --- Club Cards ---

    fun buildClubCardTemplate(card: ClubCardFields, createdAt: Long): NostrEventTemplate {
        if (!ProtocolValidation.isHex16(card.id)) bad("Bad club id")
        if (card.name.isBlank() || card.name != card.name.trim() || utf8Len(card.name) > TITLE_MAX_BYTES) bad("Bad club name")
        if (card.emblem != null && (card.emblem.shape !in EMBLEMS || !COLOR_RE.matches(card.emblem.color))) bad("Bad emblem")
        if (createdAt !in 0L..0xFFFFFFFFL) bad("Bad time")
        val tags = ArrayList<List<String>>()
        tags.add(listOf("d", "$CLUB_CARD_D_PREFIX${card.id}"))
        tags.add(listOf("name", card.name))
        card.emblem?.let { tags.add(listOf("emblem", it.shape, it.color)) }
        return NostrEventTemplate(CLUB_CARD_KIND, createdAt, tags, "")
    }

    fun parseClubCard(event: NostrEvent): ClubCard? = try {
        if (event.kind != CLUB_CARD_KIND || event.content.isNotEmpty()) null
        else {
            val checked = Nip01.verifySignedEvent(event) ?: return null
            val d = checked.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) ?: ""
            if (!d.startsWith(CLUB_CARD_D_PREFIX)) return null
            val emblem = checked.tags.firstOrNull { it.firstOrNull() == "emblem" }?.let {
                ChallengeEmblem(it.getOrElse(1) { "" }, it.getOrElse(2) { "" })
            }
            val card = ClubCardFields(d.removePrefix(CLUB_CARD_D_PREFIX), checked.tags.firstOrNull { it.firstOrNull() == "name" }?.getOrNull(1) ?: "", emblem)
            if (buildClubCardTemplate(card, checked.createdAt).tags != checked.tags) null
            else ClubCard(checked.pubkey, d, card, checked)
        }
    } catch (_: ChallengeError) {
        null
    }

    fun encodeClubCard(event: NostrEvent): ByteArray {
        val c = parseClubCard(event) ?: bad("Not a club card")
        val out = ArrayList<Byte>()
        out.add(CLUB_COMPACT_VERSION.toByte())
        writeBytes(out, ByteEncoding.hexToBytes(event.pubkey))
        writeBytes(out, ByteEncoding.hexToBytes(event.sig))
        writeUint(out, event.createdAt, 4)
        writeBytes(out, ByteEncoding.hexToBytes(c.card.id))
        out.add((if (c.card.emblem != null) 1 else 0).toByte())
        c.card.emblem?.let { out.add(EMBLEMS.indexOf(it.shape).toByte()); writeBytes(out, ByteEncoding.hexToBytes(it.color.drop(1))) }
        writeBytes(out, c.card.name.encodeToByteArray())
        return out.toByteArray()
    }

    fun decodeClubCard(data: ByteArray): ClubCard? = try {
        val rd = Reader(data)
        if (rd.u(1).toInt() != CLUB_COMPACT_VERSION) return null
        val pubkey = ByteEncoding.bytesToHex(rd.take(32))
        val sig = ByteEncoding.bytesToHex(rd.take(64))
        val createdAt = rd.u(4)
        val id = ByteEncoding.bytesToHex(rd.take(8))
        val hasEmblem = rd.u(1).toInt()
        if (hasEmblem > 1) return null
        val emblem = if (hasEmblem == 1) {
            val shape = EMBLEMS.getOrNull(rd.u(1).toInt()) ?: return null
            ChallengeEmblem(shape, "#" + ByteEncoding.bytesToHex(rd.take(3)))
        } else null
        val name = rd.rest().decodeToString(throwOnInvalidSequence = true)
        val t = buildClubCardTemplate(ClubCardFields(id, name, emblem), createdAt)
        val evId = Nip01.getEventHash(pubkey, t.createdAt, t.kind, t.tags, t.content)
        parseClubCard(NostrEvent(evId, pubkey, t.createdAt, t.kind, t.tags, t.content, sig))
    } catch (_: Throwable) {
        null
    }

    // --- Challenge Pointer & Invite Links ---

    private fun isAllowedRelayHint(raw: String): Boolean {
        if (!RELAY_HINT_RE.matches(raw)) return false
        val u = ByteEncoding.parseUrl(raw) ?: return false
        if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.query.isNotEmpty() || u.fragment.isNotEmpty()) return false
        return when (u.scheme) {
            "wss" -> u.hostname.isNotEmpty()
            "ws" -> {
                val h = u.hostname.lowercase().removePrefix("[").removeSuffix("]")
                h == "localhost" || h == "127.0.0.1" || h == "::1"
            }
            else -> false
        }
    }

    fun encodeChallengePointer(event: NostrEvent, relayHint: String? = null): ByteArray {
        val c = parseChallenge(event) ?: bad("Not a challenge")
        val blockKind = c.spec?.block?.kind ?: "totals"
        val cleanRelay = relayHint?.trim()?.takeIf { it.isNotEmpty() }?.also {
            if (!isAllowedRelayHint(it) || utf8Len(it) > 120) bad("Bad relay hint")
        } ?: ""
        val sportIdx = SPORTS.indexOf(c.rules.sport)
        val blockIdx = BLOCK_KINDS.indexOf(blockKind)
        val flags = (if (cleanRelay.isNotEmpty()) 1 else 0) or ((sportIdx and 0x03) shl 1) or ((blockIdx and 0x07) shl 3)
        val out = ArrayList<Byte>()
        out.add(POINTER_VERSION.toByte())
        writeBytes(out, ByteEncoding.hexToBytes(event.pubkey))
        writeBytes(out, ByteEncoding.hexToBytes(c.rules.id))
        writeBytes(out, ByteEncoding.hexToBytes(event.id))
        out.add(flags.toByte())
        if (cleanRelay.isNotEmpty()) {
            val rb = cleanRelay.encodeToByteArray()
            out.add(rb.size.toByte())
            writeBytes(out, rb)
        }
        writeBytes(out, c.rules.title.encodeToByteArray())
        return out.toByteArray()
    }

    fun decodeChallengePointer(data: ByteArray): ChallengePointer? = try {
        val rd = Reader(data)
        if (rd.u(1).toInt() != POINTER_VERSION) return null
        val issuer = ByteEncoding.bytesToHex(rd.take(32))
        val id = ByteEncoding.bytesToHex(rd.take(8))
        val eventId = ByteEncoding.bytesToHex(rd.take(32))
        val flags = rd.u(1).toInt()
        if ((flags and 0xC0) != 0) return null
        val hasRelay = (flags and 1) == 1
        val sport = SPORTS.getOrNull((flags ushr 1) and 0x03) ?: return null
        val blockKind = BLOCK_KINDS.getOrNull((flags ushr 3) and 0x07) ?: return null
        val relayHint = if (hasRelay) {
            val rLen = rd.u(1).toInt()
            if (rLen !in 1..120) return null
            val r = rd.take(rLen).decodeToString(throwOnInvalidSequence = true)
            if (!isAllowedRelayHint(r)) return null
            r
        } else null
        val title = rd.rest().decodeToString(throwOnInvalidSequence = true)
        if (title.isBlank() || title != title.trim() || utf8Len(title) > TITLE_MAX_BYTES || codePointCount(title) > TITLE_MAX_CHARS) return null
        val d = "$CHALLENGE_D_PREFIX$id"
        ChallengePointer(issuer, id, d, "$CHALLENGE_KIND:$issuer:$d", eventId, title, sport, blockKind, relayHint)
    } catch (_: Throwable) {
        null
    }

    fun pointerInviteLink(event: NostrEvent, relayHint: String? = null): String {
        val link = CHALLENGE_POINTER_LINK + ByteEncoding.toBase64Url(encodeChallengePointer(event, relayHint))
        if (link.length > INVITE_LINK_MAX) bad("Too long for an Invite QR")
        return link
    }

    fun inviteLink(event: NostrEvent, relayHint: String? = null): String = when (event.kind) {
        CHALLENGE_KIND -> {
            val c = parseChallenge(event) ?: bad("Not a challenge")
            if (c.blob == null) {
                val inline = CHALLENGE_LINK + ByteEncoding.toBase64Url(encodeChallenge(event))
                if (inline.length <= INVITE_LINK_MAX) return inline
            }
            if (c.version == 2) return pointerInviteLink(event, relayHint)
            bad("Too long for an Invite QR")
        }
        CLUB_CARD_KIND -> {
            val link = CLUB_LINK + ByteEncoding.toBase64Url(encodeClubCard(event))
            if (link.length > INVITE_LINK_MAX) bad("Too long for an Invite QR")
            link
        }
        else -> bad("Nothing to invite to")
    }

    fun readInviteLink(link: String?): Invite? = try {
        val s = (link ?: "").trim()
        if (s.length > INVITE_LINK_MAX) null
        else when {
            s.startsWith(CHALLENGE_LINK) -> decodeChallenge(ByteEncoding.fromBase64Url(s.removePrefix(CHALLENGE_LINK)))?.let { Invite.ChallengeInvite(it) }
            s.startsWith(CHALLENGE_POINTER_LINK) -> decodeChallengePointer(ByteEncoding.fromBase64Url(s.removePrefix(CHALLENGE_POINTER_LINK)))?.let { Invite.PointerInvite(it) }
            s.startsWith(CLUB_LINK) -> decodeClubCard(ByteEncoding.fromBase64Url(s.removePrefix(CLUB_LINK)))?.let { Invite.ClubInvite(it) }
            else -> null
        }
    } catch (_: Throwable) {
        null
    }
}
