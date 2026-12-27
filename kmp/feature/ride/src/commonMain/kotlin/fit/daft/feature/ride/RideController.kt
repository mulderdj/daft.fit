package fit.daft.feature.ride

import fit.daft.training.history.RunPower
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CancellationException
import kotlin.time.TimeSource
import fit.daft.ui.designsystem.i18n.DaftStrings
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlin.math.roundToInt
import kotlin.math.abs
import fit.daft.domain.partner.VirtualPartner
import fit.daft.domain.partner.PartnerMode
import fit.daft.domain.course.CoursePosition
import fit.daft.domain.model.WorkoutStep
import fit.daft.domain.tests.TestTickAction
import fit.daft.domain.tests.TestSession
import fit.daft.domain.analytics.AnalyticsConstants
import fit.daft.domain.watch.AutoPauseMode
import fit.daft.domain.powermatch.PowerMatchPrefs
import fit.daft.domain.analytics.SessionStats
import fit.daft.domain.analytics.TelemetrySample
import fit.daft.domain.course.CourseEffect
import fit.daft.domain.course.CourseFollower
import fit.daft.domain.fuelling.FuellingTracker
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.domain.model.Workout
import fit.daft.domain.partner.PartnerTracker
import fit.daft.domain.physics.PhysicsModel
import fit.daft.domain.physics.PhysicsOptions
import fit.daft.domain.powermatch.PowerMatchActivationState
import fit.daft.domain.powermatch.PowerMatchDispatchGate
import fit.daft.domain.powermatch.PowerMatchSample
import fit.daft.domain.powermatch.PowerMatcher
import fit.daft.domain.powermatch.isExternalPowerActive
import fit.daft.domain.voicecoach.CoachLine
import fit.daft.domain.voicecoach.CoachSnapshot
import fit.daft.domain.voicecoach.PhraseProvider
import fit.daft.domain.voicecoach.RunCoaching
import fit.daft.domain.voicecoach.VoiceCoach
import fit.daft.domain.watch.SessionWatch
import fit.daft.domain.watch.WatchEffect
import fit.daft.domain.workouts.BuiltInWorkouts
import fit.daft.domain.workouts.RunWorkouts
import fit.daft.domain.workouts.timedFor
import fit.daft.domain.workouts.withRampSteps
import fit.daft.fit.FitActivityInput
import fit.daft.fit.FitActivityItem
import fit.daft.fit.FitEventInput
import fit.daft.fit.FitLapInput
import fit.daft.fit.FitWorkoutInput
import fit.daft.fit.FitWorkoutIntervalInput
import fit.daft.fit.FitWorkoutStepInput
import fit.daft.fit.LocalActivity
import fit.daft.hardware.audio.SoundController
import fit.daft.hardware.ble.BleDeviceManager
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorEvent
import fit.daft.hardware.ble.SensorRole
import fit.daft.hardware.gps.GpsTracker
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.tts.TtsPriority
import fit.daft.hardware.tts.TtsSpeakOptions
import fit.daft.hardware.wake.WakeLockController
import fit.daft.storage.db.DaftStore
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Summary
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.ui.charts.LiveTelemetryPoint
import fit.daft.ui.charts.WorkoutProfileBlock
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import fit.daft.ui.maps.RouteMapPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import fit.daft.hardware.ble.ControlMode as BleControlMode

/**
 * Live ride state-machine orchestrator bridging `:core:domain`, `:core:hardware`,
 * `:core:fit`, `:core:training`, and `:core:storage`.
 *
 * Key invariants:
 * - Power Match NEVER mutates `powerTarget` (only sends an offset to the trainer).
 * - Live Beacon only starts when the rider turns it on (before or during a ride) and auto-stops on
 *   ride stop/finish/discard, so it is OFF for every next ride.
 * - Missing sensor readings remain `null` (never coerced to `0` for absent HR/cadence averages).
 */
