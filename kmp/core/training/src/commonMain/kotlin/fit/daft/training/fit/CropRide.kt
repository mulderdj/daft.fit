package fit.daft.training.fit

import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitCodec
import fit.daft.fit.FitEventInput as FitEncEventInput
import fit.daft.fit.FitLapInput as FitEncLapInput
import fit.daft.fit.FitProfile
import fit.daft.fit.FitValue
import fit.daft.fit.LocalActivity
import fit.daft.fit.doubleOrNull
import fit.daft.fit.stringOrNull
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/training/crop-ride.js`.
 * Crops an activity `.fit` byte array to `[fromMs, toMs]`, rebases distance,
 * clips laps, emits timer start/stop events, and rejects crops shorter than [CROP_MIN_S].
 */
object CropRide {
    const val CROP_MIN_S: Int = 60

    data class CropTimeline(
        val startMs: Long,
        val endMs: Long,
        val durationS: Int,
        val powers: List<Double?>,
    )

    private fun toMs(v: Double?): Long? {
        if (v == null || !v.isFinite()) return null
        return if (v >= 10_000_000_000.0) v.toLong() else v.toLong() * 1000L + FitProfile.FIT_EPOCH_MS
    }

    private fun Map<String, FitValue>.dbl(key: String): Double? = this.doubleOrNull(key)
    private fun Map<String, FitValue>.str(key: String): String? = this.stringOrNull(key)

    fun cropTimeline(bytes: ByteArray): CropTimeline? {
        val messages = try {
            FitCodec.decodeFit(bytes)
        } catch (_: Exception) {
            return null
        }
        val records = messages.filter { it.name == "record" }
        if (records.size < 2) return null
        val startMs = toMs(records.first().fields.dbl("timestamp")) ?: return null
        val endMs = toMs(records.last().fields.dbl("timestamp")) ?: return null
        val durationS = ((endMs - startMs) / 1000L).toInt().coerceAtLeast(1)
        val powers = records.map { it.fields.dbl("power") }
        return CropTimeline(startMs, endMs, durationS, powers)
    }

    fun cropFit(bytes: ByteArray, fromMs: Long, toMs: Long): ByteArray {
        val durationS = (toMs - fromMs) / 1000.0
        if (durationS < CROP_MIN_S) {
            throw IllegalArgumentException("Keep at least $CROP_MIN_S seconds of the activity")
        }
        val messages = FitCodec.decodeFit(bytes)
        val rawRecords = messages.filter { it.name == "record" }.mapNotNull { msg ->
            val ts = toMs(msg.fields.dbl("timestamp")) ?: return@mapNotNull null
            ts to msg.fields
        }
        val kept = rawRecords.filter { (ts, _) -> ts in fromMs..toMs }
        if (kept.size < 2) {
            throw IllegalArgumentException("Nothing was recorded in that part of the activity")
        }

        val firstDist = kept.firstNotNullOfOrNull { (_, f) -> f.dbl("distance")?.takeIf { it.isFinite() } } ?: 0.0
        val records = kept.map { (ts, f) ->
            val d = f.dbl("distance")?.let { max(0.0, it - firstDist) }
            FitActivityItem.Record(
                timestamp = ts,
                positionLat = f.dbl("position_lat"),
                positionLong = f.dbl("position_long"),
                altitude = f.dbl("enhanced_altitude") ?: f.dbl("altitude"),
                grade = f.dbl("grade"),
                heartRate = f.dbl("heart_rate"),
                cadence = f.dbl("cadence"),
                power = f.dbl("power"),
                speed = f.dbl("enhanced_speed") ?: f.dbl("speed"),
                distance = d,
                totalHemoglobinConc = f.dbl("total_hemoglobin_conc"),
                saturatedHemoglobinPercent = f.dbl("saturated_hemoglobin_percent"),
                coreTemperature = f.dbl("core_temperature"),
                temperature = f.dbl("temperature"),
                stanceTime = f.dbl("stance_time"),
                verticalOscillation = f.dbl("vertical_oscillation"),
                stepLength = f.dbl("step_length"),
                verticalRatio = f.dbl("vertical_ratio"),
                stanceTimeBalance = f.dbl("stance_time_balance"),
                leftRightBalance = f.dbl("left_right_balance"),
                respirationRate = f.dbl("respiration_rate"),
            )
        }

        val startTs = kept.first().first
        val endTs = kept.last().first

        val clippedLaps = messages.filter { it.name == "lap" }.mapNotNull { msg ->
            val f = msg.fields
            val lEnd = toMs(f.dbl("timestamp")) ?: return@mapNotNull null
            val lStart = toMs(f.dbl("start_time")) ?: startTs
            val cs = max(lStart, startTs)
            val ce = min(lEnd, endTs)
            if (ce <= cs) return@mapNotNull null
            FitEncLapInput(
                startTime = cs,
                timestamp = ce,
                lapTrigger = f.str("lap_trigger"),
                intensity = f.str("intensity"),
            )
        }

        val events = ArrayList<FitEncEventInput>()
        events.add(FitEncEventInput(timestamp = startTs, event = "timer", eventType = "start", startTime = startTs))
        for (msg in messages) {
            if (msg.name != "event") continue
            val f = msg.fields
            val ts = toMs(f.dbl("timestamp")) ?: continue
            if (ts <= startTs || ts >= endTs) continue
            val ev = f.str("event") ?: continue
            val et = f.str("event_type") ?: continue
            events.add(FitEncEventInput(timestamp = ts, event = ev, eventType = et))
        }
        events.add(FitEncEventInput(timestamp = endTs, event = "timer", eventType = "stop_all"))

        val session = messages.firstOrNull { it.name == "session" }?.fields
        val ftp = session?.dbl("threshold_power")?.takeIf { it > 0.0 } ?: 200.0
        val sport = session?.str("sport") ?: "cycling"
        val subSport = session?.str("sub_sport")

        return LocalActivity.encode(
            FitActivityInput(
                records = records,
                laps = clippedLaps.ifEmpty { listOf(FitEncLapInput(startTime = startTs, timestamp = endTs)) },
                events = events,
                ftp = ftp,
                sport = sport,
                subSport = subSport,
                fallbackNowMs = endTs,
            ),
        )
    }
}
