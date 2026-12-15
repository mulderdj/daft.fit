package fit.daft.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.WebView;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Background work on Android (src/background/app.js): WorkManager runs
 * BackgroundWorker every few hours (network on, battery not low) and once a
 * day at the workout reminder's time.
 *
 *   configure({on, everyH, reminderOn, reminderAt, reminders})   schedules; the
 *       reminders of the coming days ([{day, id, title, body}]) are kept so the
 *       reminder needs no page
 *   takeShown() -> {shown: [{day, id}]}   reminders shown with no page, cleared
 *   done({id, result})                    a run this page was asked for is over
 *   status() -> {on, everyH, inFront}
 *
 * The worker asks this page to run ('daft:background-run') while the app is
 * alive in the background, and skips while it is in front.
 */
@CapacitorPlugin(name = "Background")
public class BackgroundPlugin extends Plugin {

    static final String PREFS = "daftfit.background";
    static final String WORK_SYNC = "daft.background.sync";
    static final String WORK_REMINDER = "daft.background.reminder";

    /** the page that can run the jobs now: set while the app's page is alive */
    private static volatile BackgroundPlugin live = null;
    private static volatile boolean inFront = false;
    private static final Map<String, CountDownLatch> runs = new ConcurrentHashMap<>();
    private static final Map<String, String> results = new ConcurrentHashMap<>();

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean inFront() {
        return inFront;
    }

    @Override
    public void load() {
        live = this;
        // the schedule from the last settings, in case WorkManager lost it
        schedule(getContext());
    }

    @Override
    protected void handleOnResume() {
        inFront = true;
        HeadlessRunner.stop(); // a run without a window gives way to the app
    }

    @Override
    protected void handleOnPause() {
        inFront = false;
    }

    @Override
    protected void handleOnDestroy() {
        inFront = false;
        if (live == this) live = null;
        super.handleOnDestroy();
    }

    /**
     * Asks the live page to run the jobs and waits for its done(), at most
     * timeoutMs. The result's JSON, or null: no page, or no answer in time.
     */
    static String runInPage(String reason, long timeoutMs) {
        BackgroundPlugin p = live;
        if (p == null || p.getBridge() == null) return null;
        WebView wv = p.getBridge().getWebView();
        if (wv == null) return null;
        String id = java.util.UUID.randomUUID().toString();
        CountDownLatch latch = new CountDownLatch(1);
        runs.put(id, latch);
        try {
            String js = "window.dispatchEvent(new CustomEvent('daft:background-run',{detail:{id:" + JSONObject.quote(id)
                + ",reason:" + JSONObject.quote(reason) + "}}))";
            wv.post(() -> wv.evaluateJavascript(js, null));
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null;
            return results.remove(id);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            runs.remove(id);
            results.remove(id);
        }
    }

    /** Keeps a page's run result and reminders: from done() and from the page with no window. */
    static void keepResult(Context ctx, String json) {
        try {
            JSONObject o = new JSONObject(json == null ? "{}" : json);
            SharedPreferences.Editor e = prefs(ctx).edit();
            if (o.has("reminders") && o.optJSONArray("reminders") != null) e.putString("reminders", o.getJSONArray("reminders").toString());
            e.putString("lastResult", o.toString()).apply();
        } catch (Exception ignored) {
            // not JSON: nothing kept
        }
    }

    /** (Re)schedules both jobs from the stored settings. */
    static void schedule(Context ctx) {
        SharedPreferences p = prefs(ctx);
        WorkManager wm;
        try {
            wm = WorkManager.getInstance(ctx.getApplicationContext());
        } catch (Exception e) {
            return; // not initialized (tests)
        }
        if (p.getBoolean("on", true)) {
            int every = BackgroundSchedule.everyHours(p.getInt("everyH", BackgroundSchedule.DEFAULT_EVERY_H));
            Constraints c = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build();
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(BackgroundWorker.class, every, TimeUnit.HOURS)
                .setConstraints(c)
                .setInitialDelay(every, TimeUnit.HOURS)
                .setInputData(new Data.Builder().putString(BackgroundWorker.REASON, "android").build())
                .build();
            // a new interval replaces the old schedule; the same one keeps its timing
            boolean changed = p.getInt("scheduledEveryH", -1) != every;
            wm.enqueueUniquePeriodicWork(WORK_SYNC, changed ? ExistingPeriodicWorkPolicy.UPDATE : ExistingPeriodicWorkPolicy.KEEP, req);
            p.edit().putInt("scheduledEveryH", every).apply();
        } else {
            wm.cancelUniqueWork(WORK_SYNC);
            p.edit().remove("scheduledEveryH").apply();
        }
        scheduleReminder(ctx);
    }

