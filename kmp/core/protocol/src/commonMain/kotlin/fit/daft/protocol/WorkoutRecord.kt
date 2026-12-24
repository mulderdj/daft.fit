package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.json.JsonElement
import kotlin.math.pow

/**
 * NIP-101e public workout post (`kind 1301`) builder and strict verifier.
 * Ported from `src/daft-protocol/workout-record.ts`.
 */
data class WorkoutFile(
    val url: String,
    val sha256: String,
    val size: Long,
)

data class WorkoutPost(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val title: String,
    val exercise: String,
    val startS: Long?,
    val durationS: Long?,
    val distanceM: Long?,
    val elevationGainM: Long?,
    val avgPowerW: Double?,
    val avgHrBpm: Double?,
    val file: WorkoutFile?,
    val client: String,
)

object WorkoutRecord {
    const val FIT_MIME = "application/vnd.ant.fit"
    private const val CLIENT = "daft.fit"
    private val HMS_REGEX = Regex("""^(\d{1,3}):([0-5]\d):([0-5]\d)$""")

    fun hms(seconds: Double): String {
        val s = maxOf(0L, SharePrivacy.jsRound(seconds))
        val hh = (s / 3600).toString().padStart(2, '0')
        val mm = ((s % 3600) / 60).toString().padStart(2, '0')
        val ss = (s % 60).toString().padStart(2, '0')
        return "$hh:$mm:$ss"
    }

    private fun parseHms(text: String?): Long? {
        val m = HMS_REGEX.matchEntire(text ?: return null) ?: return null
        return m.groupValues[1].toLong() * 3600 + m.groupValues[2].toLong() * 60 + m.groupValues[3].toLong()
    }

    private fun fixed(x: Double, d: Int): String {
        val factor = 10.0.pow(d)
        val rounded = SharePrivacy.jsRound(x * factor) / factor
        return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
    }

    private fun summaryLine(s: SharedSummary): String {
        val parts = ArrayList<String>()
        val fallbackName = s.sport.replaceFirstChar { it.uppercaseChar() }
        parts.add(s.name.ifEmpty { fallbackName })
        s.distanceM?.takeIf { it != 0L }?.let { parts.add("${fixed(it / 1000.0, 2)} km") }
        parts.add(hms(s.durationS.toDouble()))
        s.elevationGainM?.takeIf { it != 0L }?.let { parts.add("$it m climbing") }
        s.avgPowerW?.takeIf { it != 0L }?.let { parts.add("$it W avg") }
        s.avgHrBpm?.takeIf { it != 0L }?.let { parts.add("$it bpm avg") }
        return parts.joinToString(" · ")
    }

    fun buildWorkoutRecord(
        ride: RedactedRide,
        dTag: String,
        file: WorkoutFile? = null,
        nowS: Long,
    ): NostrEventTemplate {
        require(ride.audience == "public") { "Only a ride redacted for Public becomes a public post" }
        val s = ride.summary
        val startS = s.startMs / 1000L
        val content = summaryLine(s)
        val tags = ArrayList<List<String>>()
        tags.add(listOf("d", dTag))
        tags.add(listOf("title", s.name.ifEmpty { content.split(" · ").firstOrNull() ?: s.sport }))
        tags.add(listOf("exercise", s.sport))
        tags.add(listOf("start", startS.toString()))
        tags.add(listOf("end", (startS + s.durationS).toString()))
        tags.add(listOf("duration", hms(s.durationS.toDouble())))
        s.distanceM?.takeIf { it != 0L }?.let { tags.add(listOf("distance", fixed(it / 1000.0, 2), "km")) }
        s.elevationGainM?.takeIf { it != 0L }?.let { tags.add(listOf("elevation_gain", it.toString(), "m")) }
        if (s.sport == "running" && (s.distanceM ?: 0L) > 0L && s.durationS > 0L) {
            val secPerKm = s.durationS.toDouble() / (s.distanceM!! / 1000.0)
            tags.add(listOf("avg_pace", hms(secPerKm).drop(3), "min/km"))
        }
        s.avgPowerW?.takeIf { it != 0L }?.let { tags.add(listOf("avg_power", it.toString(), "W")) }
        s.normalizedPowerW?.takeIf { it != 0L }?.let { tags.add(listOf("normalized_power", it.toString(), "W")) }
        s.avgHrBpm?.takeIf { it != 0L }?.let { tags.add(listOf("avg_heart_rate", it.toString(), "bpm")) }
        s.maxHrBpm?.takeIf { it != 0L }?.let { tags.add(listOf("max_heart_rate", it.toString(), "bpm")) }
        if (file != null) {
            require(ProtocolValidation.isSha256Hex(file.sha256)) { "file sha256 must be 64 hex characters" }
            tags.add(listOf("imeta", "url ${file.url}", "m $FIT_MIME", "x ${file.sha256}", "size ${file.size}"))
        }
        tags.add(listOf("completed", "true"))
        tags.add(listOf("t", s.sport))
        tags.add(listOf("t", "daftfit"))
        tags.add(listOf("client", CLIENT))
        val template = NostrEventTemplate(
            kind = ShareEndpointRules.WORKOUT_RECORD_KIND,
            createdAt = nowS,
            tags = tags,
            content = content,
        )
        DeviceSync.assertNoSecrets(tags)
        DeviceSync.assertNoSecrets(content)
        return template
    }

