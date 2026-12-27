package fit.daft.app.shared

import kotlin.math.roundToInt
import fit.daft.ui.charts.ChartMath
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import fit.daft.feature.ride.RideUiState
import kotlinx.datetime.LocalDate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import fit.daft.domain.model.ActivityKind
import fit.daft.domain.model.TimerStatus
import fit.daft.domain.model.Workout
import fit.daft.feature.ride.RideController
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.training.TrainingConverters
import fit.daft.feature.training.feed.FeedController
import fit.daft.feature.training.plan.PlanController
import fit.daft.training.history.KeyValueStore
import fit.daft.training.history.Plan
import fit.daft.training.history.Readiness
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.SimpleWorkout
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The note above the Ride screens. */
sealed interface RideDayNote {
    /** Before a hard planned workout on a take-care or rest morning. */
    data class Hard(val entry: PlanEntry, val verdict: Readiness.ReadinessVerdict, val nextFree: String?) : RideDayNote
    /** After a change, with Undo for 10 s: the new workout's [name], or the [day] it moved to. */
    data class Changed(val name: String? = null, val day: String? = null) : RideDayNote
}

/**
 * Today's planned workout on the Ride tab (`src/training/today.js`): selected by itself, never over
 * one the rider picked by hand today or during a ride. And the readiness note
 * (`src/views/readiness-note.js`) before a hard one.
 */
