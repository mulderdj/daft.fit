package fit.daft.training.fit

import fit.daft.domain.math.jsRoundInt
import fit.daft.fit.FitCodec
import fit.daft.fit.FitMessage
import fit.daft.fit.FitProfile
import fit.daft.fit.LocalActivity
import fit.daft.fit.doubleOrNull
import fit.daft.fit.stringOrNull
import fit.daft.training.model.LapRange
import fit.daft.training.model.PauseRange
import fit.daft.training.model.RideSample
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutStep
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin port of `src/training/fit-records.js`.
 */
object FitRecords {
    const val HOLD_S: Int = 15
    const val MAX_RIDE_SPAN_S: Int = 7 * 86_400
    const val MAX_SAMPLES: Int = 250_000
    const val MAX_GAP_MS: Long = 24L * 3600L * 1000L
    const val FIT_EPOCH_MS: Long = FitProfile.FIT_EPOCH_MS
    private const val SINT32_INVALID: Int = FitProfile.SINT32_INVALID
    private const val SEMICIRCLES_TO_DEG: Double = 180.0 / 2147483648.0

    data class FitRecordInput(
        val timestampMs: Long,
        val power: Double? = null,
        val heartRate: Double? = null,
        val cadence: Double? = null,
        val speed: Double? = null,
        val distance: Double? = null,
        val altitude: Double? = null,
        val grade: Double? = null,
        val positionLat: Double? = null,
        val positionLong: Double? = null,
        val stanceTime: Double? = null,
        val verticalOscillation: Double? = null,
        val stepLength: Double? = null,
        val verticalRatio: Double? = null,
        val stanceTimeBalance: Double? = null,
        val leftRightBalance: Double? = null,
        val smo2: Double? = null,
        val thb: Double? = null,
        val coreTemperature: Double? = null,
        val temperature: Double? = null,
        val respirationRate: Double? = null,
    )

    data class FitEventInput(
        val timestampMs: Long,
        val event: String,
        val eventType: String,
    )

    data class FitLapInput(
        val startTimeMs: Long? = null,
        val timestampMs: Long,
        val trigger: String? = null,
        val intensity: String? = null,
    )

    data class DecodedRideRecords(
        val start: Long?,
        val distance: Double?,
        val samples: List<RideSample>,
        val pauses: List<PauseRange>,
        val laps: List<LapRange>,
        val ftp: Double? = null,
        val sport: String? = null,
        val subSport: String? = null,
        val workout: SimpleWorkout? = null,
        /** The recording device ("manufacturer:product"), so running power from different devices isn't compared. */
        val device: String? = null,
    )

    data class FitSamplesOutput(
        val start: Long?,
        val distance: Double?,
        val ftp: Double? = null,
        val sport: String? = null,
        val subSport: String? = null,
        val samples: List<RideSample>,
    )

    private fun toMs(ts: Double?): Long? {
        if (ts == null || !ts.isFinite()) return null
        return if (ts >= 10_000_000_000.0) {
            ts.toLong()
        } else {
            (ts.toLong() * 1000L) + FIT_EPOCH_MS
        }
    }

    private fun validCoord(v: Double?): Double? {
        if (v == null || !v.isFinite()) return null
        if (v == SINT32_INVALID.toDouble() || v == -2147483648.0) return null
        val deg = if (kotlin.math.abs(v) > 180.0) v * SEMICIRCLES_TO_DEG else v
        return if (deg in -180.0..180.0) deg else null
    }

    fun fitSubSportOf(sport: String?, subSport: String?): String? {
        val sp = sport?.lowercase().orEmpty()
        val sub = subSport?.lowercase().orEmpty()
        if (sub.isEmpty()) return null
        val isRun = sp.contains("run")
        return when {
            isRun -> when {
                sub.contains("trail") -> "trail"
                sub.contains("treadmill") -> "treadmill"
                sub.contains("track") -> "track"
                sub.contains("virtual") || sub.contains("indoor") -> "virtual"
                sub.contains("street") || sub == "road" -> "road"
                else -> null
            }
            else -> when {
                sub.contains("virtual") -> "virtual"
                sub.contains("indoor") || sub.contains("spin") -> "indoor"
                sub.contains("gravel") -> "gravel"
                sub.contains("mountain") || sub == "mtb" -> "mtb"
                sub.contains("cyclocross") || sub == "cx" -> "cx"
                sub.contains("track") -> "track"
                sub.contains("e_bike") || sub.contains("ebike") -> "ebike"
                sub == "road" || sub.contains("street") -> "road"
                else -> null
            }
        }
    }

