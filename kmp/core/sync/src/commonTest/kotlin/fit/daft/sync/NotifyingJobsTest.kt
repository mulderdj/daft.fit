package fit.daft.sync

import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.background.BackgroundJobRunner
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.background.BgJobContext
import fit.daft.sync.background.BgRunResult
import fit.daft.sync.background.BgSettings
import fit.daft.sync.background.ChallengeGrading
import fit.daft.sync.background.ChallengeInfo
import fit.daft.sync.background.EarnedMedal
import fit.daft.sync.background.NotificationSink
import fit.daft.sync.background.Notice
import fit.daft.sync.background.NoticeText
import fit.daft.sync.background.Notifier
import fit.daft.sync.background.NotifyKind
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.NotifySettings
import fit.daft.sync.background.NotifyStore
import fit.daft.sync.background.NotifyingJobs
import fit.daft.sync.background.NotifyingJobsData
import fit.daft.sync.background.SystemNotification
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkoutMeta
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotifyingJobsTest {
    private val tz = TimeZone.UTC
    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime(2026, 12, day, hour, minute).toInstant(tz).toEpochMilliseconds()

    private class RecordingSink(var failWith: Throwable? = null) : NotificationSink {
        val shown = ArrayList<SystemNotification>()
        override fun permission() = NotifyPermission.GRANTED
        override suspend fun show(notification: SystemNotification): Boolean {
            failWith?.let { throw it }
            shown += notification
            return true
        }
    }

    private class FakeData : NotifyingJobsData {
        val rides = ArrayList<RideSummary>()
        val plan = ArrayList<PlanEntry>()
        var held = listOf<ChallengeInfo>()
        var grading = ChallengeGrading()
        var gradings = 0
        var gradeFails = false
        override suspend fun summaries() = rides.toList()
        override suspend fun planEntries() = plan.toList()
        override suspend fun linkRide(entry: PlanEntry, rideId: String) {
            plan.replaceAll { if (it.id == entry.id) it.copy(rideId = rideId) else it }
        }
        override fun challenges() = held
        override suspend fun gradeChallenges(): ChallengeGrading {
            gradings++
            if (gradeFails) error("relay down")
            return grading
        }
        override fun ftp() = 250.0
    }

    private val workout = SimpleWorkout(
        id = "w1",
        meta = SimpleWorkoutMeta(name = "Sweet spot"),
        intervals = listOf(SimpleWorkoutInterval(duration = 3600.0, power = 0.88)),
    )

    private inner class Rig(
        var now: Long = at(21, 12),
        extraJobs: Map<String, suspend BgJobContext.() -> Unit> = emptyMap(),
    ) {
        val kv = InMemoryVaultKeyValue()
        val data = FakeData()
        val sink = RecordingSink()
        val store = NotifyStore(kv)
        val notifier = Notifier(store, sink) { key, params ->
            key + params.entries.sortedBy { it.key }.joinToString("") { "|${it.key}=${it.value}" }
        }
        val jobs = NotifyingJobs(data, store, notifier, nowMs = { now }, timeZone = { tz })
        val settings = BackgroundSettingsStore(kv)
        val runner = BackgroundJobRunner(kv, settings, jobs.asMap() + extraJobs, clockMs = { now })

        suspend fun run(reason: String): BgRunResult = runner.run(reason)
    }

    private fun BgRunResult.job(name: String) = jobs.first { it.name == name }

    @Test
    fun planLinksARecentRideToItsDayOnceAndTellsItInTheSyncSummary() = runTest {
        val rig = Rig()
        rig.data.plan += PlanEntry(id = "e1", day = "2026-12-21", workout = workout)
        rig.data.rides += RideSummary(id = "r1", day = "2026-12-21", duration = 3500.0)
        rig.data.rides += RideSummary(id = "old", day = "2026-12-01", duration = 3500.0)

        val first = rig.run("android")
        assertEquals("1", first.job("plan").detail["linked"])
        assertEquals("r1", rig.data.plan.single().rideId)
        val sync = rig.sink.shown.single { it.kind == NotifyKind.SYNC }
        assertTrue(sync.body.contains("notify.sync.matched|name=Sweet spot"), sync.body)
        assertEquals("plan", sync.open)

        // Looked at once: unlinking it by hand never makes the job link it again.
        rig.data.plan.replaceAll { it.copy(rideId = null) }
        assertEquals("0", rig.run("android").job("plan").detail["linked"])
    }

    @Test
    fun challengesGradeOnlyWhenRidesArriveAndTellMedalsBestsAndEndingsOnce() = runTest {
        var synced = 0
        val rig = Rig(now = at(22, 8), extraJobs = mapOf("sync" to { report("rides", synced) }))
        rig.data.held = listOf(
            ChallengeInfo("c:seg", "Col climb", hasBests = true, lowerIsBetter = true),
            ChallengeInfo("c:end", "December km", endsOn = "2026-12-22"),
        )
        rig.data.rides += RideSummary(id = "r1", day = "2026-12-21")
        rig.data.grading = ChallengeGrading(progress = mapOf("c:seg" to 600.0))

        rig.run("android")
        assertEquals(1, rig.data.gradings, "first look at these rides grades")
        // First best only sets the mark; the ending challenge is told once.
        assertEquals(listOf("notify.challenge.ending|name=December km"), rig.sink.shown.map { it.title })

        rig.run("android")
        assertEquals(1, rig.data.gradings, "same rides, nothing synced: no grading")

        synced = 1
        rig.data.grading = ChallengeGrading(newlyEarned = listOf(EarnedMedal("c:seg", "gold")), progress = mapOf("c:seg" to 540.0))
        val res = rig.run("android")
        assertEquals("true", res.job("challenges").detail["graded"])
        val titles = rig.sink.shown.map { it.title }
        assertTrue("notify.challenge.medal|medal=ch.tier.gold" in titles, titles.toString())
        assertTrue("notify.challenge.best" in titles, titles.toString())
        assertEquals(1, titles.count { it.startsWith("notify.challenge.ending") }, "ending told once")
        assertTrue(rig.sink.shown.filter { it.kind == NotifyKind.CHALLENGE }.all { it.open == "challenges" })

        // The same medal graded again is not told again.
        rig.run("android")
        assertEquals(1, rig.sink.shown.count { it.title.startsWith("notify.challenge.medal") })
    }

    @Test
    fun reminderFollowsModesTimeAndTellsOncePerDay() = runTest {
        val rig = Rig(now = at(21, 7, 0))
        rig.data.plan += PlanEntry(id = "e1", day = "2026-12-21", workout = workout)

        // Before 07:30: not due.
        assertEquals("false", rig.run("reminder").job("reminder").detail["due"])
        rig.now = at(21, 8, 0)
        // In-app timer/focus runs leave the reminder to its own tick.
        assertFalse(rig.run("timer").jobs.any { it.name == "reminder" })
        assertFalse(rig.run("focus").jobs.any { it.name == "reminder" })
        // The reminder runs alone (reminder + notify) and even with background work off.
        rig.settings.setSettings(BgSettings(on = false))
        val res = rig.run("reminder")
        assertEquals(listOf("reminder", "notify"), res.jobs.map { it.name })
        val told = rig.sink.shown.single()
        assertEquals("notify.workout.title|name=Sweet spot", told.title)
        assertTrue(told.body.contains("notify.workout.hours|h=1|m=00"), told.body)
        assertEquals("plan", told.open)
        assertEquals("off", rig.run("android").skipped)

        rig.now = at(21, 9, 0)
        rig.run("reminder")
        assertEquals(1, rig.sink.shown.size, "once a day")

        rig.store.setSettings(NotifySettings(kinds = NotifyKind.entries.associateWith { it != NotifyKind.WORKOUT }))
        rig.now = at(22, 8, 0)
        rig.data.plan += PlanEntry(id = "e2", day = "2026-12-22", workout = workout)
        rig.run("reminder")
        assertEquals(1, rig.sink.shown.size, "workout reminders switched off")
    }

    @Test
    fun oneFailingJobNeverStopsTheOthersAndNotifySurvivesASinkError() = runTest {
        val ran = ArrayList<String>()
        val rig = Rig(
            now = at(21, 8),
            extraJobs = mapOf(
                "sync" to { ran += "sync"; error("network down") },
                "circles" to { ran += "circles"; error("relay refused") },
                "backup" to { ran += "backup"; report("written", false) }, // no passphrase: skipped cleanly
            ),
        )
        rig.data.gradeFails = true
        rig.data.held = listOf(ChallengeInfo("c:1", "Any"))
        rig.data.rides += RideSummary(id = "r1", day = "2026-12-20")
        rig.data.plan += PlanEntry(id = "e1", day = "2026-12-21", workout = workout)
        val res = rig.run("android")
        assertEquals(BackgroundJobRunner.JOBS, res.jobs.map { it.name }, "every job registered and run")
        assertTrue(res.jobs.none { it.skipped == "unregistered" })
        assertEquals("network down", res.job("sync").error)
        assertEquals("relay down", res.job("challenges").error)
        assertTrue(res.job("backup").ok)
        assertTrue(res.job("plan").ok)
        assertTrue(res.job("reminder").ok)
        assertTrue(res.job("notify").ok)
        assertEquals(listOf("sync", "circles", "backup"), ran)
        assertTrue(rig.sink.shown.any { it.kind == NotifyKind.WORKOUT })

        val broken = Rig(now = at(21, 8))
        broken.sink.failWith = IllegalStateException("tray gone")
        broken.data.plan += PlanEntry(id = "e1", day = "2026-12-21", workout = workout)
        assertTrue(broken.run("reminder").job("notify").ok)
    }

    @Test
    fun notifierDedupesRespectsSwitchesAndOpensInAppPagesOnly() = runTest {
        val kv = InMemoryVaultKeyValue()
        val sink = RecordingSink()
        val store = NotifyStore(kv)
        val notifier = Notifier(store, sink) { k, _ -> k }
        val n = Notice(NotifyKind.CIRCLE, NoticeText("t"), open = "daftfit://circle?join=1", id = "x")
        assertEquals(Notifier.Outcome.SYSTEM, notifier.notify(n))
        assertNull(sink.shown.single().open, "a deep link is never a tap target")
        assertEquals(Notifier.Outcome.SEEN, notifier.notify(n))
        store.setSettings(NotifySettings(on = false))
        assertEquals(Notifier.Outcome.OFF, notifier.notify(n.copy(id = "y")))
        assertEquals("settings/account", Notifier.sanitizeOpen("settings/account"))
        assertNull(Notifier.sanitizeOpen("https://evil.example"))
        // Stored under the web app's keys.
        assertTrue(kv.getItem(NotifyStore.SEEN_KEY)!!.contains("circle:x"))
        assertTrue(kv.getItem(NotifyStore.SETTINGS_KEY)!!.contains("\"on\":false"))
    }

    @Test
    fun pureHelpersMatchTheWebApp() {
        assertEquals("2:b", NotifyingJobs.ridesMark(listOf(RideSummary(id = "b", day = "d"), RideSummary(id = "a", day = "d"))))
        assertTrue(NotifyingJobs.reminderDue(7 * 60 + 30, "07:30", null, "2026-12-21"))
        assertFalse(NotifyingJobs.reminderDue(7 * 60 + 29, "07:30", null, "2026-12-21"))
        assertFalse(NotifyingJobs.reminderDue(23 * 60, "07:30", "2026-12-21", "2026-12-21"))
        assertNull(NotifyingJobs.reminderFor(listOf(PlanEntry(id = "e", day = "2026-12-21", workout = workout, rideId = "r")), "2026-12-21"))
        assertNull(NotifyingJobs.syncSummary(0, emptyList(), false))
        assertEquals("settings/account", NotifyingJobs.syncSummary(0, emptyList(), true)?.open)
        assertEquals("08:05", NotifyStore.validTime("8:05"))
        assertNull(NotifyStore.validTime("24:00"))
    }
}
