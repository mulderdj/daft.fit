package fit.daft.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import java.time.ZoneId;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One background run (BackgroundPlugin schedules it): src/background/run.js
 *
 *   the app in front           nothing: the app does it itself
 *   the app's page alive       that page runs the jobs ('daft:background-run')
 *   the app closed             the page with no window does (HeadlessRunner)
 *
 * The reminder (reason "reminder") needs no page: when the app's page is not
 * alive, it is shown from the reminders the page left (BackgroundPlugin.configure),
 * then the next one is scheduled.
 */
public class BackgroundWorker extends Worker {

    static final String REASON = "reason";
    private static final String TAG = "DaftBackground";
    // the page's own budget is 60 s (run.js); the rest is for opening it
    static final long PAGE_TIMEOUT_MS = 90_000;
    static final long HEADLESS_TIMEOUT_MS = 120_000;

    public BackgroundWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        String reason = getInputData().getString(REASON);
        if (reason == null) reason = "android";
        try {
            if ("reminder".equals(reason)) return reminder(ctx);
            if (BackgroundPlugin.inFront()) return Result.success();
            String res = BackgroundPlugin.runInPage(reason, PAGE_TIMEOUT_MS);
            if (res == null) {
                res = HeadlessRunner.run(ctx, "headless", HEADLESS_TIMEOUT_MS);
            }
            if (res == null) Log.w(TAG, "background run: no answer in time");
            else BackgroundPlugin.keepResult(ctx, res);
            return Result.success();
        } catch (Exception e) {
            Log.w(TAG, "background run failed", e);
            return Result.success(); // the next period tries again
        }
    }

    private Result reminder(Context ctx) {
        try {
            if (BackgroundPlugin.inFront()) return Result.success(); // the app's own minute timer
            if (BackgroundPlugin.runInPage("reminder", PAGE_TIMEOUT_MS) != null) return Result.success();
            showStoredReminder(ctx, System.currentTimeMillis(), ZoneId.systemDefault());
            return Result.success();
        } finally {
            BackgroundPlugin.scheduleReminder(ctx); // tomorrow's
        }
    }

    /** Today's reminder from what the page left, once a day. True when shown. */
    static boolean showStoredReminder(Context ctx, long now, ZoneId zone) {
        SharedPreferences p = BackgroundPlugin.prefs(ctx);
        if (!p.getBoolean("reminderOn", true)) return false;
        if (!BackgroundSchedule.reminderPassed(now, zone, p.getString("reminderAt", BackgroundSchedule.DEFAULT_REMINDER_AT))) return false;
        String day = BackgroundSchedule.dayOf(now, zone);
        if (day.equals(p.getString("shownDay", "")) || day.equals(p.getString("remindedDay", ""))) return false;
        JSONObject r;
        try {
            r = BackgroundSchedule.reminderOf(new JSONArray(p.getString("reminders", "[]")), day, new HashSet<>());
        } catch (Exception e) {
            return false;
        }
        if (r == null) return false;
        boolean shown = NotifyPlugin.showNotification(ctx, "workout", r.optString("title"), r.optString("body"), "plan", "workout");
        if (shown) BackgroundPlugin.markShown(ctx, day, r.optString("id"));
        return shown;
    }
}
