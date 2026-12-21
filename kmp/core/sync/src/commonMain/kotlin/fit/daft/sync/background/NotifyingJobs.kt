package fit.daft.sync.background

import fit.daft.training.history.Plan
import fit.daft.training.history.Season
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

/** A medal the grading just earned. */
data class EarnedMedal(val coordinate: String, val medal: String)

/** One grading of the rider's challenges: new medals and each challenge's best value. */
data class ChallengeGrading(
    val newlyEarned: List<EarnedMedal> = emptyList(),
    val progress: Map<String, Double?> = emptyMap(),
)

/** What the `challenges` job needs to know of a challenge the rider holds. */
data class ChallengeInfo(
    val coordinate: String,
    val title: String,
    /** Per-ride challenges (segment, best effort) keep a personal best; totals and quests don't. */
    val hasBests: Boolean = false,
    /** Times: lower is better. */
    val lowerIsBetter: Boolean = false,
    /** Last day (`YYYY-MM-DD`) of a dated window, or null. */
    val endsOn: String? = null,
)

/** The rider's data the four jobs read and write (RiderScope wires it to Room and the challenges). */
interface NotifyingJobsData {
    suspend fun summaries(): List<RideSummary>
    suspend fun planEntries(): List<PlanEntry>
    suspend fun linkRide(entry: PlanEntry, rideId: String)
    fun challenges(): List<ChallengeInfo>
    suspend fun gradeChallenges(): ChallengeGrading
    fun ftp(): Double
}

/**
 * The `plan`, `challenges`, `reminder` and `notify` background jobs, ported from
 * `src/background/run.js` and `src/notify/sources.js`.
 *
 *   plan        recent rides not linked yet, linked to the planned workout of their day
 *   challenges  graded when rides arrived (sync) or changed; new medals, new bests, endings
 *   reminder    today's planned workout, once a day, past the rider's reminder time
 *   notify      the sync summary (rides, planned workouts done, backup) and what the jobs queued
 *
 * Every notice goes through [Notifier]: switches, the seen ledger and in-app targets only.
 * Each job throws only for its own failure; [BackgroundJobRunner] keeps the next jobs running.
 */
