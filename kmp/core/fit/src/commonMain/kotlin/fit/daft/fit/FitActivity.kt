package fit.daft.fit

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

sealed interface FitActivityItem {
    data class Record(
        val timestamp: Long? = null,
        val positionLat: Double? = null,
        val positionLong: Double? = null,
        val lat: Double? = null,
        val lon: Double? = null,
        val altitude: Double? = null,
        val grade: Double? = null,
        val heartRate: Double? = null,
        val cadence: Double? = null,
        val power: Double? = null,
        val speed: Double? = null,
        val distance: Double? = null,
        val totalHemoglobinConc: Double? = null,
        val saturatedHemoglobinPercent: Double? = null,
        val coreTemperature: Double? = null,
        val temperature: Double? = null,
        val stanceTime: Double? = null,
        val verticalOscillation: Double? = null,
        val stepLength: Double? = null,
        val verticalRatio: Double? = null,
        val stanceTimeBalance: Double? = null,
        val leftRightBalance: Double? = null,
        val respirationRate: Double? = null,
    ) : FitActivityItem

    data class Hrv(val time: List<Double?>) : FitActivityItem
}

data class FitLapInput(
    val startTime: Long,
    val timestamp: Long,
    val lapTrigger: String? = null,
    val intensity: String? = null,
    val avgPower: Double? = null,
    val maxPower: Double? = null,
    val avgCadence: Double? = null,
    val avgHeartRate: Double? = null,
)

data class FitEventInput(
    val timestamp: Long,
    val event: String = "timer",
    val eventType: String = "start",
    val startTime: Long? = null,
    val eventGroup: Int = 0,
)

data class FitWorkoutStepInput(
    val duration: Double,
    val power: Double? = null,
    val powerStart: Double? = null,
    val powerEnd: Double? = null,
    val cadence: Double? = null,
    val ramp: Boolean = false,
    val name: String? = null,
    val text: String? = null,
)

data class FitWorkoutIntervalInput(
    val duration: Double? = null,
    val steps: List<FitWorkoutStepInput> = emptyList(),
    val power: Double? = null,
    val powerStart: Double? = null,
    val powerEnd: Double? = null,
    val cadence: Double? = null,
    val ramp: Boolean = false,
    val name: String? = null,
)

data class FitWorkoutInput(
    val name: String = "Workout",
    val description: String = "",
    val intervals: List<FitWorkoutIntervalInput> = emptyList(),
    val steps: List<FitWorkoutStepInput> = emptyList(),
)

data class FitActivityInput(
    val records: List<FitActivityItem> = emptyList(),
    val laps: List<FitLapInput> = emptyList(),
    val events: List<FitEventInput> = emptyList(),
    val ftp: Double = 200.0,
    val workout: FitWorkoutInput? = null,
    val workoutRan: Boolean = false,
    val sport: String = "cycling",
    val subSport: String? = null,
    val fallbackNowMs: Long = 0L,
)

data class DecodedFitWorkoutStep(val duration: Int, val power: Int?)
data class DecodedFitWorkoutInterval(val duration: Int, val steps: List<DecodedFitWorkoutStep>)
data class DecodedFitWorkoutMeta(val name: String, val description: String)
data class DecodedFitWorkout(
    val meta: DecodedFitWorkoutMeta,
    val intervals: List<DecodedFitWorkoutInterval>,
    val fromFile: Boolean = true,
)

/**
 * Pure-Kotlin local activity encoder and workout round-trip decoder ported from
 * `src/fit/local-activity.js` and `workoutOf` in `src/training/fit-records.js`.
 */
object LocalActivity {
    const val RAMP_SLICE_S: Int = 10

    fun toFitTimestamp(ts: Long?): Long? {
        if (ts == null) return null
        val fitSec = if (ts >= 10_000_000_000L) {
            FitBinary.jsRound((ts - FitProfile.FIT_EPOCH_MS).toDouble() / 1000.0)
        } else {
            ts
        }
        return if (fitSec >= 0L) fitSec else 0L
    }

