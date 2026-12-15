package fit.daft.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import java.util.Locale;

/**
 * The ride, kept going: a foreground service for as long as a ride records
 * (started or paused), so Bluetooth sensors, GPS and the WebView keep running
 * with the screen off or another app in front. It holds a partial wake lock
 * and shows one ongoing, silent notification on the "Ride" channel: elapsed
 * time, power and heart rate, with Pause/Resume and Lap (sent back to the app
 * through RidePlugin). Started and stopped by ride-service.js.
 *
 * GPS rides need no second service: this one is of type location too when
 * the location permission is granted, which keeps the GPS plugin's fixes
 * coming in the background (gps.js no longer asks for its own notification).
 */
public class RideService extends Service {

    static final String CHANNEL_ID = "ride";
    static final int NOTIFICATION_ID = 7301;
    static final String ACTION_START = "fit.daft.app.ride.START";
    static final String ACTION_PAUSE = "fit.daft.app.ride.PAUSE";
    static final String ACTION_RESUME = "fit.daft.app.ride.RESUME";
    static final String ACTION_LAP = "fit.daft.app.ride.LAP";
    /** a whole day: a ride never lasts longer, and a lost lock still ends */
    private static final long WAKE_LOCK_MS = 24L * 60 * 60 * 1000;
    private static final String TAG = "RideService";

    /** Where the notification's buttons go: RidePlugin, on to the app. */
    interface ActionSink {
        void onAction(String action);
    }

    private static volatile ActionSink sink;
    private static volatile RideService current;

    private PowerManager.WakeLock wakeLock;
    private boolean foreground = false;

    String title = "Ride";
    String channelName = "Ride";
    String pauseLabel = "Pause";
    String resumeLabel = "Resume";
    String lapLabel = "Lap";
    String pausedLabel = "Paused";
    long elapsed = 0;
    int power = -1;
    int heartRate = -1;
    boolean paused = false;

    static void setActionSink(ActionSink s) {
        sink = s;
    }

    /** The running service, or null. Read and changed on the main thread. */
    static RideService current() {
        return current;
    }

    /** m:ss under an hour, h:mm:ss from then on; negative counts as 0. */
    static String formatElapsed(long seconds) {
        long s = Math.max(0, seconds);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0
            ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
            : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }

    /**
     * The notification's line: "12:34 · 250 W · 142 bpm". A value the ride
     * doesn't have (no power meter, no heart-rate strap: below 0) is left out;
     * a paused ride says so first.
     */
    static String notificationText(long elapsedSec, int watts, int bpm, boolean isPaused, String pausedText) {
        StringBuilder sb = new StringBuilder();
        if (isPaused && pausedText != null && !pausedText.isEmpty()) sb.append(pausedText).append(" · ");
        sb.append(formatElapsed(elapsedSec));
        if (watts >= 0) sb.append(" · ").append(watts).append(" W");
        if (bpm > 0) sb.append(" · ").append(bpm).append(" bpm");
        return sb.toString();
    }

    /**
     * The foreground-service types the ride may run as (0: none). From
     * Android 14 each type needs its permission granted when it starts:
     * connectedDevice a Bluetooth one, location the location one.
     */
    static int foregroundTypes(int sdk, boolean bluetoothGranted, boolean locationGranted) {
        if (sdk < Build.VERSION_CODES.Q) return 0;   // no types before Android 10: plain startForeground
        int types = 0;
        if (sdk < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || bluetoothGranted) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        }
        if (locationGranted) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        return types;
    }

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        current = this;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "daftfit:ride");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(WAKE_LOCK_MS);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (action == null) {
            // restarted by the system without the app's ride: nothing to keep going
            stopSelf();
            return START_NOT_STICKY;
        }
        switch (action) {
            case ACTION_START:
                title = extra(intent, "title", title);
                channelName = extra(intent, "channel", channelName);
                pauseLabel = extra(intent, "pause", pauseLabel);
                resumeLabel = extra(intent, "resume", resumeLabel);
                lapLabel = extra(intent, "lap", lapLabel);
                pausedLabel = extra(intent, "paused", pausedLabel);
                promote();
                break;
            case ACTION_PAUSE:
                send("pause");
                break;
            case ACTION_RESUME:
                send("resume");
                break;
            case ACTION_LAP:
                send("lap");
                break;
            default:
                break;
        }
        return START_NOT_STICKY;
    }

    private static String extra(Intent intent, String key, String fallback) {
        String v = intent.getStringExtra(key);
        return v == null || v.isEmpty() ? fallback : v;
    }

    private static void send(String action) {
        ActionSink s = sink;
        if (s != null) s.onAction(action);
    }

    /** Into the foreground (again: a granted permission may add a type). */
    void promote() {
        ensureChannel();
        int types = foregroundTypes(
            Build.VERSION.SDK_INT,
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S || granted(Manifest.permission.BLUETOOTH_CONNECT),
            granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        );
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && types == 0) {
            // neither permission: no type allowed, the wake lock alone keeps the ride (while the app is in front)
            Log.w(TAG, "no permission for a foreground service type");
            return;
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, build(), types);
            foreground = true;
        } catch (Exception e) {
            // e.g. started from the background (Android 12+): keep the wake lock, try again on the next start
            Log.w(TAG, "could not start in the foreground", e);
        }
    }

    /** New numbers for the notification; null leaves a field as it was. */
    void update(Long elapsedSec, Integer watts, Integer bpm, Boolean isPaused, String newTitle) {
        if (elapsedSec != null) elapsed = elapsedSec;
        if (watts != null) power = watts;
        if (bpm != null) heartRate = bpm;
        if (isPaused != null) paused = isPaused;
        if (newTitle != null && !newTitle.isEmpty()) title = newTitle;
        if (!foreground) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        try {
            // without POST_NOTIFICATIONS (Android 13+) this posts nothing: the service runs all the same
            if (nm != null) nm.notify(NOTIFICATION_ID, build());
        } catch (Exception e) {
            Log.w(TAG, "notify", e);
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, channelName, NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.enableLights(false);
        nm.createNotificationChannel(channel);   // a channel that exists only takes the new name
    }

    private PendingIntent actionIntent(String action, int requestCode) {
        Intent i = new Intent(this, RideService.class).setAction(action);
        return PendingIntent.getService(this, requestCode, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification build() {
        Intent open = new Intent(this, MainActivity.class)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        PendingIntent tap = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle(title)
            .setContentText(notificationText(elapsed, power, heartRate, paused, pausedLabel))
            .setContentIntent(tap)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);
        if (paused) {
            b.addAction(0, resumeLabel, actionIntent(ACTION_RESUME, 2));
        } else {
            b.addAction(0, pauseLabel, actionIntent(ACTION_PAUSE, 1));
            b.addAction(0, lapLabel, actionIntent(ACTION_LAP, 3));
        }
        return b.build();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // the app swiped away: its ride (in the WebView) is gone, so is the reason to run
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        if (current == this) current = null;
        if (foreground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        foreground = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