class NotifyingJobs(
    private val data: NotifyingJobsData,
    private val store: NotifyStore,
    private val notifier: Notifier,
    private val nowMs: () -> Long,
    private val timeZone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    private val queued = ArrayList<Notice>()
    private val matched = ArrayList<String>()

    val plan: suspend BgJobContext.() -> Unit = {
        val summaries = data.summaries()
        val entries = data.planEntries()
        val considered = store.bgState().strings("planConsidered")
        val (links, looked) = planLinks(summaries, entries, sinceDay = dayOf(nowMs() - PLAN_DAYS * DAY_MS), considered = considered)
        for ((entry, rideId) in links) {
            data.linkRide(entry, rideId)
            matched += entry.workout?.meta?.name ?: ""
        }
        store.setBgState(
            mapOf("planConsidered" to JsonArray((considered + looked).takeLast(CONSIDERED_MAX).map { JsonPrimitive(it) })),
        )
        report("linked", links.size)
    }

    val challenges: suspend BgJobContext.() -> Unit = {
        val held = data.challenges()
        // Ending within a day: told once per challenge and end day, on every run.
        for (c in endingSoon(held, nowMs(), timeZone())) {
            queued += Notice(
                kind = NotifyKind.CHALLENGE,
                id = "ending:${c.coordinate}:${c.endsOn}",
                title = NoticeText("notify.challenge.ending", mapOf("name" to c.title)),
                body = NoticeText("notify.challenge.endingBody"),
                open = "challenges",
                tag = "ending-${c.coordinate}",
            )
        }
        val mark = ridesMark(data.summaries())
        val arrived = (resultOf("sync")["rides"]?.toIntOrNull() ?: 0) > 0
        if (held.isEmpty() || (!arrived && store.bgState().string("challengesMark") == mark)) {
            report("graded", false)
        } else {
            val res = data.gradeChallenges()
            val byCoord = held.associateBy { it.coordinate }
            for (e in res.newlyEarned) {
                queued += Notice(
                    kind = NotifyKind.CHALLENGE,
                    id = "medal:${e.coordinate}:${e.medal}",
                    title = NoticeText("notify.challenge.medal", mapOf("medal" to NoticeText("ch.tier.${e.medal}"))),
                    body = NoticeText.text(byCoord[e.coordinate]?.title.orEmpty()),
                    open = "challenges",
                    tag = "medal-${e.coordinate}",
                )
            }
            val (bests, improved) = newBests(res.progress, store.state().numbers("challengeBests"), byCoord::get)
            store.setState(mapOf("challengeBests" to JsonObject(bests.mapValues { JsonPrimitive(it.value) })))
            for (b in improved) {
                queued += Notice(
                    kind = NotifyKind.CHALLENGE,
                    id = "pb:${b.coordinate}:${b.value}",
                    title = NoticeText("notify.challenge.best"),
                    body = NoticeText.text(byCoord[b.coordinate]?.title.orEmpty()),
                    open = "challenges",
                    tag = "pb-${b.coordinate}",
                )
            }
            store.setBgState(mapOf("challengesMark" to JsonPrimitive(mark)))
            report("graded", true)
            report("medals", res.newlyEarned.size)
        }
    }

    val reminder: suspend BgJobContext.() -> Unit = {
        val settings = store.settings()
        val now = Instant.fromEpochMilliseconds(nowMs()).toLocalDateTime(timeZone())
        val day = now.date.toString()
        val due = reminderDue(now.hour * 60 + now.minute, settings.reminderAt, store.state().string("reminderDay"), day)
        if (due) {
            store.setState(mapOf("reminderDay" to JsonPrimitive(day)))
            reminderFor(data.planEntries(), day, data.ftp())?.let { r ->
                notifier.notify(Notice(NotifyKind.WORKOUT, r.title, r.body, open = "plan", tag = "workout", id = r.id))
            }
        }
        report("due", due)
    }

    val notify: suspend BgJobContext.() -> Unit = {
        val rides = resultOf("sync")["rides"]?.toIntOrNull() ?: 0
        val backup = resultOf("backup")["written"] == "true"
        val notices = buildList {
            syncSummary(rides, matched.toList(), backup)?.let { add(it) }
            addAll(queued)
        }
        queued.clear()
        matched.clear()
        var told = 0
        for (n in notices) {
            // One notice failing (a bad title, a sink error) never stops the next.
            if (runCatching { notifier.notify(n) }.getOrNull() == Notifier.Outcome.SYSTEM) told++
        }
        report("told", told)
    }

    /** The four jobs by name, for [BackgroundJobRunner]. */
    fun asMap(): Map<String, suspend BgJobContext.() -> Unit> =
        mapOf("plan" to plan, "challenges" to challenges, "reminder" to reminder, "notify" to notify)

    private fun dayOf(ms: Long): String = Instant.fromEpochMilliseconds(ms).toLocalDateTime(timeZone()).date.toString()

    data class Reminder(val id: String, val title: NoticeText, val body: NoticeText)
    data class Improved(val coordinate: String, val value: Double, val before: Double)

    companion object {
        const val PLAN_DAYS: Int = 3
        const val CONSIDERED_MAX: Int = 300
        const val DAY_MS: Long = 86_400_000L

        /** Rides of the last days not linked and never looked at, each to an open entry of its day. */
        fun planLinks(
            summaries: List<RideSummary>,
            entries: List<PlanEntry>,
            sinceDay: String,
            considered: List<String>,
        ): Pair<List<Pair<PlanEntry, String>>, List<String>> {
            val seen = considered.toSet()
            val linked = entries.mapNotNull { it.rideId?.takeIf(String::isNotEmpty) }.toSet()
            var open = entries
            val links = ArrayList<Pair<PlanEntry, String>>()
            val looked = ArrayList<String>()
            for (s in summaries) {
                val id = s.id
                if (id.isEmpty() || s.day.isEmpty() || s.day < sinceDay || s.hidden || id in seen || id in linked) continue
                looked += id
                val entry = Plan.matchRide(s, open) ?: continue
                links += entry to id
                open = open.map { if (it.id == entry.id) it.copy(rideId = id) else it }
            }
            return links to looked
        }

        /** Changes when a ride arrives or goes. */
        fun ridesMark(summaries: List<RideSummary>): String {
            val ids = summaries.map { it.id }.filter(String::isNotEmpty).sorted()
            return "${ids.size}:${ids.lastOrNull().orEmpty()}"
        }

        /** New personal bests beside the kept ones; a challenge seen the first time only sets its best. */
        fun newBests(
            progress: Map<String, Double?>,
            bests: Map<String, Double>,
            challengeOf: (String) -> ChallengeInfo?,
        ): Pair<Map<String, Double>, List<Improved>> {
            val next = bests.toMutableMap()
            val improved = ArrayList<Improved>()
            for ((coordinate, v) in progress) {
                val c = challengeOf(coordinate)
                if (c == null || !c.hasBests || v == null || !v.isFinite()) continue
                val before = next[coordinate]
                if (before == null) {
                    next[coordinate] = v
                    continue
                }
                if (if (c.lowerIsBetter) v < before else v > before) {
                    improved += Improved(coordinate, v, before)
                    next[coordinate] = v
                }
            }
            return next to improved
        }

        /** Held challenges whose dated window ends within a day. */
        fun endingSoon(held: List<ChallengeInfo>, nowMs: Long, tz: TimeZone): List<ChallengeInfo> = held.filter { c ->
            val to = c.endsOn ?: return@filter false
            val endsAt = runCatching { LocalDate.parse(to).atTime(23, 59, 59).toInstant(tz).toEpochMilliseconds() }.getOrNull()
                ?: return@filter false
            endsAt > nowMs && endsAt - nowMs <= DAY_MS
        }

        /** Past the reminder time and not given today. */
        fun reminderDue(minuteOfDay: Int, at: String, lastDay: String?, day: String): Boolean {
            if (lastDay == day) return false
            val (h, m) = (NotifyStore.validTime(at) ?: NotifySettings.DEFAULT_REMINDER).split(":").map { it.toInt() }
            return minuteOfDay >= h * 60 + m
        }

        /** The reminder for a day's planned workout, or null (nothing planned, or done). */
        fun reminderFor(entries: List<PlanEntry>, day: String, ftp: Double = 250.0): Reminder? {
            val e = entries.firstOrNull {
                !it.deleted && !Season.isGoalEvent(it) && it.day == day && it.rideId.isNullOrEmpty() && it.workout != null
            } ?: return null
            val name = e.workout?.meta?.name?.takeIf(String::isNotBlank)
            val secs = Plan.workoutSteps(e.workout).sumOf { it.duration }
            val tss = (Plan.plannedTss(e.workout, ftp) ?: 0.0).roundToInt()
            val parts = buildList<Any> {
                if (secs > 0) add(durationText(secs))
                if (tss > 0) add("$tss TSS")
            }
            return Reminder(
                id = "$day:${e.id}",
                title = NoticeText(
                    "notify.workout.title",
                    mapOf("name" to (name?.let(NoticeText::text) ?: NoticeText("notify.workout.unnamed"))),
                ),
                body = joined(parts),
            )
        }

        private fun durationText(secs: Double): NoticeText {
            val m = (secs / 60.0).roundToInt()
            return if (m >= 60) {
                NoticeText("notify.workout.hours", mapOf("h" to m / 60, "m" to (m % 60).toString().padStart(2, '0')))
            } else {
                NoticeText("notify.workout.minutes", mapOf("m" to m))
            }
        }

        /** Parts joined with ` · ` (each part a text key or a plain value). */
        private fun joined(parts: List<Any>): NoticeText = when (parts.size) {
            0 -> NoticeText.text("")
            1 -> (parts[0] as? NoticeText) ?: NoticeText.text(parts[0].toString())
            else -> NoticeText(JOIN_KEY, parts.withIndex().associate { (i, v) -> "p$i" to v })
        }

        /** Rendered by [Notifier] as the parts joined; not a translated key. */
        const val JOIN_KEY: String = "\u0000join"

        /** One summary of what a run brought, or null when nothing happened. */
        fun syncSummary(rides: Int, matched: List<String>, backup: Boolean): Notice? {
            val parts = ArrayList<Any>()
            if (rides > 0) parts += NoticeText("notify.sync.rides", mapOf("count" to rides))
            if (matched.size == 1) parts += NoticeText("notify.sync.matched", mapOf("name" to matched[0]))
            if (matched.size > 1) parts += NoticeText("notify.sync.matchedMany", mapOf("count" to matched.size))
            if (backup) parts += NoticeText("notify.sync.backup")
            if (parts.isEmpty()) return null
            val open = if (rides > 0) "feed" else if (matched.isNotEmpty()) "plan" else "settings/account"
            return Notice(NotifyKind.SYNC, NoticeText("notify.sync.title"), joined(parts), open = open, tag = "sync")
        }
    }
}