    fun toUnixMs(ts: Long?): Long? {
        if (ts == null) return null
        return if (ts >= 10_000_000_000L) ts else ts * 1000L + FitProfile.FIT_EPOCH_MS
    }

    private fun elapsedSeconds(start: Long?, end: Long?): Long {
        val s = toFitTimestamp(start) ?: return 0L
        val e = toFitTimestamp(end) ?: return 0L
        return max(0L, e - s)
    }

    fun degreesToSemicircles(deg: Double): Int = FitBinary.jsRoundInt(deg * FitProfile.SEMICIRCLES_PER_DEGREE)
    fun semicirclesToDegrees(semi: Int): Double = semi.toDouble() / FitProfile.SEMICIRCLES_PER_DEGREE

    fun toFitPosition(lat: Double, lon: Double): Pair<Int, Int> =
        if (abs(lat) <= 90.0 && abs(lon) <= 180.0) {
            degreesToSemicircles(lat) to degreesToSemicircles(lon)
        } else {
            FitBinary.jsRoundInt(lat) to FitBinary.jsRoundInt(lon)
        }

    private fun hasValidGps(r: FitActivityItem.Record): Boolean {
        val lat = r.positionLat ?: r.lat ?: return false
        val lon = r.positionLong ?: r.lon ?: return false
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat == 0.0 && lon == 0.0) return false
        if (lat == FitProfile.SINT32_INVALID.toDouble() || lon == FitProfile.SINT32_INVALID.toDouble()) return false
        if (lat == -2147483648.0 || lon == -2147483648.0) return false
        return true
    }

    private sealed interface SanitizedItem {
        data class RecordItem(val ms: Long, val mesg: Map<String, Any?>) : SanitizedItem
        data class HrvItem(val time: List<Double?>) : SanitizedItem
    }

    private fun sanitizeRecords(items: List<FitActivityItem>): Pair<List<SanitizedItem>, Boolean> {
        val dataRecords = items.filterIsInstance<FitActivityItem.Record>().filter { toUnixMs(it.timestamp) != null }
        val rideHasGps = dataRecords.any { hasValidGps(it) }
        val rideHasElevation = rideHasGps || dataRecords.any { r ->
            (r.altitude != null && r.altitude.isFinite() && r.altitude != 0.0) ||
                (r.grade != null && r.grade.isFinite() && r.grade != 0.0)
        }
        val rideHasCadence = dataRecords.any { it.cadence != null && it.cadence.isFinite() && it.cadence > 0.0 }
        val rideHasPower = dataRecords.any { it.power != null && it.power.isFinite() && it.power > 0.0 }

        val out = ArrayList<SanitizedItem>(items.size)
        for (item in items) {
            when (item) {
                is FitActivityItem.Hrv -> {
                    val rr = item.time.map { v ->
                        if (v != null && v.isFinite() && v > 0.0 && v != FitProfile.UINT16_INVALID.toDouble() && v < 65.535) {
                            v
                        } else {
                            null
                        }
                    }
                    if (rr.any { it != null }) {
                        out.add(SanitizedItem.HrvItem(rr))
                    }
                }
                is FitActivityItem.Record -> {
                    val ms = toUnixMs(item.timestamp) ?: continue
                    val fitTs = toFitTimestamp(item.timestamp) ?: continue

                    val gps = hasValidGps(item)
                    val hasPosFields = item.positionLat != null || item.positionLong != null
                    val rawLat = item.positionLat ?: item.lat
                    val rawLon = item.positionLong ?: item.lon
                    val pos: Pair<Int, Int>? = if (!gps || rawLat == null || rawLon == null) {
                        null
                    } else if (hasPosFields) {
                        toFitPosition(rawLat, rawLon)
                    } else {
                        degreesToSemicircles(rawLat) to degreesToSemicircles(rawLon)
                    }

                    val thb = item.totalHemoglobinConc
                    val smo2 = item.saturatedHemoglobinPercent
                    val hasMoxy = (thb != null && thb.isFinite() && thb > 0.0) ||
                        (smo2 != null && smo2.isFinite() && smo2 > 0.0)

                    val mesg = LinkedHashMap<String, Any?>()
                    mesg["timestamp"] = fitTs
                    pos?.let {
                        mesg["positionLat"] = it.first
                        mesg["positionLong"] = it.second
                    }
                    if (rideHasElevation && item.altitude != null && item.altitude.isFinite() && item.altitude in -500.0..12600.0) {
                        mesg["altitude"] = item.altitude
                    }
                    if (rideHasElevation && item.grade != null && item.grade.isFinite()) {
                        mesg["grade"] = item.grade
                    }
                    item.heartRate?.takeIf { it.isFinite() && it > 0.0 && it < 255.0 }?.let {
                        mesg["heartRate"] = FitBinary.jsRoundInt(it)
                    }
                    if (rideHasCadence && item.cadence != null && item.cadence.isFinite() && item.cadence >= 0.0 && item.cadence < 255.0) {
                        mesg["cadence"] = FitBinary.jsRoundInt(item.cadence)
                    }
                    if (rideHasPower && item.power != null && item.power.isFinite() && item.power >= 0.0 && item.power < FitProfile.UINT16_INVALID.toDouble()) {
                        mesg["power"] = FitBinary.jsRoundInt(item.power)
                    }
                    item.speed?.takeIf { it.isFinite() && it >= 0.0 && it < 65.535 }?.let { mesg["speed"] = it }
                    item.distance?.takeIf { it.isFinite() && it >= 0.0 }?.let { mesg["distance"] = it }
                    thb?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["totalHemoglobinConc"] = it }
                    if (hasMoxy && smo2 != null && smo2.isFinite() && smo2 in 0.0..100.0) {
                        mesg["saturatedHemoglobinPercent"] = smo2
                    }
                    item.coreTemperature?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["coreTemperature"] = it }
                    item.temperature?.takeIf { it.isFinite() && it > -128.0 && it < 127.0 }?.let {
                        mesg["temperature"] = FitBinary.jsRoundInt(it)
                    }
                    item.stanceTime?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["stanceTime"] = it }
                    item.verticalOscillation?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["verticalOscillation"] = it }
                    item.stepLength?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["stepLength"] = it }
                    item.verticalRatio?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["verticalRatio"] = it }
                    item.stanceTimeBalance?.takeIf { it.isFinite() && it > 0.0 }?.let { mesg["stanceTimeBalance"] = it }
                    item.leftRightBalance?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                        mesg["leftRightBalance"] = FitBinary.jsRoundInt(it)
                    }
                    item.respirationRate?.takeIf { it.isFinite() && it > 0.0 && it < 255.0 }?.let {
                        mesg["respirationRate"] = FitBinary.jsRoundInt(it)
                    }
                    out.add(SanitizedItem.RecordItem(ms, mesg))
                }
            }
        }
        return out to rideHasGps
    }

    private fun isStopEvent(ev: FitEventInput): Boolean = when (ev.eventType) {
        "stop", "stop_all", "stopAll", "stop_disable", "stopDisable", "stop_disable_all", "stopDisableAll" -> true
        else -> false
    }

    private fun isStartEvent(ev: FitEventInput): Boolean = ev.eventType == "start"

    private fun calcTotalTimerTime(recordItems: List<SanitizedItem.RecordItem>, events: List<FitEventInput>): Long {
        if (events.isEmpty()) {
            return if (recordItems.size > 1) elapsedSeconds(recordItems.first().ms, recordItems.last().ms) else 0L
        }
        var total = 0L
        var openStart: Long? = null
        for (ev in events) {
            if (isStartEvent(ev)) {
                openStart = ev.timestamp
            } else if (isStopEvent(ev) && openStart != null) {
                total += elapsedSeconds(openStart, ev.timestamp)
                openStart = null
            }
        }
        if (openStart != null && recordItems.isNotEmpty()) {
            val lastMs = recordItems.last().ms
            val openMs = toUnixMs(openStart)
            if (openMs != null && lastMs > openMs) total += elapsedSeconds(openStart, lastMs)
        }
        if (total == 0L && recordItems.size > 1 && events.none { isStopEvent(it) }) {
            return elapsedSeconds(recordItems.first().ms, recordItems.last().ms)
        }
        return total
    }

    private fun calcTotalElapsedTime(
        recordItems: List<SanitizedItem.RecordItem>,
        laps: List<FitLapInput>,
        events: List<FitEventInput>,
    ): Long {
        val startMs = toUnixMs(events.firstOrNull()?.timestamp)
            ?: recordItems.firstOrNull()?.ms
            ?: toUnixMs(laps.firstOrNull()?.startTime)
        val endMs = toUnixMs(laps.lastOrNull()?.timestamp)
            ?: recordItems.lastOrNull()?.ms
            ?: toUnixMs(events.lastOrNull()?.timestamp)
        if (startMs == null || endMs == null) return 0L
        return elapsedSeconds(startMs, endMs)
    }

    private fun calcLapTimerTime(lapStartMs: Long, lapEndMs: Long, events: List<FitEventInput>): Long {
        val elapsed = elapsedSeconds(lapStartMs, lapEndMs)
        val timerEvents = events
            .mapNotNull { ev -> toUnixMs(ev.timestamp)?.let { ms -> ev to ms } }
            .filter { (ev, _) -> isStopEvent(ev) || isStartEvent(ev) }
            .sortedBy { it.second }

        var paused = 0L
        var stopMs: Long? = null
        for ((ev, t) in timerEvents) {
            if (isStopEvent(ev)) {
                if (stopMs == null) stopMs = t
            } else if (isStartEvent(ev) && stopMs != null) {
                val a = max(lapStartMs, stopMs)
                val b = min(lapEndMs, t)
                if (b > a) paused += elapsedSeconds(a, b)
                stopMs = null
            }
        }
        if (stopMs != null && stopMs < lapEndMs) {
            val a = max(lapStartMs, stopMs)
            if (lapEndMs > a) paused += elapsedSeconds(a, lapEndMs)
        }
        return elapsed - max(0L, min(paused, elapsed))
    }

    private fun calcStats(recordItems: List<SanitizedItem.RecordItem>, timerSeconds: Long): MutableMap<String, Any?> {
        var sumPower = 0.0; var countPower = 0; var maxPower = 0.0
        var sumCad = 0.0; var countCad = 0; var maxCad = 0.0
        var sumSpeed = 0.0; var countSpeed = 0; var maxSpeed = 0.0
        var sumHr = 0.0; var countHr = 0; var maxHr = 0.0
        var sumThb = 0.0; var countThb = 0
        var sumSmo2 = 0.0; var countSmo2 = 0
        var sumCore = 0.0; var countCore = 0; var maxCore = 0.0
        var lastDistance: Double? = null

        for (item in recordItems) {
            val m = item.mesg
            (m["power"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                sumPower += it; countPower++; if (it > maxPower) maxPower = it
            }
            (m["cadence"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                sumCad += it; countCad++; if (it > maxCad) maxCad = it
            }
            (m["speed"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                sumSpeed += it; countSpeed++; if (it > maxSpeed) maxSpeed = it
            }
            (m["heartRate"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }?.let {
                sumHr += it; countHr++; if (it > maxHr) maxHr = it
            }
            (m["distance"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                lastDistance = it
            }
            (m["totalHemoglobinConc"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }?.let {
                sumThb += it; countThb++
            }
            (m["saturatedHemoglobinPercent"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                sumSmo2 += it; countSmo2++
            }
            (m["coreTemperature"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }?.let {
                sumCore += it; countCore++; if (it > maxCore) maxCore = it
            }
        }

        val avgPower = if (countPower > 0) floor(sumPower / countPower).toInt() else null
        val out = LinkedHashMap<String, Any?>()
        if (avgPower != null) {
            out["avgPower"] = avgPower
            out["maxPower"] = maxPower.toInt()
            out["totalCalories"] = floor(avgPower * timerSeconds * 0.001).toInt()
        }
        if (countCad > 0) {
            out["avgCadence"] = floor(sumCad / countCad).toInt()
            out["maxCadence"] = maxCad.toInt()
        }
        if (countSpeed > 0) {
            out["avgSpeed"] = sumSpeed / countSpeed
            out["maxSpeed"] = maxSpeed
        }
        if (countHr > 0) {
            out["avgHeartRate"] = floor(sumHr / countHr).toInt()
            out["maxHeartRate"] = maxHr.toInt()
        }
        if (lastDistance != null) out["totalDistance"] = lastDistance
        if (countThb > 0) out["avgTotalHemoglobinConc"] = sumThb / countThb
        if (countSmo2 > 0) out["avgSaturatedHemoglobinPercent"] = sumSmo2 / countSmo2
        if (countCore > 0) {
            out["avgCoreTemperature"] = sumCore / countCore
            out["maxCoreTemperature"] = maxCore
        }
        return out
    }

    private fun calcLapStats(
        recordItems: List<SanitizedItem.RecordItem>,
        lap: FitLapInput,
        lapStartMs: Long,
        lapEndMs: Long,
        timerSeconds: Long,
    ): MutableMap<String, Any?> {
        val window = recordItems.filter { it.ms in lapStartMs..lapEndMs }
        val stats = calcStats(window, timerSeconds)

        var firstDist: Double? = null
        var lastDist: Double? = null
        for (item in window) {
            val d = (item.mesg["distance"] as? Number)?.toDouble() ?: continue
            if (d.isFinite() && d >= 0.0) {
                if (firstDist == null) firstDist = d
                lastDist = d
            }
        }
        if (firstDist != null && lastDist != null) {
            stats["totalDistance"] = max(0.0, lastDist - firstDist)
        } else {
            stats.remove("totalDistance")
        }

        if (stats["avgPower"] == null && lap.avgPower != null && lap.avgPower.isFinite() && lap.avgPower > 0.0) {
            stats["avgPower"] = floor(lap.avgPower).toInt()
        }
        if (stats["maxPower"] == null && lap.maxPower != null && lap.maxPower.isFinite() && lap.maxPower > 0.0) {
            stats["maxPower"] = floor(lap.maxPower).toInt()
        }
        if (stats["avgCadence"] == null && lap.avgCadence != null && lap.avgCadence.isFinite() && lap.avgCadence > 0.0) {
            stats["avgCadence"] = floor(lap.avgCadence).toInt()
        }
        if (stats["avgHeartRate"] == null && lap.avgHeartRate != null && lap.avgHeartRate.isFinite() && lap.avgHeartRate > 0.0) {
            stats["avgHeartRate"] = floor(lap.avgHeartRate).toInt()
        }
        val avgP = stats["avgPower"] as? Int
        if (stats["totalCalories"] == null && avgP != null) {
            stats["totalCalories"] = floor(avgP * timerSeconds * 0.001).toInt()
        }
        return stats
    }

    private fun isMonotone(xs: List<Double>): Boolean {
        if (xs.size < 2) return false
        var anyNonZero = false
        var allNonNeg = true
        var allNonPos = true
        for (i in 1 until xs.size) {
            val d = xs[i] - xs[i - 1]
            if (d != 0.0) anyNonZero = true
            if (d < 0.0) allNonNeg = false
            if (d > 0.0) allNonPos = false
        }
        return anyNonZero && (allNonNeg || allNonPos)
    }

    private fun writeWorkoutMesgs(
        encoder: FitWriter,
        workout: FitWorkoutInput,
        ftp: Double,
        sport: String,
        subSport: String,
    ) {
        val rawSteps = ArrayList<FitWorkoutStepInput>()
        if (workout.intervals.isNotEmpty()) {
            for (iv in workout.intervals) {
                if (iv.steps.isNotEmpty()) {
                    val steps = iv.steps.filter { it.duration.isFinite() && it.duration > 0.0 }
                    val allPowered = steps.size > 1 && steps.all { it.power != null && it.power.isFinite() }
                    val ramp = allPowered && isMonotone(steps.map { it.power!! })
                    if (ramp) {
                        rawSteps.add(
                            FitWorkoutStepInput(
                                duration = steps.sumOf { it.duration },
                                powerStart = steps.first().power,
                                powerEnd = steps.last().power,
                                cadence = steps.first().cadence,
                                ramp = true,
                            ),
                        )
                    } else {
                        rawSteps.addAll(steps)
                    }
                } else if (iv.duration != null && iv.duration.isFinite() && iv.duration > 0.0) {
                    rawSteps.add(
                        FitWorkoutStepInput(
                            duration = iv.duration,
                            power = iv.power,
                            powerStart = iv.powerStart,
                            powerEnd = iv.powerEnd,
                            cadence = iv.cadence,
                            ramp = iv.ramp,
                            name = iv.name,
                        ),
                    )
                }
            }
        } else {
            for (st in workout.steps) {
                if (st.duration.isFinite() && st.duration > 0.0) rawSteps.add(st)
            }
        }

        if (rawSteps.isEmpty()) return

        val wktName = workout.name.trim().ifEmpty { "Workout" }
        val wktDesc = workout.description.trim().takeIf { it.isNotEmpty() }

        encoder.onMesg(
            FitMesgNum.WORKOUT,
            mapOf(
                "wktName" to wktName,
                "sport" to sport,
                "subSport" to subSport,
                "numValidSteps" to rawSteps.size,
                "wktDescription" to wktDesc,
            ),
        )

        val baseFtp = if (ftp.isFinite() && ftp > 0.0) ftp else 200.0

        rawSteps.forEachIndexed { idx, step ->
            val pStart = step.powerStart?.takeIf { it.isFinite() } ?: step.power?.takeIf { it.isFinite() }
            val pEnd = step.powerEnd?.takeIf { it.isFinite() } ?: pStart
            val hasPower = pStart != null && pEnd != null

            var lowWatts: Int? = null
            var highWatts: Int? = null
            if (hasPower) {
                val w1 = FitBinary.jsRoundInt(if (pStart <= 5.0) pStart * baseFtp else pStart)
                val w2 = FitBinary.jsRoundInt(if (pEnd <= 5.0) pEnd * baseFtp else pEnd)
                lowWatts = 1000 + max(0, min(w1, w2))
                highWatts = 1000 + max(0, max(w1, w2))
            }

            val relPower = if (hasPower) {
                if (pStart <= 5.0) pStart else pStart / baseFtp
            } else {
                0.75
            }
            val intensity = when {
                step.ramp -> if (pEnd != null && pStart != null && pEnd >= pStart) "warmup" else "cooldown"
                idx == 0 && rawSteps.size > 2 && relPower < 0.75 -> "warmup"
                idx == rawSteps.lastIndex && rawSteps.size > 2 && relPower < 0.75 -> "cooldown"
                relPower <= 0.6 -> "rest"
                else -> "active"
            }

            val hasCadence = step.cadence != null && step.cadence.isFinite() && step.cadence > 0.0
            val stepName = step.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: step.text?.trim()?.takeIf { it.isNotEmpty() }

            encoder.onMesg(
                FitMesgNum.WORKOUT_STEP,
                mapOf(
                    "messageIndex" to idx,
                    "wktStepName" to stepName,
                    "durationType" to "time",
                    "durationValue" to FitBinary.jsRoundInt(step.duration * 1000.0),
                    "targetType" to if (hasPower) "power" else "open",
                    "targetValue" to 0,
                    "customTargetValueLow" to lowWatts,
                    "customTargetValueHigh" to highWatts,
                    "intensity" to intensity,
                    "secondaryTargetType" to if (hasCadence) "cadence" else null,
                    "secondaryTargetValue" to if (hasCadence) 0 else null,
                    "secondaryCustomTargetValueLow" to if (hasCadence) max(1, FitBinary.jsRoundInt(step.cadence - 5.0)) else null,
                    "secondaryCustomTargetValueHigh" to if (hasCadence) FitBinary.jsRoundInt(step.cadence + 5.0) else null,
                ),
            )
        }
    }

    fun encode(input: FitActivityInput): ByteArray {
        val sport = FitBinary.snakeToCamel(input.sport.ifEmpty { "cycling" })
        val (items, rideHasGps) = sanitizeRecords(input.records)
        val recordItems = items.filterIsInstance<SanitizedItem.RecordItem>()

        val startMs = toUnixMs(input.events.firstOrNull()?.let { it.startTime ?: it.timestamp })
            ?: recordItems.firstOrNull()?.ms
            ?: toUnixMs(input.laps.firstOrNull()?.startTime)
            ?: input.fallbackNowMs
        val endMs = toUnixMs(input.laps.lastOrNull()?.timestamp)
            ?: recordItems.lastOrNull()?.ms
            ?: toUnixMs(input.events.lastOrNull()?.timestamp)
            ?: startMs

        val fitStart = toFitTimestamp(startMs) ?: toFitTimestamp(input.fallbackNowMs) ?: 0L
        val fitEnd = toFitTimestamp(endMs) ?: fitStart
        val totalElapsedTime = calcTotalElapsedTime(recordItems, input.laps, input.events)
        val totalTimerTime = calcTotalTimerTime(recordItems, input.events)
        val sessionStats = calcStats(recordItems, totalTimerTime)
        val subSport = input.subSport?.takeIf { it.isNotEmpty() }?.let { FitBinary.snakeToCamel(it) }
            ?: if (rideHasGps) "generic" else "virtualActivity"

        val encoder = FitWriter()

        // 1. file_id (always first)
        encoder.onMesg(
            FitMesgNum.FILE_ID,
            mapOf(
                "type" to "activity",
                "manufacturer" to "garmin",
                "product" to 3570,
                "serialNumber" to 3313379353L,
                "timeCreated" to fitEnd,
                "number" to 0,
            ),
        )

        // 2. file_creator
        encoder.onMesg(FitMesgNum.FILE_CREATOR, mapOf("softwareVersion" to 29))

        // 3. Structured workout + workout_step ONLY when workoutRan == true
        if (input.workoutRan && input.workout != null) {
            writeWorkoutMesgs(encoder, input.workout, input.ftp, sport, subSport)
        }

        // 4. Interleaved records and HRV
        for (item in items) {
            when (item) {
                is SanitizedItem.HrvItem -> encoder.onMesg(FitMesgNum.HRV, mapOf("time" to item.time))
                is SanitizedItem.RecordItem -> encoder.onMesg(FitMesgNum.RECORD, item.mesg)
            }
        }

        // 5. Events
        for (ev in input.events) {
            val evTs = toFitTimestamp(ev.timestamp) ?: continue
            encoder.onMesg(
                FitMesgNum.EVENT,
                mapOf(
                    "timestamp" to evTs,
                    "event" to FitBinary.snakeToCamel(ev.event),
                    "eventType" to FitBinary.snakeToCamel(ev.eventType),
                    "eventGroup" to ev.eventGroup,
                ),
            )
        }

        // 6. Laps
        input.laps.forEachIndexed { index, lap ->
            val lapStartMs = toUnixMs(lap.startTime) ?: return@forEachIndexed
            val lapEndMs = toUnixMs(lap.timestamp) ?: return@forEachIndexed
            val lapElapsed = elapsedSeconds(lapStartMs, lapEndMs)
            val lapTimer = calcLapTimerTime(lapStartMs, lapEndMs, input.events)
            val lapStats = calcLapStats(recordItems, lap, lapStartMs, lapEndMs, lapTimer)
            val isLastLap = index == input.laps.lastIndex
            val lapTrigger = lap.lapTrigger?.let { FitBinary.snakeToCamel(it) }
                ?: if (isLastLap) "sessionEnd" else "manual"
            val intensity = lap.intensity?.let { FitBinary.snakeToCamel(it) } ?: "active"

            val lapMap = LinkedHashMap<String, Any?>()
            lapMap["messageIndex"] = index
            lapMap["timestamp"] = toFitTimestamp(lapEndMs)
            lapMap["startTime"] = toFitTimestamp(lapStartMs)
            lapMap["totalElapsedTime"] = lapElapsed
            lapMap["totalTimerTime"] = lapTimer
            lapMap["event"] = "lap"
            lapMap["eventType"] = "stop"
            lapMap["sport"] = sport
            lapMap["subSport"] = subSport
            lapMap["lapTrigger"] = lapTrigger
            lapMap["intensity"] = intensity
            lapMap.putAll(lapStats)
            encoder.onMesg(FitMesgNum.LAP, lapMap)
        }

        // 7. Session summary
        val sessionMap = LinkedHashMap<String, Any?>()
        sessionMap["messageIndex"] = 0
        sessionMap["timestamp"] = fitEnd
        sessionMap["startTime"] = fitStart
        sessionMap["totalElapsedTime"] = totalElapsedTime
        sessionMap["totalTimerTime"] = totalTimerTime
        sessionMap["event"] = "session"
        sessionMap["eventType"] = "stop"
        sessionMap["trigger"] = "activityEnd"
        sessionMap["sport"] = sport
        sessionMap["subSport"] = subSport
        sessionMap["firstLapIndex"] = 0
        sessionMap["numLaps"] = input.laps.size
        if (input.ftp.isFinite() && input.ftp > 0.0) sessionMap["thresholdPower"] = FitBinary.jsRoundInt(input.ftp)
        sessionMap.putAll(sessionStats)
        encoder.onMesg(FitMesgNum.SESSION, sessionMap)

        // 8. Activity footer
        encoder.onMesg(
            FitMesgNum.ACTIVITY,
            mapOf(
                "timestamp" to fitEnd,
                "totalTimerTime" to totalTimerTime,
                "numSessions" to 1,
                "type" to "manual",
                "event" to "activity",
                "eventType" to "stop",
            ),
        )

        return encoder.close()
    }

    /**
     * Decode workout + workout_step messages from an activity file into intervals
     * with 10-second ramp slicing (`src/training/fit-records.js` `workoutOf`).
     */
    fun decodeWorkout(messages: List<FitMessage>): DecodedFitWorkout? {
        val workouts = messages.filter { it.name == "workout" }.map { it.fields }
        val steps = messages
            .filter { it.name == "workout_step" }
            .map { it.fields }
            .sortedBy { it.intOrNull("message_index") ?: 0 }
        if (steps.isEmpty() || steps.any { it.stringOrNull("duration_type") != "time" }) return null

        fun wattsOf(key: String, fields: Map<String, FitValue>): Int? {
            val v = fields.doubleOrNull(key) ?: return null
            return if (v.isFinite() && v >= 1000.0) FitBinary.jsRoundInt(v - 1000.0) else null
        }

        val intervals = ArrayList<DecodedFitWorkoutInterval>()
        for (st in steps) {
            val duration = FitBinary.jsRoundInt((st.doubleOrNull("duration_value") ?: 0.0) / 1000.0)
            if (duration <= 0) continue
            val isPower = st.stringOrNull("target_type") == "power"
            val lo = if (isPower) wattsOf("custom_target_value_low", st) else null
            val hi = if (isPower) wattsOf("custom_target_value_high", st) else null
            if (lo == null || hi == null || lo == hi) {
                intervals.add(
                    DecodedFitWorkoutInterval(
                        duration = duration,
                        steps = listOf(DecodedFitWorkoutStep(duration = duration, power = lo ?: hi)),
                    ),
                )
                continue
            }
            val (from, to) = if (st.stringOrNull("intensity") == "cooldown") hi to lo else lo to hi
            val n = max(1, duration / RAMP_SLICE_S)
            val sliced = (0 until n).map { i ->
                val sliceDur = if (i == n - 1) duration - (n - 1) * RAMP_SLICE_S else RAMP_SLICE_S
                val frac = if (n > 1) i.toDouble() / (n - 1).toDouble() else 0.0
                DecodedFitWorkoutStep(
                    duration = sliceDur,
                    power = FitBinary.jsRoundInt(from + (to - from) * frac),
                )
            }
            intervals.add(DecodedFitWorkoutInterval(duration = duration, steps = sliced))
        }
        if (intervals.isEmpty()) return null
        val w = workouts.firstOrNull().orEmpty()
        return DecodedFitWorkout(
            meta = DecodedFitWorkoutMeta(
                name = w.stringOrNull("wkt_name") ?: "Workout",
                description = w.stringOrNull("wkt_description") ?: "",
            ),
            intervals = intervals,
            fromFile = true,
        )
    }
}