    private fun sportOf(raw: String?): String? {
        val s = raw?.lowercase()?.trim().orEmpty()
        if (s.isEmpty()) return null
        return when {
            s.contains("run") || s.contains("jog") -> "running"
            s.contains("walk") -> "walking"
            s.contains("hik") -> "hiking"
            s.contains("swim") -> "swimming"
            s.contains("cycl") || s.contains("bik") || s.contains("rid") -> "cycling"
            else -> s
        }
    }

    fun samplesFromRecords(
        records: List<FitRecordInput>,
        events: List<FitEventInput> = emptyList(),
        laps: List<FitLapInput> = emptyList(),
    ): DecodedRideRecords {
        val valid = records.filter { it.timestampMs > 0L }.sortedBy { it.timestampMs }
        if (valid.isEmpty()) {
            return DecodedRideRecords(null, null, emptyList(), emptyList(), emptyList())
        }

        // Split off any outlier records separated by > MAX_GAP_MS
        val main = ArrayList<FitRecordInput>(valid.size)
        main.add(valid.first())
        for (i in 1 until valid.size) {
            if (valid[i].timestampMs - main.last().timestampMs > MAX_GAP_MS) {
                break
            }
            main.add(valid[i])
        }

        val startMs = main.first().timestampMs
        val endMs = main.last().timestampMs
        val rawSpanS = ((endMs - startMs) / 1000L).coerceAtLeast(0L)
        val spanS = min(rawSpanS + 1L, min(MAX_RIDE_SPAN_S.toLong(), MAX_SAMPLES.toLong())).toInt()
        if (spanS <= 0) {
            return DecodedRideRecords(startMs, null, emptyList(), emptyList(), emptyList())
        }

        val samples = arrayOfNulls<RideSample>(spanS)
        val present = BooleanArray(spanS)

        for (r in main) {
            val t = floor((r.timestampMs - startMs) / 1000.0).toInt()
            if (t !in 0 until spanS) continue
            present[t] = true
            samples[t] = RideSample(
                power = r.power?.takeIf { it.isFinite() },
                heartRate = r.heartRate?.takeIf { it.isFinite() },
                cadence = r.cadence?.takeIf { it.isFinite() },
                speed = r.speed?.takeIf { it.isFinite() },
                distance = r.distance?.takeIf { it.isFinite() },
                altitude = r.altitude?.takeIf { it.isFinite() },
                grade = r.grade?.takeIf { it.isFinite() },
                lat = validCoord(r.positionLat),
                lon = validCoord(r.positionLong),
                stanceTime = r.stanceTime?.takeIf { it.isFinite() },
                verticalOscillation = r.verticalOscillation?.takeIf { it.isFinite() },
                stepLength = r.stepLength?.takeIf { it.isFinite() },
                verticalRatio = r.verticalRatio?.takeIf { it.isFinite() },
                stanceTimeBalance = r.stanceTimeBalance?.takeIf { it.isFinite() },
                leftRightBalance = r.leftRightBalance?.takeIf { it.isFinite() },
                smo2 = r.smo2?.takeIf { it.isFinite() },
                thb = r.thb?.takeIf { it.isFinite() },
                coreTemperature = r.coreTemperature?.takeIf { it.isFinite() },
                temperature = r.temperature?.takeIf { it.isFinite() },
                respirationRate = r.respirationRate?.takeIf { it.isFinite() },
            )
        }

        // Fill gaps <= HOLD_S by holding the previous sample; leave longer gaps as null
        var lastIdx = -1
        for (t in 0 until spanS) {
            if (present[t]) {
                lastIdx = t
            } else if (lastIdx >= 0 && t - lastIdx <= HOLD_S) {
                samples[t] = samples[lastIdx]
            } else {
                samples[t] = RideSample()
            }
        }

        // Build pause ranges from timer events
        val pauses = ArrayList<PauseRange>()
        var stopAt: Int? = null
        for (ev in events.sortedBy { it.timestampMs }) {
            if (ev.event != "timer") continue
            val t = floor((ev.timestampMs - startMs) / 1000.0).toInt().coerceIn(0, spanS)
            when (ev.eventType) {
                "stop", "stop_all", "stop_disable", "stop_disable_all" -> {
                    if (stopAt == null) stopAt = t
                }
                "start" -> {
                    if (stopAt != null && t > stopAt) {
                        pauses.add(PauseRange(stopAt, t))
                    }
                    stopAt = null
                }
            }
        }

        // Map laps onto 1 Hz timeline
        val mappedLaps = laps.mapNotNull { l ->
            val s = l.startTimeMs?.let { floor((it - startMs) / 1000.0).toInt() } ?: 0
            val e = floor((l.timestampMs - startMs) / 1000.0).toInt() + 1
            val startIdx = s.coerceIn(0, spanS)
            val endIdx = e.coerceIn(startIdx, spanS)
            if (endIdx <= startIdx) null else LapRange(startIdx, endIdx, l.trigger, l.intensity)
        }

        val lastDist = main.asReversed().firstNotNullOfOrNull { it.distance?.takeIf { d -> d.isFinite() } }
        val finalSamples = samples.map { it ?: RideSample() }
        return DecodedRideRecords(
            start = startMs,
            distance = lastDist,
            samples = finalSamples,
            pauses = pauses,
            laps = mappedLaps,
        )
    }

