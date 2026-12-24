package fit.daft.sync.social

import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitEventInput
import fit.daft.fit.FitLapInput
import fit.daft.fit.FitWorkoutInput
import fit.daft.fit.LocalActivity
import fit.daft.protocol.RedactedRide

/**
 * The redacted samples as a .fit written fresh by our own codec, never the original file.
 * A circle copy may also carry the workout and the FTP it was set from, so members can grade a
 * challenge again. Pauses go in as timer stops (no records inside them), laps as laps.
 *
 * Ported from `redactedFit` in `src/daft-backend/share-posts.js`.
 */
object RedactedFit {
    private val FIT_SPORT = mapOf("skiing" to "cross_country_skiing", "multisport" to "generic", "other" to "generic")

    fun encode(ride: RedactedRide, workout: FitWorkoutInput? = null, ftp: Double? = null): ByteArray {
        val start = ride.summary.startMs
        fun at(t: Number): Long = start + (t.toDouble() * 1000).toLong()
        fun paused(t: Double) = ride.pauses.any { t >= it.start && t < it.end }
        val records = ride.samples.mapNotNull { s ->
            val t = s["t"] ?: return@mapNotNull null
            if (paused(t)) return@mapNotNull null
            FitActivityItem.Record(
                timestamp = at(t),
                lat = s["lat"],
                lon = s["lon"],
                altitude = s["altitude"],
                heartRate = s["heartRate"],
                cadence = s["cadence"],
                power = s["power"],
                speed = s["speed"],
                distance = s["distance"],
                totalHemoglobinConc = s["thb"],
                saturatedHemoglobinPercent = s["smo2"],
                coreTemperature = s["coreTemperature"],
                temperature = s["temperature"],
                stanceTime = s["stanceTime"],
                verticalOscillation = s["verticalOscillation"],
                stepLength = s["stepLength"],
                verticalRatio = s["verticalRatio"],
                stanceTimeBalance = s["stanceTimeBalance"],
                leftRightBalance = s["leftRightBalance"],
                respirationRate = s["respirationRate"],
            )
        }
        val end = (ride.samples.lastOrNull()?.get("t") ?: -1.0) + 1
        val events = if (ride.pauses.isEmpty()) {
            emptyList()
        } else {
            listOf(FitEventInput(at(0), eventType = "start")) +
                ride.pauses.flatMap { listOf(FitEventInput(at(it.start), eventType = "stop_all"), FitEventInput(at(it.end), eventType = "start")) } +
                FitEventInput(at(end), eventType = "stop_all")
        }
        val sport = FIT_SPORT[ride.summary.sport] ?: ride.summary.sport
        return LocalActivity.encode(
            FitActivityInput(
                records = records,
                laps = ride.laps.map { FitLapInput(startTime = at(it.start), timestamp = at(it.end), lapTrigger = it.trigger) },
                events = events,
                ftp = ftp?.takeIf { it > 0 } ?: 200.0,
                workout = workout,
                workoutRan = workout != null,
                sport = sport,
            ),
        )
    }
}
