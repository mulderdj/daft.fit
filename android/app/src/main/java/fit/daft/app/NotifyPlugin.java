package fit.daft.app;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

/**
 * System notifications for the app (src/notify/index.js): one channel per kind
 * (names in the rider's language, from JS), POST_NOTIFICATIONS asked for on
 * Android 13+, and a tap opens MainActivity with where to go (EXTRA_OPEN).
 */
@CapacitorPlugin(
    name = "Notify",
    permissions = { @Permission(strings = { Manifest.permission.POST_NOTIFICATIONS }, alias = "notifications") }
)
public class NotifyPlugin extends Plugin {

    static final String ACTION_OPEN = "fit.daft.app.action.NOTIFY_OPEN";
    static final String EXTRA_OPEN = "fit.daft.app.NOTIFY_OPEN";
    static final Set<String> KINDS = new HashSet<>(Arrays.asList("circle", "workout", "challenge", "sync"));
    private static final int MAX_OPEN = 64;
    private static final int MAX_TITLE = 120;
    private static final int MAX_BODY = 600;
    private static final int MAX_TAG = 200;

    /** An in-app target ('circles', 'settings/notifications'), or null for anything else. */
    static String sanitizeOpen(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty() || s.length() > MAX_OPEN) return null;
        return s.matches("[a-z]+(/[a-z]+)?") ? s : null;
    }

    /** The channel of a kind, or null for an unknown kind. */
    static String channelId(String kind) {
        if (kind == null) return null;
        String k = kind.toLowerCase(Locale.ROOT);
        return KINDS.contains(k) ? "daft." + k : null;
    }

    /** The same kind and tag give the same id: a new notification replaces the one before. */
    static int notificationId(String kind, String tag) {
        String t = tag == null ? "" : (tag.length() > MAX_TAG ? tag.substring(0, MAX_TAG) : tag);
        return ("daft:" + kind + ":" + t).hashCode() & 0x7fffffff;
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        String c = s.replaceAll("\\p{Cntrl}", " ").trim();
        return c.length() > max ? c.substring(0, max - 1) + "…" : c;
    }

    private static NotificationManager manager(Context ctx) {
        return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    static void ensureChannel(Context ctx, String id, String name, String description) {
        NotificationManager nm = manager(ctx);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(id, name, NotificationManager.IMPORTANCE_DEFAULT);
        if (description != null && !description.isEmpty()) ch.setDescription(description);
        nm.createNotificationChannel(ch); // an existing channel keeps the rider's choices; its name follows
    }

    @PluginMethod
    public void setChannels(PluginCall call) {
        JSArray list = call.getArray("channels", new JSArray());
        try {
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.getJSONObject(i);
                String id = channelId(o.optString("id"));
                if (id == null) continue;
                ensureChannel(getContext(), id, clip(o.optString("name", o.optString("id")), 40), clip(o.optString("description"), 200));
            }
            call.resolve();
        } catch (Exception e) {
            call.reject("bad-channels", e);
        }
    }

    @PluginMethod
    public void show(PluginCall call) {
        String kind = call.getString("kind", "");
        String channel = channelId(kind);
        String title = clip(call.getString("title"), MAX_TITLE);
        if (channel == null || title.isEmpty()) {
            call.reject("bad-notification");
            return;
        }
        JSObject ret = new JSObject();
        ret.put("shown", showNotification(getContext(), kind, title, call.getString("body"), call.getString("open"), call.getString("tag", "")));
        call.resolve(ret);
    }

    /**
     * Shows a notification of a kind (in its channel); a tap opens the app where
     * {@code open} points. Also used with no page (BackgroundWorker, HeadlessRunner).
     * False when the kind is unknown or notifications are off.
     */
    static boolean showNotification(Context ctx, String kind, String rawTitle, String rawBody, String rawOpen, String tag) {
        String channel = channelId(kind);
        String title = clip(rawTitle, MAX_TITLE);
        if (channel == null || title.isEmpty()) return false;
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return false;
        NotificationManager nm = manager(ctx);
        if (nm != null && nm.getNotificationChannel(channel) == null) ensureChannel(ctx, channel, kind, null);
        String body = clip(rawBody, MAX_BODY);
        String open = sanitizeOpen(rawOpen);
        int id = notificationId(kind, tag == null ? "" : tag);

        Intent intent = new Intent(ctx, MainActivity.class)
            .setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (open != null) intent.putExtra(EXTRA_OPEN, open);
        PendingIntent tap = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_daft)
            .setContentTitle(title)
            .setAutoCancel(true)
            .setContentIntent(tap);
        if (!body.isEmpty()) b.setContentText(body).setStyle(new NotificationCompat.BigTextStyle().bigText(body));
        try {
            NotificationManagerCompat.from(ctx).notify(id, b.build());
            return true;
        } catch (SecurityException e) {
            return false; // permission taken back meanwhile
        }
    }

    /** Where the notification the app was opened from points: {open} or {}. */
    @PluginMethod
    public void takeOpened(PluginCall call) {
        JSObject ret = new JSObject();
        if (getActivity() instanceof MainActivity) {
            String open = ((MainActivity) getActivity()).takePendingNotifyOpen();
            if (open != null) ret.put("open", open);
        }
        call.resolve(ret);
    }

    private String state() {
        boolean enabled = NotificationManagerCompat.from(getContext()).areNotificationsEnabled();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionState ps = getPermissionState("notifications");
            if (ps == PermissionState.GRANTED) return enabled ? "granted" : "denied";
            return ps == null ? "prompt" : ps.toString();
        }
        return enabled ? "granted" : "denied";
    }

    @Override
    @PluginMethod
    public void checkPermissions(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("notifications", state());
        call.resolve(ret);
    }

    @Override
    @PluginMethod
    public void requestPermissions(PluginCall call) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && getPermissionState("notifications") != PermissionState.GRANTED) {
            requestPermissionForAlias("notifications", call, "permissionDone");
            return;
        }
        checkPermissions(call);
    }

    @PermissionCallback
    private void permissionDone(PluginCall call) {
        checkPermissions(call);
    }
}