    fun workoutOf(messages: List<FitMessage>): SimpleWorkout? {
        val decoded = LocalActivity.decodeWorkout(messages) ?: return null
        return SimpleWorkout(
            meta = SimpleWorkoutMeta(
                name = decoded.meta.name,
                description = decoded.meta.description,
            ),
            intervals = decoded.intervals.map { iv ->
                SimpleWorkoutInterval(
                    duration = iv.duration.toDouble(),
                    steps = iv.steps.map { st ->
                        SimpleWorkoutStep(
                            duration = st.duration.toDouble(),
                            power = st.power?.toDouble(),
                        )
                    },
                )
            },
            fromFile = decoded.fromFile,
        )
    }

    fun readRide(bytes: ByteArray): DecodedRideRecords {
        val messages = FitCodec.decodeFit(bytes)
        val records = ArrayList<FitRecordInput>()
        val events = ArrayList<FitEventInput>()
        val laps = ArrayList<FitLapInput>()
        var ftp: Double? = null
        var sportRaw: String? = null
        var subSportRaw: String? = null
        var device: String? = null

        for (msg in messages) {
            val f = msg.fields
            when (msg.name) {
                "file_id" -> if (device == null) {
                    val maker = f.stringOrNull("manufacturer") ?: f.doubleOrNull("manufacturer")?.toLong()?.toString()
                    val product = f.doubleOrNull("product")?.toLong()?.toString() ?: f.stringOrNull("product")
                    if (maker != null || product != null) device = "${maker ?: "?"}:${product ?: "?"}"
                }
                "record" -> {
                    val ts = toMs(f.doubleOrNull("timestamp")) ?: continue
                    val power = f.doubleOrNull("power")
                    val hr = f.doubleOrNull("heart_rate")
                    val cad = f.doubleOrNull("cadence")
                    val speed = f.doubleOrNull("enhanced_speed") ?: f.doubleOrNull("speed")
                    val dist = f.doubleOrNull("distance")
                    val alt = f.doubleOrNull("enhanced_altitude") ?: f.doubleOrNull("altitude")
                    val grade = f.doubleOrNull("grade")
                    val lat = f.doubleOrNull("position_lat")
                    val lon = f.doubleOrNull("position_long")
                    records.add(
                        FitRecordInput(
                            timestampMs = ts,
                            power = power,
                            heartRate = hr,
                            cadence = cad,
                            speed = speed,
                            distance = dist,
                            altitude = alt,
                            grade = grade,
                            positionLat = lat,
                            positionLong = lon,
                            stanceTime = f.doubleOrNull("stance_time"),
                            verticalOscillation = f.doubleOrNull("vertical_oscillation"),
                            stepLength = f.doubleOrNull("step_length"),
                            verticalRatio = f.doubleOrNull("vertical_ratio"),
                            stanceTimeBalance = f.doubleOrNull("stance_time_balance"),
                            leftRightBalance = f.doubleOrNull("left_right_balance"),
                            smo2 = f.doubleOrNull("saturated_hemoglobin_percent"),
                            thb = f.doubleOrNull("total_hemoglobin_conc"),
                            coreTemperature = f.doubleOrNull("core_temperature"),
                            temperature = f.doubleOrNull("temperature"),
                            respirationRate = f.doubleOrNull("respiration_rate"),
                        ),
                    )
                }
                "event" -> {
                    val ts = toMs(f.doubleOrNull("timestamp")) ?: continue
                    val ev = f.stringOrNull("event") ?: continue
                    val evType = f.stringOrNull("event_type") ?: continue
                    events.add(FitEventInput(ts, ev, evType))
                }
                "lap" -> {
                    val ts = toMs(f.doubleOrNull("timestamp")) ?: continue
                    val st = toMs(f.doubleOrNull("start_time"))
                    laps.add(
                        FitLapInput(
                            startTimeMs = st,
                            timestampMs = ts,
                            trigger = f.stringOrNull("lap_trigger"),
                            intensity = f.stringOrNull("intensity"),
                        ),
                    )
                }
                "session" -> {
                    if (ftp == null) ftp = f.doubleOrNull("threshold_power")?.takeIf { it > 0.0 }
                    if (sportRaw == null) sportRaw = f.stringOrNull("sport")
                    if (subSportRaw == null) subSportRaw = f.stringOrNull("sub_sport")
                }
                "sport" -> {
                    if (sportRaw == null) sportRaw = f.stringOrNull("sport")
                    if (subSportRaw == null) subSportRaw = f.stringOrNull("sub_sport")
                }
            }
        }

        val out = samplesFromRecords(records, events, laps)
        val sport = sportOf(sportRaw)
        val subSport = fitSubSportOf(sport, subSportRaw)
        return out.copy(
            ftp = ftp,
            sport = sport,
            subSport = subSport,
            workout = workoutOf(messages),
            device = device,
        )
    }

