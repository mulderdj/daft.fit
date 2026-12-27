package fit.daft.domain.watch

import fit.daft.domain.math.jsRound
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutStep

data class FlattenedCue(val start: Double, val end: Double, val message: String)

sealed interface WatchEffect {
    data class SetWatchStatus(val status: TimerStatus) : WatchEffect
    data class SetWorkoutStatus(val status: TimerStatus) : WatchEffect
    data class SetControlMode(val mode: ControlMode) : WatchEffect
    data class SetPowerTarget(val watts: Double) : WatchEffect
    data class SetSlopeTarget(val slope: Double) : WatchEffect
    data class SetSpeedTarget(val mps: Double) : WatchEffect
    data class SetInclineTarget(val percent: Double) : WatchEffect
    data class SetCadenceTarget(val rpm: Double) : WatchEffect
    data class SetDistanceTarget(val meters: Double) : WatchEffect
    data class TextCueChanged(val message: String) : WatchEffect
    data class AutoStartCounterChanged(val count: Int) : WatchEffect
    data object BeepInterval : WatchEffect
    data object LapRecorded : WatchEffect
    data object WorkoutStarted : WatchEffect
    data object WorkoutDone : WatchEffect
    data object Stopped : WatchEffect
    data class Discarded(val wasRunning: Boolean) : WatchEffect
}

/**
 * Pure ride clock, lap controller, and workout stepper ported from `src/watch.js`.
 *
 * Returns typed [WatchEffect]s instead of touching global event buses or workers,
 * preserving exact workout/lap/auto-start/auto-pause transitions and `workoutRan`.
 */
