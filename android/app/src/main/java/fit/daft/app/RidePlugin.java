package fit.daft.app;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * The ride's foreground service (RideService) for the app: start when a ride
 * starts, update its notification, stop when it is saved or discarded
 * (ride-service.js). The notification's Pause/Resume/Lap come back as
 * "action" events. While a ride records, the WebView's renderer stays
 * important when the app is not visible, so Android doesn't let it go first.
 */
@CapacitorPlugin(name = "Ride")
public class RidePlugin extends Plugin {

    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void load() {
        RideService.setActionSink(action -> {
            JSObject data = new JSObject();
            data.put("action", action);
            notifyListeners("action", data, true);
        });
    }

    @PluginMethod
    public void start(PluginCall call) {
        Context ctx = getContext();
        Intent intent = new Intent(ctx, RideService.class).setAction(RideService.ACTION_START);
        for (String key : new String[] { "title", "channel", "pause", "resume", "lap", "paused" }) {
            String v = call.getString(key);
            if (v != null) intent.putExtra(key, v);
        }
        try {
            // the app is in front when a ride starts: a plain start, the service goes foreground itself
            ctx.startService(intent);
        } catch (Exception e) {
            call.reject("Could not start the ride service", e);
            return;
        }
        keepRenderer(true);
        call.resolve();
    }

    @PluginMethod
    public void update(PluginCall call) {
        Long elapsed = call.getLong("elapsed");
        Integer power = call.getInt("power");
        Integer hr = call.getInt("hr");
        Boolean paused = call.getBoolean("paused");
        String title = call.getString("title");
        main.post(() -> {
            RideService s = RideService.current();
            if (s != null) s.update(elapsed, power, hr, paused, title);
        });
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        stopService();
        call.resolve();
    }

    private void stopService() {
        Context ctx = getContext();
        ctx.stopService(new Intent(ctx, RideService.class));
        keepRenderer(false);
    }

    /** waived=false: the renderer keeps its priority while the app is not visible. */
    private void keepRenderer(boolean riding) {
        if (getBridge() == null) return;
        getBridge().executeOnMainThread(() -> {
            WebView web = getBridge().getWebView();
            if (web != null) web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, !riding);
        });
    }

    @Override
    protected void handleOnDestroy() {
        // the activity (and the ride in its WebView) is gone: so is the service and its wake lock
        stopService();
        RideService.setActionSink(null);
        super.handleOnDestroy();
    }
}
