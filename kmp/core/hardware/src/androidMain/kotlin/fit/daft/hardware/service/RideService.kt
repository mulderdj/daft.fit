package fit.daft.hardware.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import fit.daft.core.hardware.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.time.Duration
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Shared action bus from [RideService] notification buttons (Pause/Resume/Lap)
 * into the app layer (replaces Capacitor's `RidePlugin` listener bridge).
 */
object RideServiceBus {
    private val _actions = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val actions: SharedFlow<String> = _actions.asSharedFlow()

    internal fun emit(action: String) {
        _actions.tryEmit(action)
    }
}

/**
 * Kotlin port of `android/app/src/main/java/fit/daft/app/RideService.java`:
 * foreground service (`connectedDevice | location`) keeping BLE sensors and GPS
 * active while a ride is recording, with a partial wake lock and silent notification.
 */
class RideService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var foreground = false

    var title: String = "Ride"
    var channelName: String = "Ride"
    var pauseLabel: String = "Pause"
    var resumeLabel: String = "Resume"
    var lapLabel: String = "Lap"
    var pausedLabel: String = "Paused"
    var timeLabel: String = "Time"
    var powerLabel: String = "Power"
    var heartRateLabel: String = "Heart rate"
    var elapsed: Long = 0L
    var power: Int = -1
    var heartRate: Int = -1
    var paused: Boolean = false
    private var clockZero: Long = 0L

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate() {
        super.onCreate()
        current = this
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "daftfit:ride").apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_MS)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (action) {
            ACTION_START -> {
                title = intent.getStringExtra("title")?.takeIf { it.isNotEmpty() } ?: title
                channelName = intent.getStringExtra("channel")?.takeIf { it.isNotEmpty() } ?: channelName
                pauseLabel = intent.getStringExtra("pause")?.takeIf { it.isNotEmpty() } ?: pauseLabel
                resumeLabel = intent.getStringExtra("resume")?.takeIf { it.isNotEmpty() } ?: resumeLabel
                lapLabel = intent.getStringExtra("lap")?.takeIf { it.isNotEmpty() } ?: lapLabel
                pausedLabel = intent.getStringExtra("paused")?.takeIf { it.isNotEmpty() } ?: pausedLabel
                timeLabel = intent.getStringExtra("time")?.takeIf { it.isNotEmpty() } ?: timeLabel
                powerLabel = intent.getStringExtra("power")?.takeIf { it.isNotEmpty() } ?: powerLabel
                heartRateLabel = intent.getStringExtra("heartRate")?.takeIf { it.isNotEmpty() } ?: heartRateLabel
                promote()
            }
            ACTION_PAUSE -> RideServiceBus.emit("pause")
            ACTION_RESUME -> RideServiceBus.emit("resume")
            ACTION_LAP -> RideServiceBus.emit("lap")
        }
        return START_NOT_STICKY
    }

    fun promote() {
        ensureChannel()
        val btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT)
        val locGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val types = foregroundTypes(Build.VERSION.SDK_INT, btGranted, locGranted)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && types == 0) {
            Log.w(TAG, "no permission for a foreground service type")
            return
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), types)
            foreground = true
        } catch (e: Exception) {
            Log.w(TAG, "could not start in the foreground", e)
        }
    }

    fun update(
        elapsedSec: Long? = null,
        watts: Int? = null,
        bpm: Int? = null,
        isPaused: Boolean? = null,
        newTitle: String? = null,
    ) {
        if (elapsedSec != null) elapsed = elapsedSec
        if (watts != null) power = watts
        if (bpm != null) heartRate = bpm
        if (isPaused != null) paused = isPaused
        if (!newTitle.isNullOrEmpty()) title = newTitle
        if (!foreground) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(CHANNEL_ID, channelName, NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent {
        val i = Intent(this, RideService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildNotification(): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val tap = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle(title)
            .setContentText(notificationText(elapsed, power, heartRate, paused, pausedLabel))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (tap != null) builder.setContentIntent(tap)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // Live Update: the lock screen, the top of the shade and a chip in the status bar.
            builder.setRequestPromotedOngoing(true)
            if (Build.VERSION.SDK_INT >= METRICS_SDK) {
                builder.setStyle(rideMetrics())
            } else {
                builder.setShortCriticalText(if (paused) pausedLabel else formatElapsed(elapsed))
            }
        }
        if (paused) {
            builder.addAction(0, resumeLabel, actionIntent(ACTION_RESUME, 2))
        } else {
            builder.addAction(0, pauseLabel, actionIntent(ACTION_PAUSE, 1))
            builder.addAction(0, lapLabel, actionIntent(ACTION_LAP, 3))
        }
        return builder.build()
    }

    /** Android 17's Live Update layout: time (the system keeps it ticking), power and heart rate. */
    @RequiresApi(METRICS_SDK)
    private fun rideMetrics(): NotificationCompat.MetricStyle {
        val chronometer = NotificationCompat.Metric.TimeDifference.FORMAT_CHRONOMETER
        val time = if (paused) {
            NotificationCompat.Metric.TimeDifference.forPausedStopwatch(Duration.ofSeconds(elapsed), chronometer)
        } else {
            clockZero = stopwatchZero(clockZero, SystemClock.elapsedRealtime(), elapsed)
            NotificationCompat.Metric.TimeDifference.forStopwatch(clockZero, chronometer)
        }
        val style = NotificationCompat.MetricStyle()
            .addMetric(NotificationCompat.Metric(time, if (paused) pausedLabel else timeLabel))
        if (power >= 0) {
            style.addMetric(NotificationCompat.Metric(NotificationCompat.Metric.FixedInt(power, "W"), powerLabel))
        }
        if (heartRate > 0) {
            style.addMetric(NotificationCompat.Metric(NotificationCompat.Metric.FixedInt(heartRate, "bpm"), heartRateLabel))
        }
        return style.setCriticalMetric(0)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        if (foreground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "ride"
        const val NOTIFICATION_ID = 7301
        const val ACTION_START = "fit.daft.app.ride.START"
        const val ACTION_PAUSE = "fit.daft.app.ride.PAUSE"
        const val ACTION_RESUME = "fit.daft.app.ride.RESUME"
        const val ACTION_LAP = "fit.daft.app.ride.LAP"
        private const val WAKE_LOCK_MS = 24L * 60 * 60 * 1000
        private const val TAG = "RideService"
        private const val METRICS_SDK = 37
        private const val CLOCK_SLACK_MS = 1_500L

        @Volatile
        var current: RideService? = null
            private set

        /** Where the stopwatch started. Kept while it still fits the ride clock, so the seconds don't jump. */
        fun stopwatchZero(previous: Long, now: Long, elapsedSec: Long): Long {
            val exact = now - elapsedSec * 1000L
            return if (abs(exact - previous) <= CLOCK_SLACK_MS) previous else exact
        }

        fun formatElapsed(seconds: Long): String {
            val s = max(0L, seconds)
            val h = s / 3600L
            val m = (s % 3600L) / 60L
            val sec = s % 60L
            return if (h > 0L) {
                String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
            } else {
                String.format(Locale.ROOT, "%d:%02d", m, sec)
            }
        }

        fun notificationText(
            elapsedSec: Long,
            watts: Int,
            bpm: Int,
            isPaused: Boolean,
            pausedText: String?,
        ): String = buildString {
            if (isPaused && !pausedText.isNullOrEmpty()) {
                append(pausedText).append(" · ")
            }
            append(formatElapsed(elapsedSec))
            if (watts >= 0) append(" · ").append(watts).append(" W")
            if (bpm > 0) append(" · ").append(bpm).append(" bpm")
        }

        fun foregroundTypes(sdk: Int, bluetoothGranted: Boolean, locationGranted: Boolean): Int {
            if (sdk < Build.VERSION_CODES.Q) return 0
            var types = 0
            if (sdk < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || bluetoothGranted) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (locationGranted) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            return types
        }
    }
}