class RideController(
    private val scope: CoroutineScope,
    private val bleManager: BleDeviceManager,
    private val store: DaftStore,
    private val kvStore: KeyValueStore,
    private val gpsTracker: GpsTracker? = null,
    private val soundController: SoundController? = null,
    private val ttsEngine: TtsEngine? = null,
    private val wakeLock: WakeLockController? = null,
    private val beaconBridge: RideBeaconBridge = NoOpRideBeaconBridge(),
    phraseProvider: PhraseProvider = LocalizedPhraseProvider(DaftLocale.EN),
    ftp: Double = 250.0,
    weightKg: Double = 75.0,
    wprime: Double = AnalyticsConstants.DEFAULT_WPRIME,
    /** The power W′bal drains above, when it is not the FTP (a 3 + 12 min test's CP). */
    cp: Double? = null,
    /** The rider took over a test's result: a new FTP, or CP and W′ for W′bal. */
    private val onTestResult: (ftp: Double?, cp: Double?, wprime: Double?) -> Unit = { _, _, _ -> },
    /** A ride was recorded: its activity id. */
    private val onRideSaved: suspend (activityId: String) -> Unit = {},
    riderBikeMassKg: Double = 85.0,
    private val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    private val clockMs: () -> Long = { 0L },
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = false },
) {
    /** The messages in the rider's language. */
    var text: (key: String, params: Map<String, Any?>) -> String = { key, params -> DaftStrings.t(key, params) }

    private val initialKind = ActivityKind.fromWire(kvStore.getString(ACTIVITY_KIND_KV_KEY)) ?: ActivityKind.RIDE_INDOOR
    private val watch = SessionWatch(ftp = ftp, activityKind = initialKind)
    private var wprime: Double = wprime
    private var cp: Double? = cp
    private var stats = SessionStats(ftp = ftp, weight = weightKg, wprime = wprime, cp = cp)
    private val figures = RideFiguresTracker()
    private var testSession: TestSession? = null
    /** FTP and weight changed during a ride: they count from the next one. */
    private var pendingAthlete: Pair<Double, Double>? = null
    private val physics = PhysicsModel(PhysicsOptions(mass = riderBikeMassKg))
    private val powerMatcher = PowerMatcher()
    private val courseFollower = CourseFollower()
    private val partnerTracker = PartnerTracker()
    private var coursePosition: CoursePosition? = null
    private val fuellingTracker = FuellingTracker(ftp = ftp)
    private val voiceCoach = VoiceCoach(chattiness = 0, tone = 3, provider = phraseProvider)
    private var coachVoiceId: String = ""

    /**
     * Applies the rider's Voice Coach and auto-pause settings (Settings > Ride behaviour).
     * Not a [RideIntent]: the app shell calls it at start-up and whenever the settings change.
     * [autoPause] is "off" or an [AutoPauseMode] wire name.
     */
    fun applyRideBehaviour(chattiness: Int, tone: Int, voiceId: String, autoPause: String) {
        voiceCoach.configure(chattiness = chattiness, tone = tone)
        coachVoiceId = voiceId
        val mode = AutoPauseMode.fromWire(autoPause)
        watch.configure(autoPauseEnabled = autoPause != "off", autoPauseMode = mode)
    }

    /** Take the trainer's or a speed sensor's own speed; off, a ride on the trainer goes as fast as its power says. */
    private var sensorSpeedWins = false

    fun applyStartAndSpeed(autoStart: Boolean, autoPauseKmh: Double, sensorSpeed: Boolean) {
        watch.configure(autoStartEnabled = autoStart, autoPauseKmh = autoPauseKmh)
        sensorSpeedWins = sensorSpeed
    }

    /** The rider's FTP and weight after a change in their profile. A running activity keeps the ones it started with. */
    fun applyAthlete(ftp: Double, weightKg: Double, wprime: Double = this.wprime, cp: Double? = this.cp) {
        this.wprime = wprime
        this.cp = cp
        if (!watch.isStopped()) {
            pendingAthlete = ftp to weightKg
            return
        }
        watch.configure(ftp = ftp)
        stats = SessionStats(ftp = ftp, weight = weightKg, wprime = wprime, cp = cp)
        _state.update { it.copy(ftp = ftp, weightKg = weightKg, runThresholdPower = RunPower.inUse(kvStore)) }
    }

    private val _state = MutableStateFlow(
        RideUiState(
            ftp = ftp,
            runThresholdPower = RunPower.inUse(kvStore),
            weightKg = weightKg,
            activityKind = initialKind,
            powerMatchEnabled = kvStore.getString(POWER_MATCH_KV_KEY) == "true",
            availableWorkouts = BuiltInWorkouts.all() + RunWorkouts.all(),
            selectedScreenIndex = savedScreen(initialKind),
            indicatorVariants = IndicatorKind.entries.associateWith { IndicatorVariant.of(kvStore.getString(INDICATOR_KV_PREFIX + it.id)) },
            liveBeaconActive = false,
        ),
    )
    val state: StateFlow<RideUiState> = _state.asStateFlow()

    private val _laps = MutableSharedFlow<Pair<Int, Int>>(extraBufferCapacity = 4)
    /** Each lap the rider marks: its number, and its seconds (in a workout, those the interval ran). */
    val laps: SharedFlow<Pair<Int, Int>> = _laps.asSharedFlow()

    private val recordedSamples = ArrayList<RideSample>()
    private val fitRecords = ArrayList<FitActivityItem>()
    private val fitLaps = ArrayList<FitLapInput>()
    private val fitEvents = ArrayList<FitEventInput>()
    private val powerWindow = ArrayDeque<Double>()
    private val liveChartBuffer = ArrayList<LiveTelemetryPoint>()
    private val routeBuffer = ArrayList<RouteMapPoint>()

    private var rideStartMs: Long = 0L
    private var lapStartMs: Long = 0L
    private var sampleSeq: Int = 0
    private var latestSensorPower: Double? = null

    /** Which sensor each number came from, so that a sensor that is gone does not go on giving its last one. */
    private val readBy = HashMap<String, String>()

    private fun forgetReadings(identifier: String) {
        if (readBy["power"] == identifier) latestSensorPower = null
        if (readBy["heartRate"] == identifier) latestHeartRate = null
        if (readBy["cadence"] == identifier) latestCadence = null
    }
    private var latestTrainerPower: Double? = null
    private var latestTrainerPowerMs: Long? = null
    private var latestHeartRate: Double? = null
    private var latestCadence: Double? = null
    private var latestSpeedMps: Double? = null
    private var latestSmo2: Double? = null
    private var latestCoreTemp: Double? = null
    private var latestThb: Double? = null
    private var latestSkinTemp: Double? = null
    private var lastSensorSpeedMs: Long = Long.MIN_VALUE / 2
    private var lastDispatchedOffset: Int? = null
    private var lastDispatchMs: Long = Long.MIN_VALUE / 2
    private var baseWorkoutTarget: Double = 0.0
    private var virtualSpeedMps: Double = 0.0
    private var virtualDistanceM: Double = 0.0
    private var virtualAltitudeM: Double = 0.0
    private var virtualAscentM: Double = 0.0

    private var eventJob: Job? = null
    private var tickJob: Job? = null

    init {
        eventJob = scope.launch {
            bleManager.events.collect { event -> handleSensorEvent(event) }
        }
    }

    private var runIncline: Double = 0.0
    private var latestIncline: Double? = null
    private var latestInclineMs: Long = Long.MIN_VALUE / 2
    /** What the runner covered in the last second; null when nothing measured it. */
    private var movedM: Double? = null

    /** The slope the climb is counted with: a treadmill's own incline, else the one its workout asks for. */
    private fun climbSlope(now: Long): Double {
        val s = _state.value
        if (!s.activityKind.isRun) return s.slopeTarget
        return latestIncline?.takeIf { now - latestInclineMs <= 3_500L } ?: if (s.activityKind.isIndoor) runIncline else 0.0
    }

    /** The rider's running threshold pace, seconds per km: a run's steps are a share of it. The app sets it. */
    var thresholdPace: () -> Double? = { null }

    /** The voice coach says paces per mile. The app sets it from the rider's units. */
    var imperial: Boolean = false

    /** A run test's threshold pace, seconds per km, taken over by the rider. The app sets it. */
    var onThresholdPace: (Int) -> Unit = {}

    /** The ride's clock, a tick per second. The app starts it once, for as long as the rider's graph lives. */
    fun startTickLoop() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            val clock = TimeSource.Monotonic.markNow()
            var next = 0L
            while (isActive) {
                // one tick per second of real time: what a tick takes itself must not slow the ride's clock
                next += 1_000L
                val wait = next - clock.elapsedNow().inWholeMilliseconds
                if (wait < -MAX_CATCH_UP_MS) next = clock.elapsedNow().inWholeMilliseconds
                delay(wait.coerceIn(0L, 1_000L))
                try {
                    tickOneSecond()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // one bad second (a full disk, a closing store) must not stop the ride's clock
                    println("RideController: tick failed: ${e::class.simpleName}")
                }
            }
        }
    }

    fun stopTickLoop() {
        tickJob?.cancel()
        tickJob = null
    }

    fun dispose() {
        stopTickLoop()
        eventJob?.cancel()
        eventJob = null
    }

    fun dispatch(intent: RideIntent) {
        scope.launch { handleIntent(intent) }
    }

    /** One thing at a time: a tick must not write a sample while the ride is being saved. */
    private val turn = Mutex()

    suspend fun handleIntent(intent: RideIntent): Unit = turn.withLock {
        when (intent) {
            RideIntent.Start -> startRide()
            RideIntent.Pause -> pauseRide()
            RideIntent.Resume -> resumeRide()
            RideIntent.Lap -> recordLap()
            RideIntent.RequestFinish -> _state.update { it.copy(showFinishDialog = true) }
            RideIntent.DismissFinish -> _state.update { it.copy(showFinishDialog = false) }
            is RideIntent.FinishAndSave -> finishAndSave(intent.rideName)
            RideIntent.DiscardRide -> discardRide()
            is RideIntent.SetControlMode -> setControlMode(intent.mode)
            is RideIntent.AdjustPowerTarget -> setPowerTarget((_state.value.powerTarget + intent.deltaWatts).coerceAtLeast(0.0))
            is RideIntent.SetPowerTarget -> setPowerTarget(intent.watts.coerceAtLeast(0.0))
            is RideIntent.AdjustWorkoutScale -> adjustWorkoutScale(intent.deltaPercent)
            is RideIntent.SetResistanceTarget -> setResistanceTarget(intent.percent)
            is RideIntent.SetSlopeTarget -> setSlopeTarget(intent.grade)
            is RideIntent.SelectWorkout -> selectWorkout(intent.workout)
            RideIntent.SkipInterval -> applyWatchEffects(watch.step())
            RideIntent.PreviousInterval -> applyWatchEffects(watch.back())
            is RideIntent.ToggleWorkoutPicker -> _state.update { it.copy(showWorkoutPicker = intent.open) }
            RideIntent.ToggleOutdoorTheme -> _state.update { it.copy(outdoorHighContrast = !it.outdoorHighContrast) }
            is RideIntent.SetLiveBeacon -> setLiveBeacon(intent.enabled, intent.circleId)
            RideIntent.RefreshBeaconChoices -> refreshBeaconChoices()
            is RideIntent.SetActivityKind -> setActivityKind(intent.kind)
            is RideIntent.SetTrainerModeLock -> _state.update { it.copy(trainerModeLocked = intent.locked) }
            is RideIntent.SetPowerMatchEnabled -> setPowerMatchEnabled(intent.enabled)
            is RideIntent.SelectScreen -> {
                val index = intent.index.coerceAtLeast(0)
                kvStore.putString(screenKey(_state.value.activityKind), index.toString())
                _state.update { it.copy(selectedScreenIndex = index) }
            }
            is RideIntent.CycleIndicator -> {
                val next = IndicatorVariant.of(_state.value.indicatorVariants[intent.kind]?.id).next()
                kvStore.putString(INDICATOR_KV_PREFIX + intent.kind.id, next.id)
                _state.update { it.copy(indicatorVariants = it.indicatorVariants + (intent.kind to next)) }
            }
            RideIntent.ApplyTestResult -> applyTestResult()
            RideIntent.DismissTestResult -> _state.update { it.copy(testOutcome = null) }
            is RideIntent.ToggleLayoutEditor -> _state.update { it.copy(showLayoutEditor = intent.open) }
            RideIntent.DismissError -> _state.update { it.copy(errorMessage = null) }
        }
    }

    private suspend fun startRide() {
        val now = clockMs()
        if (watch.isStopped()) newRide(now)
        begin(now, watch.start())
    }

    private fun newRide(now: Long) {
        resetRideBuffers(now)
        // A beacon that is on here was started by the rider for this ride (the last one's stopped with it).
        _state.update { it.copy(lastSavedActivityId = null) }
    }

    /** Everything that starts with the clock, whether the rider tapped Start or the first watts did. */
    private suspend fun begin(now: Long, effects: List<WatchEffect>) {
        fitEvents.add(FitEventInput(timestamp = now, event = "timer", eventType = "start", startTime = now))
        gpsTracker?.setRecording(true)
        gpsTracker?.start()
        wakeLock?.onWatchStatus("started")
        applyWatchEffects(effects)
        val workout = _state.value.workout
        if (workout?.meta?.test != null && testSession == null) testSession = TestSession(workout, _state.value.weightKg, text)
        if (workout != null && !watch.isWorkoutStarted()) {
            applyWatchEffects(watch.startWorkout())
        }
        // The route's own height, not 0 m: a new ride just reset it.
        workout?.points?.firstOrNull()?.takeIf { watch.elapsed <= 0.0 }?.let { virtualAltitudeM = it.y }
        partnerTracker.start(watch.elapsed)
        courseFollower.start().forEach { applyCourseEffect(it) }
        bleManager.controllable.setControlMode(_state.value.controlMode.toBle())
        if (_state.value.controlMode == ControlMode.ERG && _state.value.powerTarget > 0.0) {
            bleManager.controllable.setPowerTarget(_state.value.powerTarget)
        }
        syncStateFromWatch()
    }

    private suspend fun pauseRide() {
        val effects = watch.pause()
        fitEvents.add(FitEventInput(timestamp = clockMs(), event = "timer", eventType = "stop"))
        wakeLock?.onWatchStatus("paused")
        applyWatchEffects(effects)
        syncStateFromWatch()
    }

    private suspend fun resumeRide() {
        val effects = watch.resume()
        fitEvents.add(FitEventInput(timestamp = clockMs(), event = "timer", eventType = "start"))
        wakeLock?.onWatchStatus("started")
        applyWatchEffects(effects)
        syncStateFromWatch()
    }

    private suspend fun recordLap() {
        val now = clockMs()
        val length = if (watch.isWorkoutStarted()) _state.value.workout?.intervals?.getOrNull(watch.intervalIndex)?.duration?.toInt() ?: 0 else 0
        val split = if (length > 0) length - watch.lapTime.toInt() else watch.lapTime.toInt()
        if (watch.isStarted() || watch.isPaused()) {
            fitLaps.add(
                FitLapInput(
                    startTime = lapStartMs.takeIf { it > 0L } ?: now,
                    timestamp = now,
                    lapTrigger = "manual",
                ),
            )
            lapStartMs = now
        }
        val effects = watch.lap()
        applyWatchEffects(effects)
        _state.update { it.copy(lapCount = fitLaps.size) }
        syncStateFromWatch()
        if (watch.isStarted()) {
            _laps.tryEmit(fitLaps.size to split.coerceAtLeast(0))
            soundController?.lap()
        }
    }

    private fun setControlMode(mode: ControlMode) {
        if (mode != ControlMode.ERG) {
            powerMatcher.reset()
            lastDispatchedOffset = null
            bleManager.controllable.updatePowerMatchOffset(0.0, active = false)
        }
        bleManager.controllable.setControlMode(mode.toBle())
        _state.update {
            it.copy(
                controlMode = mode,
                powerMatchActive = if (mode == ControlMode.ERG) it.powerMatchActive else false,
                powerMatchOffset = if (mode == ControlMode.ERG) it.powerMatchOffset else 0,
                effectiveErgSetpoint = if (mode == ControlMode.ERG) it.effectiveErgSetpoint else 0,
            )
        }
    }

    private fun setPowerTarget(watts: Double) {
        val clean = if (watts.isFinite() && watts >= 0.0) watts else 0.0
        baseWorkoutTarget = clean
        bleManager.controllable.setPowerTarget(clean)
        _state.update {
            it.copy(
                powerTarget = clean,
                effectiveErgSetpoint = if (it.powerMatchActive) {
                    max(0, jsRoundInt(clean + it.powerMatchOffset))
                } else {
                    jsRoundInt(clean)
                },
            )
        }
    }

    private fun adjustWorkoutScale(deltaPercent: Int) {
        val nextScale = (_state.value.workoutScalePercent + deltaPercent).coerceIn(50, 150)
        _state.update { it.copy(workoutScalePercent = nextScale) }
        if (baseWorkoutTarget > 0.0) {
            val scaled = jsRoundInt(baseWorkoutTarget * (nextScale / 100.0)).toDouble()
            bleManager.controllable.setPowerTarget(scaled)
            _state.update {
                it.copy(
                    powerTarget = scaled,
                    effectiveErgSetpoint = if (it.powerMatchActive) {
                        max(0, jsRoundInt(scaled + it.powerMatchOffset))
                    } else {
                        jsRoundInt(scaled)
                    },
                )
            }
        }
    }

    private fun setResistanceTarget(percent: Double) {
        val clamped = percent.coerceIn(0.0, 100.0)
        bleManager.controllable.setResistanceTarget(clamped)
        _state.update { it.copy(resistanceTarget = clamped) }
    }

    private fun setSlopeTarget(grade: Double) {
        val clamped = grade.coerceIn(-25.0, 25.0)
        bleManager.controllable.setSlopeTarget(clamped)
        _state.update { it.copy(slopeTarget = clamped, gradePct = clamped) }
    }

    /** Kept for the next visit; ignored while an activity runs. */
    private fun setActivityKind(kind: ActivityKind) {
        if (!watch.isStopped() || _state.value.watchStatus != TimerStatus.STOPPED) return
        kvStore.putString(ACTIVITY_KIND_KV_KEY, kind.wireName)
        watch.configure(activityKind = kind)
        // A ride and a run each open on the screen last in view.
        _state.update { it.copy(activityKind = kind, selectedScreenIndex = savedScreen(kind), runThresholdPower = RunPower.inUse(kvStore)) }
    }

    private suspend fun speak(lines: List<CoachLine>) {
        for (line in lines) {
            val prio = when (line.priority.wireName) {
                "high" -> TtsPriority.HIGH
                "low" -> TtsPriority.LOW
                else -> TtsPriority.NORMAL
            }
            ttsEngine?.say(line.text, TtsSpeakOptions(priority = prio, voice = coachVoiceId, tone = voiceCoach.tone))
        }
    }

    private suspend fun selectWorkout(picked: Workout?) {
        // A step by distance lasts as long as this rider takes for it.
        val workout = picked?.withRampSteps()?.timedFor(thresholdPace())
        // A run's workout asks for a run; a ride's changes nothing.
        val kind = ActivityKind.kindForWorkout(workout, _state.value.activityKind)
        if (kind != _state.value.activityKind) setActivityKind(kind)
        val effects = watch.loadWorkout(workout)
        testSession = null
        courseFollower.loadWorkout(workout).forEach { applyCourseEffect(it) }
        partnerTracker.loadWorkout(workout, PartnerStore.attempts(kvStore, VirtualPartner.routeKey(workout)))
        coursePosition = null
        val totalDur = workout?.intervals?.sumOf { iv ->
            iv.duration ?: iv.steps.sumOf { s -> s.duration ?: 0.0 }
        } ?: 0.0
        fuellingTracker.setPlannedDurationSec(totalDur)
        val blocks = buildWorkoutBlocks(workout, _state.value.ftp)
        _state.update {
            it.copy(
                workout = workout,
                workoutBlocks = blocks,
                coursePoints = workout?.points.orEmpty().mapNotNull { p ->
                    val lat = p.positionLat
                    val lon = p.positionLon
                    if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) RouteMapPoint(lat, lon) else null
                },
                courseProgress = null,
                partnerUpdate = null,
                workoutPlayheadSec = 0.0,
                workoutScalePercent = 100,
                showWorkoutPicker = false,
            )
        }
        applyWatchEffects(effects)
        syncStateFromWatch()
    }

    private suspend fun setLiveBeacon(enabled: Boolean, circleId: String?) {
        if (enabled) {
            refreshBeaconChoices()
            val ok = beaconBridge.start(circleId)
            _state.update { s ->
                val circle = s.beaconCircles.firstOrNull { circleId == null || it.id == circleId }
                s.copy(
                    liveBeaconActive = ok,
                    beaconCircleName = if (ok) circle?.name else null,
                    errorMessage = if (ok) s.errorMessage else "Live Beacon couldn't start",
                )
            }
        } else {
            beaconBridge.stop()
            _state.update { it.copy(liveBeaconActive = false, beaconCircleName = null) }
        }
    }

    private fun refreshBeaconChoices() {
        val choices = beaconBridge.choices()
        _state.update { it.copy(beaconCircles = choices.circles, hasPrivateArea = choices.hasPrivateArea) }
    }

    private fun setPowerMatchEnabled(enabled: Boolean) {
        kvStore.putString(POWER_MATCH_KV_KEY, enabled.toString())
        if (!enabled) {
            powerMatcher.reset()
            lastDispatchedOffset = null
            bleManager.controllable.updatePowerMatchOffset(0.0, active = false)
        }
        _state.update {
            it.copy(
                powerMatchEnabled = enabled,
                powerMatchActive = if (enabled) it.powerMatchActive else false,
                powerMatchOffset = if (enabled) it.powerMatchOffset else 0,
                effectiveErgSetpoint = if (enabled) it.effectiveErgSetpoint else jsRoundInt(it.powerTarget),
            )
        }
    }

    /**
     * Drives one 1 Hz telemetry/clock/analytics/persistence cycle.
     * Directly callable from deterministic tests.
     */
    suspend fun tickOneSecond(): Unit = turn.withLock { tick() }

    private suspend fun tick() {
        val now = clockMs()
        val power = latestSensorPower
        val hr = latestHeartRate
        val cad = latestCadence

        // Feed auto-start / auto-pause signals into SessionWatch
        if (cad != null) watch.onCadence(cad)
        latestSpeedMps?.let { watch.onSpeed(it) }
        val before = watch.watchStatus
        val autoEffects = watch.onPower1s(watts = power ?: 0.0, editingLayout = _state.value.showLayoutEditor)
        val after = watch.watchStatus
        when {
            before != TimerStatus.STARTED && before != TimerStatus.PAUSED && after == TimerStatus.STARTED -> {
                newRide(now)
                begin(now, autoEffects)
            }
            else -> {
                if (before != after) {
                    fitEvents.add(FitEventInput(timestamp = now, event = "timer", eventType = if (after == TimerStatus.STARTED) "start" else "stop"))
                    wakeLock?.onWatchStatus(if (after == TimerStatus.STARTED) "started" else "paused")
                }
                if (autoEffects.isNotEmpty()) applyWatchEffects(autoEffects)
            }
        }

        val wasStarted = watch.isStarted()
        if (wasStarted) {
            val tickEffects = watch.tick(movedM)
            applyWatchEffects(tickEffects)
            // A ramp test ends its ramp when the rider can no longer hold half the target.
            if (watch.isWorkoutStarted()) {
                val action = testSession?.tick(watch.intervalIndex, watch.stepIndex, if (_state.value.activityKind.isRun) movedM else power, _state.value.ftp)
                if (action == TestTickAction.LAP) applyWatchEffects(watch.lap())
            }
        }

        // Power Match runs closed-loop without EVER mutating `powerTarget`.
        updatePowerMatch(now)

        if (!wasStarted) {
            // Keep live sensor preview fresh even while stopped/paused.
            _state.update {
                it.copy(
                    power = power,
                    heartRate = hr,
                    cadence = cad,
                    smo2 = latestSmo2,
                    thb = latestThb,
                    coreTempC = latestCoreTemp,
                    skinTempC = latestSkinTemp,
                    watchStatus = watch.watchStatus,
                )
            }
            return
        }

        val gps = gpsTracker?.snapshot?.value
        val kind = _state.value.activityKind
        val speedFromPower = !sensorSpeedWins && kind.isIndoor && !kind.isRun && power != null
        val distanceBefore = virtualDistanceM
        val hasFreshSensorSpeed = !speedFromPower && (now - lastSensorSpeedMs) <= 3_500L && latestSpeedMps != null
        val speedMps: Double
        val distanceM: Double
        val altitudeM: Double?
        val lat: Double? = gps?.lat ?: coursePosition?.positionLat
        val lon: Double? = gps?.lon ?: coursePosition?.positionLon

        if (gps != null && gps.status == ConnectionStatus.CONNECTED && !hasFreshSensorSpeed && gps.lat != null && gps.lon != null) {
            speedMps = gps.speed ?: 0.0
            distanceM = gps.distanceM
            altitudeM = gps.altitude
            virtualSpeedMps = speedMps
            virtualDistanceM = distanceM
            if (altitudeM != null) virtualAltitudeM = altitudeM
            virtualAscentM = gps.ascentM
        } else if (hasFreshSensorSpeed) {
            speedMps = latestSpeedMps!!
            val res = physics.trainerSpeed(
                slope = climbSlope(now) / 100.0,
                dt = 1.0,
                speedPrev = virtualSpeedMps,
                speed = speedMps,
                distance = virtualDistanceM,
                altitude = virtualAltitudeM,
                ascent = virtualAscentM,
            )
            virtualSpeedMps = speedMps
            virtualDistanceM = res.distance
            virtualAltitudeM = res.altitude
            virtualAscentM = res.ascent
            distanceM = res.distance
            altitudeM = res.altitude
        } else if (_state.value.activityKind.isRun) {
            // A run's distance is the speed measured (treadmill, foot pod, GPS), never one from power.
            virtualSpeedMps = 0.0
            speedMps = 0.0
            distanceM = virtualDistanceM
            altitudeM = virtualAltitudeM
        } else {
            val res = physics.virtualSpeedCF(
                power = power ?: 0.0,
                slope = _state.value.slopeTarget / 100.0,
                dt = 1.0,
                speed = virtualSpeedMps,
                distance = virtualDistanceM,
                altitude = virtualAltitudeM,
                ascent = virtualAscentM,
            )
            virtualSpeedMps = res.speed
            virtualDistanceM = res.distance
            virtualAltitudeM = res.altitude
            virtualAscentM = res.ascent
            speedMps = res.speed
            distanceM = res.distance
            altitudeM = res.altitude
        }

        val measured = hasFreshSensorSpeed || (gps != null && gps.status == ConnectionStatus.CONNECTED && gps.lat != null)
        movedM = if (measured) (virtualDistanceM - distanceBefore).coerceAtLeast(0.0) else null

        // Advance CourseFollower & VirtualPartner
        courseFollower.onDistance(distanceM).forEach { applyCourseEffect(it) }
        partnerTracker.onProgress(distanceM, watch.elapsed)
        val partnerUpdate = partnerTracker.onElapsed(watch.elapsed)

        // Advance Fuelling tracker
        val fuelTick = fuellingTracker.tick(power = power ?: 0.0, elapsedSec = watch.elapsed, dt = 1.0)
        if (fuelTick.reminder != null) {
            soundController?.fuel()
            // As Fuelling's own reminder text: a serving for the time between two reminders.
            val minutes = fuellingTracker.reminderMinutes.coerceAtLeast(1)
            val rate = fuelTick.intake.targetGh.takeIf { it > 0 } ?: 45
            tell("kmp.ride.fuelCheck", mapOf("g" to maxOf(15, (rate * minutes / 60.0).roundToInt()), "min" to (watch.elapsed / 60.0).roundToInt()))
        }

        // Advance VoiceCoach
        val activeWorkout = _state.value.workout
        if (watch.isWorkoutStarted() && activeWorkout != null && activeWorkout.intervals.isNotEmpty()) {
            speak(
                voiceCoach.tick(
                    CoachSnapshot(
                        elapsed = watch.elapsed.toInt(),
                        intervalIndex = watch.intervalIndex,
                        lapTime = watch.lapTime,
                        intervals = activeWorkout.intervals,
                        ftp = _state.value.ftp,
                        power = power ?: 0.0,
                        powerTarget = _state.value.powerTarget.takeIf { it > 0.0 },
                        run = if (kind.isRun) RunCoaching(thresholdPace(), speedMps, imperial) else null,
                    ),
                ),
            )
        }

        // Preserve strict null-means-missing for HR/cadence/power in SessionStats.
        val sample = TelemetrySample(
            power = power,
            heartRate = hr,
            cadence = cad,
            speed = speedMps,
            target = _state.value.powerTarget.takeIf { it > 0.0 },
            interval = watch.intervalIndex,
        )
        stats.push(sample)
        val summary = stats.summary()
        val live = figures.push(watch.elapsed, distanceM, altitudeM, power, hr, cad)

        // Rolling 3s / 10s / 30s power averages
        if (power != null) {
            powerWindow.addLast(power)
            while (powerWindow.size > 30) powerWindow.removeFirst()
        }
        val p3 = if (powerWindow.isNotEmpty()) powerWindow.toList().takeLast(3).average() else null
        val p10 = if (powerWindow.isNotEmpty()) powerWindow.toList().takeLast(10).average() else null
        val p30 = if (powerWindow.isNotEmpty()) powerWindow.toList().takeLast(30).average() else null

        val seq = ++sampleSeq
        val rideSample = RideSample(
            power = power,
            heartRate = hr,
            cadence = cad,
            speed = speedMps,
            distance = distanceM,
            altitude = altitudeM,
            lat = lat,
            lon = lon,
        )
        recordedSamples.add(rideSample)
        fitRecords.add(
            FitActivityItem.Record(
                timestamp = now,
                positionLat = lat,
                positionLong = lon,
                altitude = altitudeM,
                grade = _state.value.gradePct,
                heartRate = hr,
                cadence = cad,
                power = power,
                speed = speedMps,
                distance = distanceM,
                saturatedHemoglobinPercent = latestSmo2,
                coreTemperature = latestCoreTemp,
            ),
        )

        // Persist 1 Hz sample for crash recovery.
        val persistedJson = buildJsonObject {
            put("id", "s_${seq.toString().padStart(6, '0')}")
            put("seq", seq)
            put("ts", now)
            if (power != null) put("power", power)
            if (hr != null) put("hr", hr)
            if (cad != null) put("cadence", cad)
            put("speed", speedMps)
            put("distance", distanceM)
            if (altitudeM != null) put("altitude", altitudeM)
            if (lat != null) put("lat", lat)
            if (lon != null) put("lon", lon)
            if (latestSmo2 != null) put("smo2", latestSmo2)
            if (latestCoreTemp != null) put("coreTemp", latestCoreTemp)
            if (_state.value.powerTarget > 0.0) put("target", _state.value.powerTarget)
            put("interval", watch.intervalIndex)
        }
        store.put(DaftStore.STORE_SESSION, persistedJson)

        val livePoint = LiveTelemetryPoint(
            power = power,
            heartRate = hr,
            cadence = cad,
            targetPower = _state.value.powerTarget.takeIf { it > 0.0 },
        )
        liveChartBuffer.add(livePoint)
        if (liveChartBuffer.size > MAX_LIVE_CHART_POINTS) {
            liveChartBuffer.removeAt(0)
        }

        val routePt = if (lat != null && lon != null) RouteMapPoint(lat, lon) else null
        if (routePt != null) {
            routeBuffer.add(routePt)
        }

        val playheadSec = if (activeWorkout != null) {
            SessionWatch.resolveWorkoutSecond(
                intervals = activeWorkout.intervals,
                intervalIndex = watch.intervalIndex,
                stepIndex = watch.stepIndex,
                stepDuration = watch.stepDuration.takeIf { it > 0.0 },
                stepTimeRemaining = watch.stepTime.coerceAtLeast(0.0),
            )
        } else {
            0.0
        }

        _state.update {
            it.copy(
                watchStatus = watch.watchStatus,
                workoutStatus = watch.workoutStatus,
                power = power,
                power3s = p3,
                power10s = p10,
                power30s = p30,
                heartRate = hr,
                cadence = cad,
                speedMps = speedMps,
                distanceM = distanceM,
                altitudeM = altitudeM,
                ascentM = virtualAscentM,
                smo2 = latestSmo2,
                thb = latestThb,
                coreTempC = latestCoreTemp,
                skinTempC = latestSkinTemp,
                figures = live,
                cues = stats.cues(it.powerTarget.takeIf { _ -> it.controlMode == ControlMode.ERG } ?: 0.0, text),
                lat = lat,
                lon = lon,
                elapsedSec = watch.elapsed.toInt(),
                lapTimeSec = watch.lapTime.toInt(),
                intervalTimeSec = watch.lapTime.toInt(),
                cadenceTarget = stepNow()?.cadence?.takeIf { c -> c > 0.0 },
                stepTimeSec = watch.stepTime.toInt(),
                intervalMetersLeft = intervalMetersLeft(),
                intervalIndex = watch.intervalIndex,
                stepIndex = watch.stepIndex,
                workoutRan = watch.workoutRan,
                workoutPlayheadSec = playheadSec,
                summary = summary,
                fuelling = fuelTick,
                partnerUpdate = partnerUpdate,
                liveChartSamples = liveChartBuffer.toList(),
                routePoints = routeBuffer.toList(),
                livePosition = routePt ?: it.livePosition,
            )
        }

        if (_state.value.liveBeaconActive) {
            beaconBridge.publishTick(
                RideBeaconSample(
                    timestampMs = now,
                    elapsedSec = watch.elapsed.toInt(),
                    power = power,
                    heartRate = hr,
                    cadence = cad,
                    speedMps = speedMps,
                    distanceM = distanceM,
                    sport = if (_state.value.activityKind.isRun) "running" else "cycling",
                    // A fix that stopped coming says nothing about where the rider is now.
                    lat = lat.takeUnless { gps?.lat != null && now - (gps.timestampMs ?: now) > BEACON_FIX_MAX_AGE_MS },
                    lon = lon.takeUnless { gps?.lat != null && now - (gps.timestampMs ?: now) > BEACON_FIX_MAX_AGE_MS },
                    ascentM = virtualAscentM,
                    step = beaconStep(),
                ),
            )
        }
    }

    private fun beaconStep(): RideBeaconStep? {
        val n = _state.value.workout?.intervals?.size?.takeIf { it > 0 && watch.isWorkoutStarted() } ?: return null
        return RideBeaconStep(
            i = (watch.intervalIndex + 1).coerceIn(1, n),
            n = n,
            leftSec = watch.lapTime.toInt().coerceAtLeast(0),
            power = _state.value.powerTarget.takeIf { it > 0.0 },
            cadence = stepNow()?.cadence?.takeIf { it > 0.0 },
        )
    }

    /**
     * Recovers an unfinished ride from Room `session_samples` by replaying every
     * persisted 1 Hz sample through [SessionStats] (preserving `null` HR/cadence gaps).
     */
    suspend fun recoverActiveSession(): Boolean {
        val rows = store.read(DaftStore.STORE_SESSION)
        if (rows.isEmpty()) return false
        val sorted = rows.sortedWith(
            compareBy<JsonObject>(
                { it["seq"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE },
                { it["ts"]?.jsonPrimitive?.longOrNull ?: Long.MAX_VALUE },
            ),
        )
        val curFtp = _state.value.ftp
        val curWeight = _state.value.weightKg
        stats = SessionStats(ftp = curFtp, weight = curWeight, percentages = zoneTops(), wprime = wprime, cp = cp)
        figures.reset()
        recordedSamples.clear()
        fitRecords.clear()
        liveChartBuffer.clear()
        routeBuffer.clear()
        powerWindow.clear()

        rideStartMs = sorted.first()["ts"]?.jsonPrimitive?.longOrNull ?: clockMs()
        lapStartMs = rideStartMs
        sampleSeq = 0
        var lastDist = 0.0
        var lastAlt: Double? = null
        var lastLat: Double? = null
        var lastLon: Double? = null
        var lastPower: Double? = null
        var lastHr: Double? = null
        var lastCad: Double? = null
        var lastSpeed: Double? = null

        for (row in sorted) {
            val ts = row["ts"]?.jsonPrimitive?.longOrNull ?: rideStartMs
            val power = row["power"]?.jsonPrimitive?.doubleOrNull
            val hr = row["hr"]?.jsonPrimitive?.doubleOrNull
            val cad = row["cadence"]?.jsonPrimitive?.doubleOrNull
            val speed = row["speed"]?.jsonPrimitive?.doubleOrNull
            val dist = row["distance"]?.jsonPrimitive?.doubleOrNull ?: lastDist
            val alt = row["altitude"]?.jsonPrimitive?.doubleOrNull
            val lat = row["lat"]?.jsonPrimitive?.doubleOrNull
            val lon = row["lon"]?.jsonPrimitive?.doubleOrNull
            val target = row["target"]?.jsonPrimitive?.doubleOrNull
            val iv = row["interval"]?.jsonPrimitive?.intOrNull

            stats.push(
                TelemetrySample(
                    power = power,
                    heartRate = hr,
                    cadence = cad,
                    speed = speed,
                    target = target,
                    interval = iv,
                ),
            )
            recordedSamples.add(
                RideSample(
                    power = power,
                    heartRate = hr,
                    cadence = cad,
                    speed = speed,
                    distance = dist,
                    altitude = alt,
                    lat = lat,
                    lon = lon,
                ),
            )
            fitRecords.add(
                FitActivityItem.Record(
                    timestamp = ts,
                    positionLat = lat,
                    positionLong = lon,
                    altitude = alt,
                    heartRate = hr,
                    cadence = cad,
                    power = power,
                    speed = speed,
                    distance = dist,
                ),
            )
            liveChartBuffer.add(LiveTelemetryPoint(power = power, heartRate = hr, cadence = cad, targetPower = target))
            if (lat != null && lon != null) routeBuffer.add(RouteMapPoint(lat, lon))
            if (power != null) {
                powerWindow.addLast(power)
                while (powerWindow.size > 30) powerWindow.removeFirst()
            }
            lastDist = dist
            lastAlt = alt ?: lastAlt
            lastLat = lat ?: lastLat
            lastLon = lon ?: lastLon
            lastPower = power
            lastHr = hr
            lastCad = cad
            lastSpeed = speed
            sampleSeq = max(sampleSeq, row["seq"]?.jsonPrimitive?.intOrNull ?: (sampleSeq + 1))
        }

        virtualDistanceM = lastDist
        if (lastAlt != null) virtualAltitudeM = lastAlt
        if (lastSpeed != null) virtualSpeedMps = lastSpeed
        val summary = stats.summary()
        wakeLock?.onWatchStatus("paused")
        _state.update {
            it.copy(
                watchStatus = TimerStatus.PAUSED,
                elapsedSec = summary.seconds,
                distanceM = lastDist,
                altitudeM = lastAlt,
                lat = lastLat,
                lon = lastLon,
                power = lastPower,
                heartRate = lastHr,
                cadence = lastCad,
                speedMps = lastSpeed,
                summary = summary,
                liveChartSamples = liveChartBuffer.takeLast(MAX_LIVE_CHART_POINTS),
                routePoints = routeBuffer.toList(),
                livePosition = routeBuffer.lastOrNull(),
                liveBeaconActive = false,
                beaconCircleName = null,
            )
        }
        return true
    }

    /**
     * Ends the ride, auto-stops Live Beacon, releases the trainer and wake lock,
     * encodes `.fit` (respecting `workoutRan`), computes `RideSummary`, and saves
     * both atomically while clearing `session_samples`.
     */
    suspend fun finishAndSave(rideName: String? = null): String? {
        val now = clockMs()
        stopBeaconAndHardware()
        showTestResult(stopped = true)
        val workoutRan = watch.workoutRan
        val activeWorkout = _state.value.workout
        watch.stop()
        fitEvents.add(FitEventInput(timestamp = now, event = "timer", eventType = "stop_all"))

        if (recordedSamples.isEmpty()) {
            store.clear(DaftStore.STORE_SESSION)
            resetRideBuffers(now)
            _state.update {
                it.copy(
                    watchStatus = TimerStatus.STOPPED,
                    workoutStatus = TimerStatus.STOPPED,
                    showFinishDialog = false,
                    liveBeaconActive = false,
                    beaconCircleName = null,
                )
            }
            return null
        }

        val kind = _state.value.activityKind
        val (kindSport, kindSubSport) = ActivityKind.fitSportOf(kind)
        val activityId = "ride_${rideStartMs.takeIf { it > 0L } ?: now}"
        val startMs = rideStartMs.takeIf { it > 0L } ?: now
        val finalName = rideName?.takeIf { it.isNotBlank() } ?: activeWorkout?.meta?.name?.takeIf { it.isNotBlank() } ?: if (kind.isRun) "Run" else "Ride"

        val fitWorkout = if (workoutRan && activeWorkout != null) toFitWorkoutInput(activeWorkout) else null
        val lapsToWrite = if (fitLaps.isNotEmpty()) {
            fitLaps.toList()
        } else {
            listOf(FitLapInput(startTime = startMs, timestamp = now))
        }
        // A run's file keeps strides per minute, as FIT does: half the steps a foot pod counts.
        fun kept(cadence: Double?): Double? = if (kind.isRun) cadence?.let { jsRoundInt(it / 2).toDouble() } else cadence
        val fitBytes = LocalActivity.encode(
            FitActivityInput(
                records = fitRecords.map { if (it is FitActivityItem.Record) it.copy(cadence = kept(it.cadence)) else it },
                laps = lapsToWrite,
                events = fitEvents.toList(),
                ftp = _state.value.ftp,
                workout = fitWorkout,
                workoutRan = workoutRan,
                sport = kindSport ?: "cycling",
                subSport = kindSubSport,
                fallbackNowMs = now,
            ),
        )

        val rideSummary = Summary.rideSummary(
            samples = recordedSamples.map { it.copy(cadence = kept(it.cadence)) },
            id = activityId,
            start = startMs,
            name = finalName,
            workoutId = if (workoutRan) activeWorkout?.let { it.id ?: it.meta.name } else null,
            ftp = _state.value.ftp,
            weight = _state.value.weightKg,
            distance = virtualDistanceM.takeIf { it > 0.0 },
            sport = kindSport ?: "cycling",
            subSport = kindSubSport,
            timeZone = timeZone,
        )

        val activityRecord = buildJsonObject {
            put("id", activityId)
            put("name", finalName)
            put("createdAt", startMs)
            put("size", fitBytes.size.toLong())
        }
        val summaryRecord = json.encodeToJsonElement(RideSummary.serializer(), rideSummary).jsonObject

        return try {
            store.saveCompletedActivityAtomically(
                activityRecord = activityRecord,
                fitBlob = fitBytes,
                summaryRecord = summaryRecord,
            )
            resetRideBuffers(now)
            _state.update {
                it.copy(
                    watchStatus = TimerStatus.STOPPED,
                    workoutStatus = TimerStatus.STOPPED,
                    showFinishDialog = false,
                    liveBeaconActive = false,
                    beaconCircleName = null,
                    powerMatchActive = false,
                    powerMatchOffset = 0,
                    effectiveErgSetpoint = jsRoundInt(it.powerTarget),
                    elapsedSec = 0,
                    lapTimeSec = 0,
                    stepTimeSec = 0,
                    lapCount = 0,
                    distanceM = 0.0,
                    summary = null,
                    liveChartSamples = emptyList(),
                    routePoints = emptyList(),
                    livePosition = null,
                    lastSavedActivityId = activityId,
                )
            }
            scope.launch { onRideSaved(activityId) }
            activityId
        } catch (t: Throwable) {
            _state.update { it.copy(errorMessage = text("kmp.ride.saveFailed", mapOf("why" to t.message)), showFinishDialog = false) }
            null
        }
    }

    suspend fun discardRide() {
        stopBeaconAndHardware()
        watch.discard()
        store.clear(DaftStore.STORE_SESSION)
        resetRideBuffers(clockMs())
        _state.update {
            it.copy(
                watchStatus = TimerStatus.STOPPED,
                workoutStatus = TimerStatus.STOPPED,
                showFinishDialog = false,
                liveBeaconActive = false,
                beaconCircleName = null,
                powerMatchActive = false,
                powerMatchOffset = 0,
                effectiveErgSetpoint = jsRoundInt(it.powerTarget),
                elapsedSec = 0,
                lapTimeSec = 0,
                stepTimeSec = 0,
                lapCount = 0,
                distanceM = 0.0,
                summary = null,
                liveChartSamples = emptyList(),
                routePoints = emptyList(),
                livePosition = null,
            )
        }
    }

    private suspend fun stopBeaconAndHardware() {
        if (beaconBridge.active.value || _state.value.liveBeaconActive) {
            beaconBridge.stop()
        }
        gpsTracker?.setRecording(false)
        wakeLock?.onWatchStatus("stopped")
        courseFollower.onStopped()
        partnerTracker.reset()
        powerMatcher.reset()
        lastDispatchedOffset = null
        bleManager.controllable.updatePowerMatchOffset(0.0, active = false)
        bleManager.controllable.onRideStopped()
    }

    /** Where the power zones end, as shares of the FTP; a run has its own five, from its own threshold. */
    private fun zoneTops(): DoubleArray {
        val s = _state.value
        val threshold = s.runThresholdPower?.takeIf { s.activityKind.isRun && s.ftp > 0.0 } ?: return AnalyticsConstants.DEFAULT_PERCENTAGES
        return DoubleArray(RunPower.TOPS.size) { RunPower.TOPS[it] * threshold / s.ftp }
    }

    private fun resetRideBuffers(nowMs: Long) {
        watch.configure(thresholdPaceSecPerKm = thresholdPace())
        _state.update { it.copy(speedTargetMps = null, runThresholdPower = RunPower.inUse(kvStore)) }
        pendingAthlete?.let { (ftp, weight) ->
            pendingAthlete = null
            watch.configure(ftp = ftp)
            _state.update { it.copy(ftp = ftp, weightKg = weight) }
        }
        rideStartMs = nowMs
        lapStartMs = nowMs
        sampleSeq = 0
        recordedSamples.clear()
        fitRecords.clear()
        fitLaps.clear()
        fitEvents.clear()
        liveChartBuffer.clear()
        routeBuffer.clear()
        powerWindow.clear()
        virtualSpeedMps = 0.0
        virtualDistanceM = 0.0
        virtualAltitudeM = 0.0
        virtualAscentM = 0.0
        movedM = null
        stats = SessionStats(ftp = _state.value.ftp, weight = _state.value.weightKg, percentages = zoneTops(), wprime = wprime, cp = cp)
        figures.reset()
        testSession = null
        fuellingTracker.reset()
        voiceCoach.reset()
        powerMatcher.reset()
    }

    private fun updatePowerMatch(nowMs: Long) {
        val st = _state.value
        val active = isExternalPowerActive(
            PowerMatchActivationState(
                enabled = st.powerMatchEnabled,
                mode = st.controlMode,
                target = st.powerTarget,
                controllableConnected = bleManager.controllable.status.value == ConnectionStatus.CONNECTED,
                powerMeterConnected = bleManager.powerMeter.status.value == ConnectionStatus.CONNECTED,
                powerSource = bleManager.sources.sourceOf("power") ?: SensorRole.CONTROLLABLE.identifier,
                controllableId = bleManager.controllable.connectedDeviceId,
                powerMeterId = bleManager.powerMeter.connectedDeviceId,
            ),
        )
        if (!active) {
            if (st.powerMatchActive || st.powerMatchOffset != 0) {
                powerMatcher.reset()
                lastDispatchedOffset = null
                bleManager.controllable.updatePowerMatchOffset(0.0, active = false)
                _state.update {
                    it.copy(
                        powerMatchActive = false,
                        powerMatchOffset = 0,
                        effectiveErgSetpoint = jsRoundInt(it.powerTarget),
                    )
                }
            }
            return
        }

        val meterPower = latestSensorPower ?: return
        val trainerFresh = PowerMatchDispatchGate.isTrainerPowerFresh(latestTrainerPowerMs, nowMs)
        val update = powerMatcher.update(
            PowerMatchSample(
                target = st.powerTarget,
                meterPower = meterPower,
                trainerPower = if (trainerFresh) latestTrainerPower else null,
                cadence = latestCadence,
                dt = 1.0,
                active = true,
            ),
        )

        val shouldSend = PowerMatchDispatchGate.shouldDispatch(
            lastDispatchedOffset = lastDispatchedOffset,
            nextOffset = update.offset,
            lastDispatchMs = lastDispatchMs,
            nowMs = nowMs,
            force = update.reset,
        )
        if (shouldSend) {
            lastDispatchedOffset = update.offset
            lastDispatchMs = nowMs
            bleManager.controllable.updatePowerMatchOffset(update.offset.toDouble(), active = true)
        }

        // Invariant: NEVER mutate `powerTarget` here — only update offset & effective setpoint.
        _state.update {
            it.copy(
                powerMatchActive = true,
                powerMatchOffset = update.offset,
                effectiveErgSetpoint = update.setpoint,
            )
        }
    }

    private fun handleSensorEvent(event: SensorEvent) {
        val now = clockMs()
        when (event) {
            is SensorEvent.Power -> {
                if (event.identifier == SensorRole.CONTROLLABLE.identifier) {
                    latestTrainerPower = event.watts.toDouble()
                    latestTrainerPowerMs = now
                }
                if (event.isPrimary) {
                    latestSensorPower = event.watts.toDouble()
                    readBy["power"] = event.identifier
                }
            }
            is SensorEvent.HeartRate -> if (event.isPrimary) {
                latestHeartRate = event.bpm.toDouble()
                readBy["heartRate"] = event.identifier
            }
            is SensorEvent.Cadence -> if (event.isPrimary) {
                latestCadence = event.rpm.toDouble()
                readBy["cadence"] = event.identifier
            }
            is SensorEvent.Speed -> if (event.isPrimary) {
                latestSpeedMps = event.mps
                lastSensorSpeedMs = now
                gpsTracker?.onSensorSpeedReceived(now)
            }
            is SensorEvent.Metric -> {
                if (event.name == "incline") {
                    latestIncline = event.value
                    latestInclineMs = now
                }
                if (event.name == "smo2" && event.isPrimary) latestSmo2 = event.value
                if (event.name == "thb" && event.isPrimary) latestThb = event.value
                if (event.name == "skinTemperature" && event.isPrimary) latestSkinTemp = event.value
                if (event.name == "coreBodyTemperature" && event.isPrimary) latestCoreTemp = event.value
            }
            is SensorEvent.Lost -> {
                forgetReadings(event.identifier)
                _state.update { cur ->
                    if (event.identifier in cur.dropoutSensors) cur
                    else cur.copy(dropoutSensors = cur.dropoutSensors + event.identifier)
                }
            }
            is SensorEvent.StatusChanged -> {
                if (event.status == ConnectionStatus.DISCONNECTED) forgetReadings(event.identifier)
                if (event.status == ConnectionStatus.CONNECTED) {
                    _state.update { cur ->
                        cur.copy(dropoutSensors = cur.dropoutSensors.filterNot { it == event.identifier })
                    }
                }
            }
            else -> Unit
        }
    }

    private suspend fun applyWatchEffects(effects: List<WatchEffect>) {
        for (effect in effects) {
            when (effect) {
                is WatchEffect.SetControlMode -> setControlMode(effect.mode)
                is WatchEffect.SetPowerTarget -> {
                    baseWorkoutTarget = effect.watts
                    val scaled = if (_state.value.workoutScalePercent != 100) {
                        jsRoundInt(effect.watts * (_state.value.workoutScalePercent / 100.0)).toDouble()
                    } else {
                        effect.watts
                    }
                    bleManager.controllable.setPowerTarget(scaled)
                    _state.update {
                        it.copy(
                            powerTarget = scaled,
                            effectiveErgSetpoint = if (it.powerMatchActive) {
                                max(0, jsRoundInt(scaled + it.powerMatchOffset))
                            } else {
                                jsRoundInt(scaled)
                            },
                        )
                    }
                }
                is WatchEffect.SetSlopeTarget -> setSlopeTarget(effect.slope)
                is WatchEffect.SetInclineTarget -> runIncline = effect.percent
                // comes after the step's incline: a treadmill gets both
                is WatchEffect.SetSpeedTarget -> {
                    _state.update { it.copy(speedTargetMps = effect.mps.takeIf { v -> v > 0.0 }) }
                    bleManager.controllable.setTreadmillTargets(effect.mps, runIncline)
                }
                is WatchEffect.TextCueChanged -> _state.update { it.copy(activeTextCue = effect.message) }
                WatchEffect.BeepInterval -> soundController?.interval()
                WatchEffect.LapRecorded -> {
                    figures.markLap()
                    soundController?.lap()
                }
                is WatchEffect.SetWatchStatus -> {
                    _state.update { it.copy(watchStatus = effect.status) }
                    bleManager.controllable.holdTreadmill(effect.status == TimerStatus.PAUSED)
                }
                is WatchEffect.SetWorkoutStatus -> _state.update { it.copy(workoutStatus = effect.status) }
                WatchEffect.WorkoutDone -> {
                    _state.update { it.copy(workoutStatus = TimerStatus.DONE, speedTargetMps = null) }
                    speak(voiceCoach.done())
                    showTestResult(stopped = false)
                }
                else -> Unit
            }
        }
    }

    /** The result of the built-in test, when it ends or is stopped after its first effort. */
    private fun showTestResult(stopped: Boolean) {
        val session = testSession ?: return
        val test = session.test ?: return
        val result = session.finish(stopped = stopped) ?: return
        val s = _state.value
        _state.update { it.copy(testOutcome = RideTestOutcome(test, result, s.ftp, cp ?: s.ftp, wprime, pace = thresholdPace()?.roundToInt())) }
    }

    private fun applyTestResult() {
        val outcome = _state.value.testOutcome ?: return
        val v = outcome.result.values ?: return
        if (v.pace != null) {
            onThresholdPace(v.pace!!)
            watch.configure(thresholdPaceSecPerKm = v.pace!!.toDouble())
        } else if (outcome.test == "3-12") {
            val newCp = v.cp?.toDouble() ?: return
            val newWprime = v.wprime?.toDouble() ?: return
            cp = newCp
            wprime = newWprime
            // The ride goes on after the test: W′bal follows the new numbers at once.
            stats.setCp(newCp)
            stats.setWprime(newWprime)
            onTestResult(null, newCp, newWprime)
        } else {
            val newFtp = v.ftp?.toDouble() ?: return
            onTestResult(newFtp, null, null)
            applyAthlete(newFtp, _state.value.weightKg)
        }
        _state.update { it.copy(testOutcome = outcome.copy(applied = true)) }
    }

    private fun screenKey(kind: ActivityKind): String = if (kind.isRun) RUN_SCREEN_KV_KEY else RIDE_SCREEN_KV_KEY

    private fun savedScreen(kind: ActivityKind): Int = kvStore.getString(screenKey(kind))?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private fun applyCourseEffect(effect: CourseEffect) {
        when (effect) {
            is CourseEffect.SlopeChanged -> setSlopeTarget(effect.slope)
            is CourseEffect.ProgressChanged -> _state.update { it.copy(courseProgress = effect.progress) }
            is CourseEffect.ControlModeChanged -> setControlMode(effect.mode)
            is CourseEffect.InitialAltitude -> virtualAltitudeM = effect.altitude
            is CourseEffect.PositionChanged -> coursePosition = effect.position
            is CourseEffect.Finished -> finishRoute()
            else -> Unit
        }
    }

    private fun finishRoute() {
        val result = partnerTracker.onFinished(watch.elapsed, clockMs()) ?: return
        PartnerStore.save(kvStore, result)
        val time = clockText(result.attempt.time)
        val previous = result.previous
        if (previous == null) {
            tell("kmp.ride.routeDone", mapOf("time" to time))
        } else {
            tell(if (result.best) "kmp.ride.routeDoneFaster" else "kmp.ride.routeDoneSlower", mapOf("time" to time, "diff" to clockText(abs(result.attempt.time - previous))))
        }
    }

    private fun clockText(sec: Double): String {
        val s = sec.roundToInt().coerceAtLeast(0)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    private var noticeJob: Job? = null

    /** A short message over the ride, gone after a moment. */
    private fun tell(key: String, params: Map<String, Any?>) {
        _state.update { it.copy(notice = RideNotice(key, params)) }
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(NOTICE_MS)
            _state.update { it.copy(notice = null) }
        }
    }

    /** Settings > Ride & Trainer: the virtual partner and the fuelling reminder. */
    fun applyRouteAndFuel(partnerMode: String, partnerSpeedKmh: Double, fuelReminderMin: Int) {
        partnerTracker.configure(PartnerMode.fromWire(partnerMode), partnerSpeedKmh)
        fuellingTracker.setReminderMinutes(fuelReminderMin)
    }

    /** The workouts and routes the workout picker offers: the whole library. */
    fun setAvailableWorkouts(workouts: List<Workout>) = _state.update { it.copy(availableWorkouts = workouts) }

    private fun stepNow(): WorkoutStep? =
        if (watch.isWorkoutStarted()) _state.value.workout?.intervals?.getOrNull(watch.intervalIndex)?.steps?.getOrNull(watch.stepIndex) else null

    /** Metres to go in this interval, when it goes by distance. */
    private fun intervalMetersLeft(): Double? {
        val now = watch.stepMetersLeft ?: return null
        val rest = _state.value.workout?.intervals?.getOrNull(watch.intervalIndex)?.steps.orEmpty().drop(watch.stepIndex + 1)
        return now + rest.sumOf { it.distance ?: 0.0 }
    }

    private fun syncStateFromWatch() {
        _state.update {
            it.copy(
                watchStatus = watch.watchStatus,
                workoutStatus = watch.workoutStatus,
                workoutRan = watch.workoutRan,
                elapsedSec = watch.elapsed.toInt(),
                lapTimeSec = watch.lapTime.toInt(),
                intervalTimeSec = watch.lapTime.toInt(),
                cadenceTarget = stepNow()?.cadence?.takeIf { c -> c > 0.0 },
                stepTimeSec = watch.stepTime.toInt(),
                intervalMetersLeft = intervalMetersLeft(),
                intervalIndex = watch.intervalIndex,
                stepIndex = watch.stepIndex,
            )
        }
    }

    private fun ControlMode.toBle(): BleControlMode = when (this) {
        ControlMode.ERG -> BleControlMode.ERG
        ControlMode.SIM -> BleControlMode.SIM
        ControlMode.RESISTANCE -> BleControlMode.RESISTANCE
    }

    private fun toFitWorkoutInput(workout: Workout): FitWorkoutInput = FitWorkoutInput(
        name = workout.meta.name.ifBlank { "Workout" },
        description = workout.meta.description,
        intervals = workout.intervals.map { iv ->
            FitWorkoutIntervalInput(
                duration = iv.duration,
                steps = iv.steps.map { step ->
                    FitWorkoutStepInput(
                        duration = step.duration ?: 0.0,
                        power = step.power,
                        powerStart = step.powerStart,
                        powerEnd = step.powerEnd,
                        cadence = step.cadence,
                        ramp = step.ramp,
                        name = step.name ?: step.text,
                        text = step.text,
                    )
                },
            )
        },
    )

    companion object {
        const val POWER_MATCH_KV_KEY: String = PowerMatchPrefs.KV_KEY
        /** Same key as the web app (`src/activity-kind.js`). */
        const val ACTIVITY_KIND_KV_KEY: String = "activityKind"
        private const val NOTICE_MS = 6_000L
        /** Seconds a stalled app makes up for; after a longer gap the clock goes on from now. */
        private const val MAX_CATCH_UP_MS = 30_000L
        private const val BEACON_FIX_MAX_AGE_MS = 10_000L
        const val RIDE_SCREEN_KV_KEY: String = "daft.ride.screen"
        const val RUN_SCREEN_KV_KEY: String = "daft.run.screen"
        const val INDICATOR_KV_PREFIX: String = "daft.ride.indicator."
        const val MAX_LIVE_CHART_POINTS: Int = 600

        fun buildWorkoutBlocks(workout: Workout?, ftp: Double = 250.0): List<WorkoutProfileBlock> {
            if (workout == null) return emptyList()
            val safeFtp = if (ftp.isFinite() && ftp > 0.0) ftp else 250.0
            val blocks = ArrayList<WorkoutProfileBlock>()
            for (iv in workout.intervals) {
                for (step in iv.steps) {
                    val dur = (step.duration ?: 0.0).toInt()
                    if (dur <= 0) continue
                    fun norm(raw: Double): Double = if (raw >= 10.0) min(2.5, raw / safeFtp) else raw
                    val startPct = norm(step.powerStart ?: step.power ?: 0.5)
                    val endPct = norm(step.powerEnd ?: step.power ?: startPct)
                    blocks.add(WorkoutProfileBlock(durationSeconds = dur, startPowerPct = startPct, endPowerPct = endPct))
                }
            }
            return blocks
        }
    }
}
