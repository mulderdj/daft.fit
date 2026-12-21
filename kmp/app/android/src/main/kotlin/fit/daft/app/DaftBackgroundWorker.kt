package fit.daft.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Native replacement for the old headless WebView runner: runs the active rider's
 * BackgroundJobRunner (sync, circles, plan, challenges, backup, reminder, notify) on schedule.
 *
 * Two kinds of work: the periodic run (reason `android`: every job) and a one-time run at the
 * rider's reminder time (reason `reminder`: only reminder + notify). The reminder work carries
 * its rider id and does nothing when another rider is active, so riders never get each other's
 * reminders. Outcomes: a run that ran or was skipped (off, busy, no rider) is a success (each
 * job's own failure is in its result); only a run that threw is retried, at most [MAX_ATTEMPTS].
 */
class DaftBackgroundWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DaftApplication ?: return Result.failure()
        val reason = inputData.getString(KEY_REASON) ?: REASON_PERIODIC
        val forRider = inputData.getString(KEY_RIDER)
        val outcome = runCatching {
            val active = app.container.rider.value ?: app.container.boot()
            if (forRider != null && forRider != active.riderId) null else app.container.runBackgroundJobs(reason = reason)
        }
        if (reason == REASON_REMINDER) app.scheduleReminder() // the next day's
        val result = outcome.getOrElse { return if (runAttemptCount + 1 >= MAX_ATTEMPTS) Result.success() else Result.retry() }
        lastRun = result
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME: String = "daftfit-background"
        const val REMINDER_NAME: String = "daftfit-reminder"
        const val KEY_REASON: String = "reason"
        const val KEY_RIDER: String = "riderId"
        const val REASON_PERIODIC: String = "android"
        const val REASON_REMINDER: String = "reminder"
        const val MAX_ATTEMPTS: Int = 3

        /** The last run's result in this process (tests and diagnostics). */
        @Volatile
        var lastRun: fit.daft.sync.background.BgRunResult? = null
            internal set

        /** Schedules (or re-schedules) the periodic run at the rider's "every N hours" setting. */
        fun schedule(context: Context, everyHours: Int) {
            val hours = everyHours.coerceIn(1, 24).toLong()
            val request = PeriodicWorkRequestBuilder<DaftBackgroundWorker>(hours, TimeUnit.HOURS)
                .setInputData(workDataOf(KEY_REASON to REASON_PERIODIC))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        /** One run at the next [reminderAt] (`HH:MM`, local time) for [riderId]; needs no network. */
        fun scheduleReminder(context: Context, riderId: String, reminderAt: String, now: ZonedDateTime = ZonedDateTime.now()) {
            val time = runCatching { LocalTime.parse(reminderAt) }.getOrDefault(LocalTime.of(7, 30))
            var next = now.with(time).withSecond(0).withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val delayMs = java.time.Duration.between(now, next).toMillis()
            val request = OneTimeWorkRequestBuilder<DaftBackgroundWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_REASON to REASON_REMINDER, KEY_RIDER to riderId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(REMINDER_NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