class RideDay(
    private val scope: CoroutineScope,
    private val kv: KeyValueStore,
    private val ride: RideController,
    private val feed: FeedController,
    private val plan: PlanController,
    private val today: () -> String,
    private val ftp: () -> Double,
) {
    private val _note = MutableStateFlow<RideDayNote?>(null)
    val note: StateFlow<RideDayNote?> = _note.asStateFlow()

    private var autoSelected: String? = null
    private var undo: (suspend () -> Unit)? = null
    private var undoTimer: Job? = null

    fun start() {
        scope.launch {
            combine(feed.state.map { it.readiness to it.todayPlanned }, ride.state.map { it.watchStatus to it.workout?.id }) { a, b -> a to b }
                .distinctUntilChanged()
                .collect { refresh() }
        }
    }

    /** The rider chose a workout (or none): today's planned one no longer takes its place. */
    fun pickedByHand() = kv.putString(HAND_PICKED_KEY, today())

    private suspend fun refresh() {
        val state = ride.state.value
        if (state.watchStatus == TimerStatus.STARTED || state.watchStatus == TimerStatus.PAUSED) {
            // Riding: no note, and no Undo that would swap the workout.
            undoTimer?.cancel()
            undo = null
            _note.value = null
            return
        }
        val day = today()
        val entries = plan.planEntries()
        if (autoSelected != day) {
            Plan.autoSelectWorkout(entries, day, state.watchStatus.name.lowercase(), kv.getString(HAND_PICKED_KEY))?.let {
                autoSelected = day
                ride.handleIntent(RideIntent.SelectWorkout(TrainingConverters.fromSimpleWorkout(it)))
            }
        }
        if (undo != null) return
        val verdict = feed.state.value.readiness
        val entry = entries.firstOrNull { !it.deleted && it.day == day && it.rideId.isNullOrEmpty() && it.workout != null }
        val hard = entry != null && verdict != null && verdict.state != "ready" && kv.getString(NOT_NOW_KEY) != day &&
            sameWorkout(ride.state.value.workout, entry.workout) && Readiness.isHard(entry.workout, ftp())
        _note.value = if (hard) RideDayNote.Hard(entry, verdict, Readiness.nextFreeDay(entries, day)) else null
    }

    private fun sameWorkout(a: Workout?, b: SimpleWorkout?): Boolean =
        a != null && b != null && (if (a.id != null || b.id != null) a.id == b.id else a.meta.name == b.meta.name)

    fun notNow() {
        kv.putString(NOT_NOW_KEY, today())
        _note.value = null
    }

    fun rideEasier() = replace { Readiness.easier(it, ftp()) }

    fun recoverySpin() = replace { if (ActivityKind.isRunSport(it.meta.sport)) Readiness.recoveryRun() else Readiness.recoverySpin() }

    private fun replace(change: (SimpleWorkout) -> SimpleWorkout) {
        val entry = (_note.value as? RideDayNote.Hard)?.entry ?: return
        val original = entry.workout ?: return
        val next = change(original)
        scope.launch {
            offerUndo(RideDayNote.Changed(name = next.meta.name)) {
                plan.replaceWorkout(entry.id, original)
                ride.handleIntent(RideIntent.SelectWorkout(TrainingConverters.fromSimpleWorkout(original)))
            }
            plan.replaceWorkout(entry.id, next)
            ride.handleIntent(RideIntent.SelectWorkout(TrainingConverters.fromSimpleWorkout(next)))
            feed.refresh()
        }
    }

    fun moveToNextFree() {
        val hard = _note.value as? RideDayNote.Hard ?: return
        val to = hard.nextFree ?: return
        val from = hard.entry.day
        scope.launch {
            offerUndo(RideDayNote.Changed(day = to)) { plan.rescheduleEntry(hard.entry.id, from) }
            plan.rescheduleEntry(hard.entry.id, to)
            feed.refresh()
        }
    }

    private fun offerUndo(note: RideDayNote.Changed, action: suspend () -> Unit) {
        undo = action
        _note.value = note
        undoTimer?.cancel()
        undoTimer = scope.launch {
            delay(UNDO_MS)
            undo = null
            refresh()
        }
    }

    fun undo() {
        val action = undo ?: return
        undoTimer?.cancel()
        scope.launch {
            action()
            undo = null
            feed.refresh()
            refresh()
        }
    }

    companion object {
        const val HAND_PICKED_KEY: String = "daft.training.handPicked"
        const val NOT_NOW_KEY: String = "daft.readiness.notNow"
        private const val UNDO_MS = 10_000L
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadinessNote(day: RideDay) {
    val note by day.note.collectAsState()
    val colors = DaftThemeTokens.colors
    when (val n = note) {
        null -> Unit
        is RideDayNote.Hard -> {
            val rest = n.verdict.state == "rest"
            val reason = n.verdict.reasons.firstOrNull()?.let { daftString(it.key, it.params) }.orEmpty()
            val name = n.entry.workout?.meta?.name ?: daftString("ride.thisWorkout")
            DaftCard(accentStripeColor = if (rest) colors.danger else colors.warn) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s1)) {
                    Text(
                        "${daftString(if (rest) "training.rest" else "training.takeCare")}. ${daftString("ride.isHard", mapOf("reason" to reason, "name" to name))}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.ink,
                    )
                    FlowRow {
                        if (rest) NoteButton(daftString(if (ActivityKind.isRunSport(n.entry.workout?.meta?.sport)) "kmp.run.recovery" else "ride.recoverySpin"), day::recoverySpin) else NoteButton(daftString("ride.easier"), day::rideEasier)
                        n.nextFree?.let { NoteButton(daftString("ride.moveTo", mapOf("day" to dayLabel(it))), day::moveToNextFree) }
                        NoteButton(daftString("ride.notNow"), day::notNow)
                    }
                }
            }
        }
        is RideDayNote.Changed -> DaftCard(accentStripeColor = colors.good) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    n.day?.let { daftString("ride.movedTo", mapOf("day" to dayLabel(it))) } ?: daftString("ride.changedTo", mapOf("name" to n.name)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.ink,
                )
                NoteButton(daftString("ride.undo"), day::undo)
            }
        }
    }
}

@Composable
private fun NoteButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(label, color = DaftThemeTokens.colors.accent) }
}

@Composable
private fun dayLabel(day: String): String {
    val names = (1..7).map { daftString("kmp.wd.$it") }
    val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return day
    return "${names[date.dayOfWeek.ordinal]} ${date.dayOfMonth}/${date.monthNumber}"
}

/** The ride at a glance on every other page, with the way back (Capacitor app bar, `renderLive`). */
@Composable
internal fun RideLiveBar(state: RideUiState, onOpenRide: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val figures = buildList {
        add("${(state.power ?: 0.0).roundToInt()} W")
        state.heartRate?.takeIf { it > 0.0 }?.let { add("${it.roundToInt()} bpm") }
        add(ChartMath.formatClock(state.elapsedSec))
    }.joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = DaftThemeTokens.spacing.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(figures, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.ink)
        TextButton(onClick = onOpenRide) { Text(daftString("nav.rideView"), color = colors.accent) }
    }
}
