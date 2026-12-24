package fit.daft.training.fit

import fit.daft.domain.workouts.SimpleXmlParser
import fit.daft.domain.workouts.XmlNode
import fit.daft.domain.workouts.XmlParseException
import fit.daft.training.analysis.GpsKalman
import fit.daft.training.model.RideSample
import kotlinx.datetime.Instant
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/training/track-activity.js`.
 * Parses time-stamped `.gpx` and `.tcx` activities via `:core:domain`'s [SimpleXmlParser],
 * smooths GPS coordinates with [GpsKalman.smoothTrack2DKF] and altitudes with
 * [GpsKalman.smoothScalarRTS], and converts to 1 Hz samples via [FitRecords.samplesFromRecords].
 */
object TrackActivity {
    data class TrackActivityResult(
        val start: Long,
        val distance: Double?,
        val sport: String?,
        val samples: List<RideSample>,
    )

    private fun sportOf(raw: String?): String? {
        val s = raw?.lowercase().orEmpty()
        return when {
            s.contains("run") || s.contains("jog") || s.contains("walk") || s.contains("hik") || s == "9" -> "run"
            s.contains("bik") || s.contains("cycl") || s.contains("rid") || s == "1" -> "cycling"
            else -> null
        }
    }

    private fun ext(node: XmlNode, names: List<String>): Double? {
        for (n in names) {
            val v = node.findFirst(n)?.text?.trim()?.toDoubleOrNull()
            if (v != null && v.isFinite()) return v
        }
        return null
    }

    private fun parseIsoMs(text: String): Long? = try {
        Instant.parse(text.trim()).toEpochMilliseconds()
    } catch (_: Exception) {
        null
    }

    fun activityFromTrack(source: String, fileName: String = ""): TrackActivityResult? {
        val root = try {
            SimpleXmlParser.parse(source)
        } catch (_: XmlParseException) {
            return null
        }
        val tcx = fileName.endsWith(".tcx", ignoreCase = true) || root.localName == "TrainingCenterDatabase" || root.findFirst("TrainingCenterDatabase") != null
        val points = if (tcx) root.findAll("Trackpoint") else root.findAll("trkpt")
        if (points.size < 2) return null

        data class ParsedPoint(
            val ms: Long,
            val lat: Double?,
            val lon: Double?,
            val givenDistance: Double?,
            val speedGiven: Double?,
            val hr: Double?,
            val cad: Double?,
            val power: Double?,
            val alt: Double?,
        )

        val parsed = ArrayList<ParsedPoint>(points.size)
        for (p in points) {
            val timeText = p.findFirst(if (tcx) "Time" else "time")?.text ?: continue
            val ms = parseIsoMs(timeText) ?: continue
            val lat = if (tcx) p.findFirst("LatitudeDegrees")?.text?.trim()?.toDoubleOrNull() else p.attr("lat")?.trim()?.toDoubleOrNull()
            val lon = if (tcx) p.findFirst("LongitudeDegrees")?.text?.trim()?.toDoubleOrNull() else p.attr("lon")?.trim()?.toDoubleOrNull()
            val hasCoord = lat != null && lat.isFinite() && lon != null && lon.isFinite()
            val givenDist = if (tcx) p.findFirst("DistanceMeters")?.text?.trim()?.toDoubleOrNull() else null
            val speedGiven = ext(p, listOf("Speed", "speed"))
            val hr = if (tcx) p.findFirst("HeartRateBpm")?.findFirst("Value")?.text?.trim()?.toDoubleOrNull() else ext(p, listOf("hr", "heartrate", "HeartRate"))
            val cad = ext(p, if (tcx) listOf("Cadence", "RunCadence") else listOf("cad", "cadence", "Cadence"))
            val power = ext(p, if (tcx) listOf("Watts") else listOf("power", "PowerInWatts", "Watts"))
            val alt = p.findFirst(if (tcx) "AltitudeMeters" else "ele")?.text?.trim()?.toDoubleOrNull()
            parsed.add(ParsedPoint(ms, if (hasCoord) lat else null, if (hasCoord) lon else null, givenDist, speedGiven, hr, cad, power, alt))
        }
        if (parsed.size < 2) return null

        val kfTrack = arrayOfNulls<GpsKalman.SmoothedTrackPoint>(parsed.size)
        val coordIndices = ArrayList<Int>()
        val coordPoints = ArrayList<GpsKalman.TrackInputPoint>()
        parsed.forEachIndexed { i, p ->
            if (p.lat != null && p.lon != null) {
                coordIndices.add(i)
                coordPoints.add(GpsKalman.TrackInputPoint(p.ms, p.lat, p.lon))
            }
        }
        if (coordPoints.size >= 2) {
            val smoothed = GpsKalman.smoothTrack2DKF(coordPoints)
            coordIndices.forEachIndexed { j, idx -> kfTrack[idx] = smoothed[j] }
        }

        val dts = ArrayList<Double>()
        for (i in 1 until parsed.size) {
            val dt = (parsed[i].ms - parsed[i - 1].ms) / 1000.0
            if (dt > 0.0 && dt <= 30.0) dts.add(dt)
        }
        dts.sort()
        val medDt = if (dts.isNotEmpty()) dts[dts.size shr 1].coerceIn(0.5, 10.0) else 1.0
        val rawAlts = parsed.map { it.alt?.takeIf { a -> a.isFinite() } }
        val smoothAlts = if (rawAlts.count { it != null } >= 3) {
            GpsKalman.smoothScalarRTS(
                values = rawAlts,
                dt = medDt,
                paused = { i -> i > 0 && (parsed[i].ms - parsed[i - 1].ms) / 1000.0 > 30.0 },
                hampel = true,
                hampelHalf = 4,
                hampelMinDelta = 8.0,
                hampelSigma = 3.0,
                processNoise = 0.04,
                measNoise = 1.2,
                minValue = -500.0,
                maxValue = 9000.0,
            )
        } else {
            rawAlts
        }

        val records = ArrayList<FitRecords.FitRecordInput>(parsed.size)
        var prevMs: Long? = null
        var prevDist: Double? = null
        for (i in parsed.indices) {
            val p = parsed[i]
            val kf = kfTrack[i]
            val distance = p.givenDistance?.takeIf { it.isFinite() } ?: kf?.distance
            val dt = if (prevMs != null) (p.ms - prevMs) / 1000.0 else 0.0
            val speed = p.speedGiven?.takeIf { it.isFinite() }
                ?: kf?.speed
                ?: if (prevMs != null && dt > 0.0 && distance != null && prevDist != null) {
                    max(0.0, (distance - prevDist) / dt)
                } else {
                    null
                }
            records.add(
                FitRecords.FitRecordInput(
                    timestampMs = p.ms,
                    positionLat = kf?.lat ?: p.lat,
                    positionLong = kf?.lon ?: p.lon,
                    distance = distance,
                    speed = speed,
                    heartRate = p.hr,
                    cadence = p.cad,
                    power = p.power,
                    altitude = smoothAlts[i],
                ),
            )
            prevMs = p.ms
            prevDist = distance
        }

        val out = FitRecords.samplesFromRecords(records)
        if (out.samples.isEmpty() || out.start == null) return null

        val paused = BooleanArray(out.samples.size)
        for (p in out.pauses) {
            for (t in max(0, p.start) until min(out.samples.size, p.end)) paused[t] = true
        }
        val active = ArrayList<RideSample>(out.samples.size)
        var lastDist: Double? = null
        for (t in out.samples.indices) {
            if (paused[t]) continue
            val s = out.samples[t]
            if (s.distance != null) lastDist = s.distance
            active.add(
                s.copy(
                    power = s.power ?: 0.0,
                    heartRate = s.heartRate ?: 0.0,
                    cadence = s.cadence ?: 0.0,
                ),
            )
        }
        val sportRaw = if (tcx) root.findFirst("Activity")?.attr("Sport") else root.findFirst("trk")?.findFirst("type")?.text
        return TrackActivityResult(
            start = out.start,
            distance = lastDist,
            sport = sportOf(sportRaw),
            samples = active,
        )
    }
}
