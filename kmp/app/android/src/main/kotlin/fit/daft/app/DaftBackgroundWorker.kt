package fit.daft.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Native replacement for the old headless WebView runner: runs the active rider's
 * BackgroundJobRunner (connector syncs, circles, scheduled backup) directly on schedule.
 */
class DaftBackgroundWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DaftApplication ?: return Result.failure()
        val result = runCatching { app.container.runBackgroundJobs(reason = "timer") }
            .getOrElse { return Result.retry() }
        return if (result.ran || result.skipped != null) Result.success() else Result.retry()
    }

    companion object {
        const val UNIQUE_NAME: String = "daftfit-background"

        /** Schedules (or re-schedules) the periodic run at the rider's "every N hours" setting. */
        fun schedule(context: Context, everyHours: Int) {
            val hours = everyHours.coerceIn(1, 24).toLong()
            val request = PeriodicWorkRequestBuilder<DaftBackgroundWorker>(hours, TimeUnit.HOURS)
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

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}