class SessionWatch(
    private var ftp: Double = 250.0,
    private var activityKind: ActivityKind = ActivityKind.RIDE_INDOOR,
    private var thresholdPaceSecPerKm: Double? = null,
    autoPauseEnabled: Boolean = true,
    autoStartEnabled: Boolean = true,
) {
    companion object {
        const val AUTO_RESUME_WATTS: Double = 40.0
        const val DEFAULT_CUE_DURATION_S: Double = 10.0

        fun flattenTextCues(intervals: List<WorkoutInterval>): List<FlattenedCue> {
            val cues = ArrayList<FlattenedCue>()
            var timelineCursor = 0.0
            for (iv in intervals) {
                for (step in iv.steps) {
                    val dur = step.duration ?: continue
                    for (entry in step.messages) {
                        val start = timelineCursor + entry.offset
                        val len = entry.duration ?: DEFAULT_CUE_DURATION_S
                        cues.add(FlattenedCue(start = start, end = start + len, message = entry.message))
                    }
                    timelineCursor += dur
                }
            }
            return cues
        }

        fun resolveWorkoutSecond(
            intervals: List<WorkoutInterval>,
            intervalIndex: Int,
            stepIndex: Int,
            stepDuration: Double?,
            stepTimeRemaining: Double,
        ): Double {
            if (intervals.isEmpty()) return 0.0
            var cursor = 0.0
            for (i in 0 until intervalIndex.coerceAtMost(intervals.size)) {
                for (s in intervals[i].steps) {
                    s.duration?.let { cursor += it }
                }
            }
            val activeSteps = intervals.getOrNull(intervalIndex)?.steps.orEmpty()
            for (s in 0 until stepIndex.coerceAtMost(activeSteps.size)) {
                activeSteps[s].duration?.let { cursor += it }
            }
            if (stepDuration != null) {
                cursor += stepDuration - stepTimeRemaining
            }
            return cursor
        }

        fun activeCueAt(cues: List<FlattenedCue>, second: Double): String {
            var current = ""
            for (cue in cues) {
                if (second >= cue.start && second < cue.end) {
                    current = cue.message
                }
            }
            return current
        }

        private fun toAbsolutePower(target: Double, ftp: Double): Double =
            if (target < 10.0) jsRound(target * ftp).toDouble() else target
    }

    var elapsed: Double = 0.0
        private set
    var lapTime: Double = 0.0
        private set
    var stepTime: Double = 0.0
        private set
    var intervalIndex: Int = 0
        private set
    var stepIndex: Int = 0
        private set
    var intervalDuration: Double = 0.0
        private set
    var stepDuration: Double = 0.0
        private set
    /** Metres left in a run's step by distance; null in a step by time. */
    var stepMetersLeft: Double? = null
        private set
    var watchStatus: TimerStatus = TimerStatus.STOPPED
        private set
    var workoutStatus: TimerStatus = TimerStatus.STOPPED
        private set
    var workoutRan: Boolean = false
        private set
    var mode: ControlMode = ControlMode.ERG
        private set
    var autoPauseEnabled: Boolean = autoPauseEnabled
        private set
    var autoStartEnabled: Boolean = autoStartEnabled
        private set
    var autoStartCounter: Int = 3
        private set
    var textEvent: String = ""
        private set
    var intervalType: String = "duration"
        private set

    val pauser: AutoPause = AutoPause()

    private var workout: Workout? = null
    private var textCues: List<FlattenedCue> = emptyList()
    private var isTestWorkout: Boolean = false
    private var byAuto: Boolean = false

    fun isStarted(): Boolean = watchStatus == TimerStatus.STARTED
    fun isPaused(): Boolean = watchStatus == TimerStatus.PAUSED
    fun isStopped(): Boolean = watchStatus == TimerStatus.STOPPED
    fun isWorkoutStarted(): Boolean = workoutStatus == TimerStatus.STARTED
    fun isWorkoutDone(): Boolean = workoutStatus == TimerStatus.DONE

    fun configure(
        ftp: Double? = null,
        activityKind: ActivityKind? = null,
        thresholdPaceSecPerKm: Double? = this.thresholdPaceSecPerKm,
        autoPauseEnabled: Boolean? = null,
        autoStartEnabled: Boolean? = null,
        autoPauseMode: AutoPauseMode? = null,
        autoPauseKmh: Double? = null,
    ) {
        if (ftp != null && ftp > 0.0) this.ftp = ftp
        if (activityKind != null) this.activityKind = activityKind
        this.thresholdPaceSecPerKm = thresholdPaceSecPerKm
        if (autoPauseEnabled != null) this.autoPauseEnabled = autoPauseEnabled
        if (autoStartEnabled != null) this.autoStartEnabled = autoStartEnabled
        pauser.configure(autoPauseMode, autoPauseKmh)
    }

    fun loadWorkout(nextWorkout: Workout?): List<WatchEffect> {
        workout = nextWorkout
        val intervals = nextWorkout?.intervals.orEmpty()
        textCues = flattenTextCues(intervals)
        isTestWorkout = nextWorkout?.meta?.category?.lowercase()?.contains("test") == true
        return updateTextCue()
    }

    fun onSpeed(mps: Double) = pauser.onSpeed(mps)
    fun onCadence(rpm: Double) = pauser.onCadence(rpm)

    fun onPower1s(
        watts: Double,
        editingLayout: Boolean = false,
        simulated: Boolean = false,
    ): List<WatchEffect> {
        val effects = ArrayList<WatchEffect>()
        val action = pauser.tick(
            watts = watts,
            started = isStarted(),
            paused = isPaused(),
            enabled = autoPauseEnabled && !isTestWorkout,
        )
        when (action) {
            AutoPauseAction.Pause -> {
                byAuto = true
                effects.addAll(pause())
                byAuto = false
            }
            AutoPauseAction.Resume -> {
                byAuto = true
                effects.addAll(resume())
                byAuto = false
            }
            null -> Unit
        }

        if (autoStartEnabled && isStopped() && !editingLayout && !simulated) {
            if (autoStartCounter < 0) return effects
            if (autoStartCounter == 0) {
                autoStartCounter = -1
                effects.addAll(start())
                effects.addAll(startWorkout())
                effects.add(WatchEffect.AutoStartCounterChanged(-1))
                return effects
            }
            if (watts == 0.0) {
                autoStartCounter = 3
                effects.add(WatchEffect.AutoStartCounterChanged(3))
            } else if (watts > AUTO_RESUME_WATTS) {
                autoStartCounter -= 1
                effects.add(WatchEffect.AutoStartCounterChanged(autoStartCounter))
            }
        }
        return effects
    }

    fun start(): List<WatchEffect> {
        if (isStarted() && !isWorkoutStarted()) return pause()
        if (isStopped()) {
            pauser.reset()
            if (!isWorkoutStarted()) workoutRan = false
        }
        watchStatus = TimerStatus.STARTED
        return listOf(WatchEffect.SetWatchStatus(TimerStatus.STARTED))
    }

    fun startWorkout(): List<WatchEffect> {
        val effects = ArrayList<WatchEffect>()
        autoStartCounter = -1
        effects.add(WatchEffect.AutoStartCounterChanged(-1))

        if (isWorkoutStarted() || (isWorkoutDone() && intervalIndex > 0)) {
            return effects
        }

        val intervals = workout?.intervals.orEmpty()
        if (intervals.isNotEmpty()) {
            val firstDur = intervals[0].duration ?: 0.0
            val firstStepDur = intervals[0].steps.firstOrNull()?.duration ?: 0.0
            intervalIndex = 0
            stepIndex = 0
            intervalDuration = firstDur
            stepDuration = firstStepDur
            lapTime = firstDur
            stepTime = firstStepDur
            stepMetersLeft = metersOf(intervals[0].steps.firstOrNull())
            workoutStatus = TimerStatus.STARTED
            workoutRan = true
            effects.add(WatchEffect.WorkoutStarted)
            effects.add(WatchEffect.SetWorkoutStatus(TimerStatus.STARTED))
            effects.addAll(applyStepTargets(intervals[0].steps.firstOrNull()))
        }

        intervalType = if (workout?.points != null) "distance" else "duration"
        if (!isStarted()) effects.addAll(start())
        effects.addAll(updateTextCue())
        return effects
    }

    fun pause(): List<WatchEffect> {
        if (!byAuto) pauser.manual()
        watchStatus = TimerStatus.PAUSED
        return listOf(WatchEffect.SetWatchStatus(TimerStatus.PAUSED))
    }

    fun resume(): List<WatchEffect> {
        val effects = ArrayList<WatchEffect>()
        if (!isStarted()) {
            watchStatus = TimerStatus.STARTED
            effects.add(WatchEffect.SetWatchStatus(TimerStatus.STARTED))
        }
        if (!byAuto) pauser.manual()
        return effects
    }

    fun stop(): List<WatchEffect> {
        if (!isStarted() && !isPaused()) return emptyList()
        val effects = ArrayList<WatchEffect>()
        if (isWorkoutStarted()) {
            workoutStatus = TimerStatus.STOPPED
            effects.add(WatchEffect.SetWorkoutStatus(TimerStatus.STOPPED))
        }
        effects.add(WatchEffect.LapRecorded)
        watchStatus = TimerStatus.STOPPED
        effects.add(WatchEffect.SetWatchStatus(TimerStatus.STOPPED))
        effects.add(WatchEffect.Stopped)
        intervalIndex = 0
        stepIndex = 0
        elapsed = 0.0
        lapTime = 0.0
        stepTime = 0.0
        stepMetersLeft = null
        effects.addAll(updateTextCue())
        return effects
    }

    fun discard(): List<WatchEffect> {
        val wasRunning = isStarted() || isPaused()
        if (wasRunning) {
            if (isWorkoutStarted()) workoutStatus = TimerStatus.STOPPED
            watchStatus = TimerStatus.STOPPED
            intervalIndex = 0
            stepIndex = 0
            elapsed = 0.0
            lapTime = 0.0
            stepTime = 0.0
            stepMetersLeft = null
            workoutRan = false
        }
        return listOf(WatchEffect.Discarded(wasRunning))
    }

    /**
     * One second. [movedM] is what the runner covered in it: a step by distance counts down in metres.
     * Null when nothing measures speed; such a step then runs on its estimated time.
     */
    fun tick(movedM: Double? = null): List<WatchEffect> {
        val effects = ArrayList<WatchEffect>()
        elapsed += 1.0
        val before = lapTime
        val meters = stepMetersLeft
        if (isWorkoutStarted() && stepTime != 0.0) {
            val total = metersOf(workout?.intervals?.getOrNull(intervalIndex)?.steps?.getOrNull(stepIndex))
            if (meters != null && total != null && stepDuration > 0.0) {
                val left = (meters - (movedM ?: (total / stepDuration))).coerceAtLeast(0.0).let { if (it < 0.01) 0.0 else it }
                val time = left / total * stepDuration
                lapTime -= stepTime - time
                stepTime = time
                stepMetersLeft = left
            } else {
                lapTime -= 1.0
                stepTime -= 1.0
            }
        } else {
            lapTime += 1.0
        }
        if (isWorkoutStarted() && before > 4.0 && lapTime <= 4.0 && stepTime > 0.0) {
            effects.add(WatchEffect.BeepInterval)
        }
        if (isWorkoutStarted() && stepTime <= 0.0 && intervalType == "duration") {
            effects.addAll(step())
        }
        effects.addAll(updateTextCue())
        return effects
    }

    fun lap(): List<WatchEffect> {
        val intervals = workout?.intervals.orEmpty()
        if (isWorkoutStarted()) {
            val nextIdx = intervalIndex + 1
            return if (nextIdx < intervals.size) {
                val effects = ArrayList<WatchEffect>()
                effects.addAll(advanceInterval(intervals, nextIdx))
                effects.addAll(advanceStep(intervals, nextIdx, 0))
                effects.addAll(updateTextCue())
                effects
            } else {
                finishWorkout()
            }
        }
        lapTime = 0.0
        return listOf(WatchEffect.LapRecorded)
    }

    fun step(): List<WatchEffect> {
        val intervals = workout?.intervals.orEmpty()
        val currentSteps = intervals.getOrNull(intervalIndex)?.steps.orEmpty()
        return when {
            stepIndex + 1 < currentSteps.size -> advanceStep(intervals, intervalIndex, stepIndex + 1)
            intervalIndex + 1 < intervals.size -> {
                val nextIdx = intervalIndex + 1
                val effects = ArrayList<WatchEffect>()
                effects.addAll(advanceInterval(intervals, nextIdx))
                effects.addAll(advanceStep(intervals, nextIdx, 0))
                effects
            }
            else -> finishWorkout()
        }
    }

    fun back(): List<WatchEffect> {
        val intervals = workout?.intervals.orEmpty()
        if (isWorkoutStarted()) {
            if (intervalIndex > 0) {
                val prevIdx = intervalIndex - 1
                val effects = ArrayList<WatchEffect>()
                effects.addAll(advanceInterval(intervals, prevIdx))
                effects.addAll(advanceStep(intervals, prevIdx, 0))
                effects.addAll(updateTextCue())
                return effects
            }
            return emptyList()
        }
        lapTime = 0.0
        return listOf(WatchEffect.LapRecorded)
    }

    private fun metersOf(step: WorkoutStep?): Double? = step?.distance?.takeIf { activityKind.isRun && it > 0.0 }

    private fun finishWorkout(): List<WatchEffect> {
        workoutStatus = TimerStatus.DONE
        mode = ControlMode.SIM
        stepMetersLeft = null
        val run = if (activityKind.isRun) listOf(WatchEffect.SetInclineTarget(0.0), WatchEffect.SetSpeedTarget(0.0)) else emptyList()
        return run + listOf(
            WatchEffect.WorkoutDone,
            WatchEffect.SetWorkoutStatus(TimerStatus.DONE),
            WatchEffect.LapRecorded,
            WatchEffect.SetSlopeTarget(0.0),
            WatchEffect.SetControlMode(ControlMode.SIM),
        )
    }

    private fun advanceInterval(intervals: List<WorkoutInterval>, nextIdx: Int): List<WatchEffect> {
        val dur = intervals.getOrNull(nextIdx)?.duration ?: return emptyList()
        intervalDuration = dur
        lapTime = dur
        intervalIndex = nextIdx
        return listOf(WatchEffect.LapRecorded)
    }

    private fun advanceStep(intervals: List<WorkoutInterval>, ivIdx: Int, nextStepIdx: Int): List<WatchEffect> {
        val step = intervals.getOrNull(ivIdx)?.steps?.getOrNull(nextStepIdx) ?: return emptyList()
        val dur = step.duration ?: return emptyList()
        intervalType = "duration"
        stepDuration = dur
        stepTime = dur
        stepIndex = nextStepIdx
        stepMetersLeft = metersOf(step)
        return applyStepTargets(step)
    }

    private fun applyStepTargets(step: WorkoutStep?): List<WatchEffect> {
        if (step == null) return emptyList()
        val effects = ArrayList<WatchEffect>()
        if (activityKind.isRun) {
            step.distance?.let { effects.add(WatchEffect.SetDistanceTarget(it)) }
            val run = ActivityKind.runStepTargets(step, thresholdPaceSecPerKm)
            effects.add(WatchEffect.SetCadenceTarget(run.cadence))
            effects.add(WatchEffect.SetInclineTarget(run.incline))
            effects.add(WatchEffect.SetSpeedTarget(run.speed))
            effects.add(WatchEffect.SetPowerTarget(run.power))
            return effects
        }

        step.slope?.let { slope ->
            effects.add(WatchEffect.SetSlopeTarget(slope))
            if (mode != ControlMode.SIM) {
                mode = ControlMode.SIM
                effects.add(WatchEffect.SetControlMode(ControlMode.SIM))
            }
        }
        step.distance?.let { effects.add(WatchEffect.SetDistanceTarget(it)) }
        effects.add(WatchEffect.SetCadenceTarget(step.cadence ?: 0.0))

        val p = step.power
        if (p != null) {
            effects.add(WatchEffect.SetPowerTarget(toAbsolutePower(p, ftp)))
            if (step.slope == null && mode != ControlMode.ERG) {
                mode = ControlMode.ERG
                effects.add(WatchEffect.SetControlMode(ControlMode.ERG))
            }
        } else {
            effects.add(WatchEffect.SetPowerTarget(0.0))
        }
        return effects
    }

    private fun updateTextCue(): List<WatchEffect> {
        val intervals = workout?.intervals.orEmpty()
        val message = if (isWorkoutStarted() && intervals.isNotEmpty()) {
            val second = resolveWorkoutSecond(intervals, intervalIndex, stepIndex, stepDuration, stepTime)
            activeCueAt(textCues, second)
        } else {
            ""
        }
        if (message == textEvent) return emptyList()
        textEvent = message
        return listOf(WatchEffect.TextCueChanged(message))
    }
}