    /** The next workout reminder, at the chosen time (WorkManager: within a few minutes of it, not to the second). */
    static void scheduleReminder(Context ctx) {
        SharedPreferences p = prefs(ctx);
        WorkManager wm;
        try {
            wm = WorkManager.getInstance(ctx.getApplicationContext());
        } catch (Exception e) {
            return;
        }
        if (!p.getBoolean("reminderOn", true)) {
            wm.cancelUniqueWork(WORK_REMINDER);
            return;
        }
        long delay = BackgroundSchedule.delayUntil(System.currentTimeMillis(), ZoneId.systemDefault(),
            p.getString("reminderAt", BackgroundSchedule.DEFAULT_REMINDER_AT));
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(BackgroundWorker.class)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(new Data.Builder().putString(BackgroundWorker.REASON, "reminder").build())
            .build();
        wm.enqueueUniqueWork(WORK_REMINDER, ExistingWorkPolicy.REPLACE, req);
    }

    @PluginMethod
    public void configure(PluginCall call) {
        Context ctx = getContext();
        SharedPreferences p = prefs(ctx);
        String oldAt = p.getString("reminderAt", BackgroundSchedule.DEFAULT_REMINDER_AT);
        boolean oldReminderOn = p.getBoolean("reminderOn", true);
        boolean oldOn = p.getBoolean("on", true);
        int oldEvery = p.getInt("everyH", BackgroundSchedule.DEFAULT_EVERY_H);
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", true));
        int every = BackgroundSchedule.everyHours(call.getInt("everyH", BackgroundSchedule.DEFAULT_EVERY_H));
        boolean reminderOn = Boolean.TRUE.equals(call.getBoolean("reminderOn", true));
        String at = BackgroundSchedule.reminderTime(call.getString("reminderAt", BackgroundSchedule.DEFAULT_REMINDER_AT)).toString();
        JSArray reminders = call.getArray("reminders", new JSArray());
        p.edit()
            .putString("remindedDay", call.getString("remindedDay", ""))
            .putBoolean("on", on)
            .putInt("everyH", every)
            .putBoolean("reminderOn", reminderOn)
            .putString("reminderAt", at)
            .putString("reminders", reminders.toString())
            .apply();
        if (on != oldOn || every != oldEvery) schedule(ctx);
        if (reminderOn != oldReminderOn || !at.equals(oldAt)) scheduleReminder(ctx);
        call.resolve();
    }

    @PluginMethod
    public void takeShown(PluginCall call) {
        SharedPreferences p = prefs(getContext());
        JSArray shown;
        try {
            shown = new JSArray(p.getString("shown", "[]"));
        } catch (Exception e) {
            shown = new JSArray();
        }
        p.edit().putString("shown", "[]").apply();
        JSObject ret = new JSObject();
        ret.put("shown", shown);
        call.resolve(ret);
    }

    @PluginMethod
    public void done(PluginCall call) {
        String id = call.getString("id", "");
        JSObject result = call.getObject("result", new JSObject());
        if (result != null) keepResult(getContext(), result.toString());
        CountDownLatch latch = id == null ? null : runs.get(id);
        if (latch != null) {
            results.put(id, result == null ? "{}" : result.toString());
            latch.countDown();
        }
        call.resolve();
    }

    @PluginMethod
    public void status(PluginCall call) {
        SharedPreferences p = prefs(getContext());
        JSObject ret = new JSObject();
        ret.put("on", p.getBoolean("on", true));
        ret.put("everyH", p.getInt("everyH", BackgroundSchedule.DEFAULT_EVERY_H));
        ret.put("inFront", inFront);
        try {
            ret.put("last", new JSObject(p.getString("lastResult", "{}")));
        } catch (Exception ignored) {
            // nothing kept
        }
        call.resolve(ret);
    }

    /** A reminder shown with no page: kept for takeShown(), so the page doesn't tell it again. */
    static void markShown(Context ctx, String day, String id) {
        SharedPreferences p = prefs(ctx);
        try {
            JSONArray shown = new JSONArray(p.getString("shown", "[]"));
            shown.put(new JSONObject().put("day", day).put("id", id));
            while (shown.length() > 20) shown.remove(0);
            p.edit().putString("shown", shown.toString()).putString("shownDay", day).apply();
        } catch (Exception ignored) {
            // storage refused: the page may tell it once more
        }
    }
}