    /**
     * Legacy-compatible summary helper matching `fitToSamples` in `src/training/fit-records.js`:
     * pauses removed, missing power/HR/cadence coerced to `0`.
     */
    fun fitToSamples(bytes: ByteArray): FitSamplesOutput = fitToSamples(readRide(bytes))

    fun fitToSamples(ride: DecodedRideRecords): FitSamplesOutput {
        if (ride.samples.isEmpty()) {
            return FitSamplesOutput(ride.start, ride.distance, ride.ftp, ride.sport, ride.subSport, emptyList())
        }
        val paused = BooleanArray(ride.samples.size)
        for (p in ride.pauses) {
            for (t in max(0, p.start) until min(ride.samples.size, p.end)) paused[t] = true
        }
        val active = ArrayList<RideSample>(ride.samples.size)
        for (t in ride.samples.indices) {
            if (paused[t]) continue
            val s = ride.samples[t]
            active.add(
                s.copy(
                    power = s.power ?: 0.0,
                    heartRate = s.heartRate ?: 0.0,
                    cadence = s.cadence ?: 0.0,
                ),
            )
        }
        return FitSamplesOutput(
            start = ride.start,
            distance = ride.distance,
            ftp = ride.ftp,
            sport = ride.sport,
            subSport = ride.subSport,
            samples = active,
        )
    }
}