    private fun isSafeImetaUrl(raw: String): Boolean {
        val u = ByteEncoding.parseUrl(raw) ?: return false
        if (u.username.isNotEmpty() || u.password.isNotEmpty()) return false
        return when (u.scheme) {
            "https" -> true
            "http" -> {
                val h = u.hostname.lowercase().removePrefix("[").removeSuffix("]")
                h == "localhost" || h == "127.0.0.1" || h == "::1"
            }
            else -> false
        }
    }

    private fun numTag(tags: List<List<String>>, name: String): Double? =
        tags.firstOrNull { it.firstOrNull() == name }?.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() }

    fun parseWorkoutRecord(event: NostrEvent): WorkoutPost? {
        val verified = Nip01.verifySignedEvent(event) ?: return null
        if (verified.kind != ShareEndpointRules.WORKOUT_RECORD_KIND) return null
        val tags = verified.tags
        val get: (String) -> List<String>? = { n -> tags.firstOrNull { it.firstOrNull() == n } }
        val dist = get("distance")
        val distanceM = dist?.getOrNull(1)?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { raw ->
            val unit = (dist.getOrNull(2) ?: "km").lowercase()
            val factor = when (unit) {
                "m" -> 1.0
                "mi" -> 1609.344
                else -> 1000.0
            }
            SharePrivacy.jsRound(raw * factor)
        }
        val start = numTag(tags, "start")?.toLong()
        val end = numTag(tags, "end")?.toLong()
        var file: WorkoutFile? = null
        val imeta = tags.firstOrNull { it.firstOrNull() == "imeta" && it.contains("m $FIT_MIME") }
        if (imeta != null) {
            fun field(k: String): String = imeta.firstOrNull { it.startsWith("$k ") }?.removePrefix("$k ") ?: ""
            val sha = field("x").lowercase()
            val url = field("url")
            if (ProtocolValidation.isSha256Hex(sha) && isSafeImetaUrl(url)) {
                file = WorkoutFile(url = url, sha256 = sha, size = field("size").toLongOrNull() ?: 0L)
            }
        }
        return WorkoutPost(
            id = verified.id,
            pubkey = verified.pubkey,
            createdAt = verified.createdAt,
            title = (get("title")?.getOrNull(1) ?: "").take(120),
            exercise = (get("exercise")?.getOrNull(1) ?: "").take(40),
            startS = start,
            durationS = parseHms(get("duration")?.getOrNull(1)) ?: if (start != null && end != null && end >= start) end - start else null,
            distanceM = distanceM,
            elevationGainM = numTag(tags, "elevation_gain")?.toLong(),
            avgPowerW = numTag(tags, "avg_power"),
            avgHrBpm = numTag(tags, "avg_heart_rate"),
            file = file,
            client = (get("client")?.getOrNull(1) ?: "").take(40),
        )
    }

    fun parseWorkoutRecord(raw: JsonElement): WorkoutPost? = try {
        parseWorkoutRecord(ProtocolValidation.assertValidNostrEventShape(raw))
    } catch (_: Throwable) {
        null
    }
}
