package fit.daft.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.view.DisplayCutout;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Native Android helpers: camera cutout geometry and FileProvider-backed file export.
 */
@CapacitorPlugin(name = "Cutout")
public class CutoutPlugin extends Plugin {

    private static final long EXPORT_MAX_AGE_MS = 24L * 60 * 60 * 1000;
    private static final int EXPORT_MAX_FILES = 10;

    static boolean hasUsableActivity(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    static String sanitizeExportName(String rawName) {
        if (rawName == null) return "export.bin";
        String s = rawName;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        StringBuilder clean = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != 0x7f && c != '<' && c != '>' && c != ':' && c != '"' && c != '|' && c != '?' && c != '*') {
                clean.append(c);
            }
        }
        s = clean.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) return "export.bin";
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    static int pruneExportsDir(File dir, long nowMs, long maxAgeMs, int maxFiles) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] entries = dir.listFiles();
        if (entries == null || entries.length == 0) return 0;
        List<File> kept = new ArrayList<>();
        int deleted = 0;
        for (File f : entries) {
            if (!f.isFile()) continue;
            if (maxAgeMs >= 0 && nowMs - f.lastModified() > maxAgeMs) {
                if (f.delete()) deleted++;
            } else {
                kept.add(f);
            }
        }
        int cap = Math.max(0, maxFiles);
        if (kept.size() > cap) {
            kept.sort(Comparator.comparingLong(File::lastModified));
            int excess = kept.size() - cap;
            for (int i = 0; i < excess; i++) {
                if (kept.get(i).delete()) deleted++;
            }
        }
        return deleted;
    }

    @PluginMethod
    public void get(PluginCall call) {
        Activity activity = getActivity();
        if (!hasUsableActivity(activity)) {
            call.reject("Activity is unavailable");
            return;
        }
        activity.runOnUiThread(() -> {
            Window window = hasUsableActivity(activity) ? activity.getWindow() : null;
            if (window == null) {
                call.reject("Activity is unavailable");
                return;
            }
            View view = window.getDecorView();
            float density = activity.getResources().getDisplayMetrics().density;
            if (view == null || density <= 0f) {
                call.reject("Display metrics unavailable");
                return;
            }
            JSArray rects = new JSArray();
            WindowInsets insets = view.getRootWindowInsets();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && insets != null) {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    for (Rect r : cutout.getBoundingRects()) {
                        JSObject o = new JSObject();
                        o.put("left", r.left / density);
                        o.put("top", r.top / density);
                        o.put("right", r.right / density);
                        o.put("bottom", r.bottom / density);
                        rects.put(o);
                    }
                }
            }
            JSObject ret = new JSObject();
            ret.put("rects", rects);
            ret.put("width", view.getWidth() / density);
            ret.put("height", view.getHeight() / density);
            call.resolve(ret);
        });
    }

    @PluginMethod
    public void shareFile(PluginCall call) {
        String rawName = call.getString("name", "export.bin");
        String mimeType = call.getString("mimeType", "application/octet-stream");
        String base64 = call.getString("data");
        if (base64 == null) {
            call.reject("Missing file data");
            return;
        }
        Context context = getContext();
        Activity activity = getActivity();
        if (context == null || !hasUsableActivity(activity)) {
            call.reject("Activity is unavailable");
            return;
        }
        String safeName = sanitizeExportName(rawName);
        try {
            byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
            File dir = new File(context.getCacheDir(), "exports");
            if (!dir.exists() && !dir.mkdirs()) {
                call.reject("Could not create export directory");
                return;
            }
            pruneExportsDir(dir, System.currentTimeMillis(), EXPORT_MAX_AGE_MS, EXPORT_MAX_FILES - 1);
            File outFile = new File(dir, safeName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(bytes);
            }
            Uri uri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + ".fileprovider",
                outFile
            );
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mimeType);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_TITLE, safeName);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(intent, safeName);
            activity.runOnUiThread(() -> {
                if (!hasUsableActivity(activity)) {
                    call.reject("Activity is unavailable");
                    return;
                }
                activity.startActivity(chooser);
                call.resolve();
            });
        } catch (IOException | IllegalArgumentException e) {
            call.reject("Could not share file: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void takeDeepLink(PluginCall call) {
        String url = null;
        if (getActivity() instanceof MainActivity) {
            url = ((MainActivity) getActivity()).takePendingDeepLink();
        }
        JSObject ret = new JSObject();
        ret.put("url", url);
        call.resolve(ret);
    }

    private static final int MAX_OPENED_FILE = 50 * 1024 * 1024;

    /** The .fit/.gpx/.tcx file the app was opened with (or shared to): {name, data (base64)}, or {} */
    @PluginMethod
    public void takeOpenedFile(PluginCall call) {
        Object[] file = getActivity() instanceof MainActivity ? ((MainActivity) getActivity()).takePendingFile() : null;
        JSObject ret = new JSObject();
        if (file == null) {
            call.resolve(ret);
            return;
        }
        try (InputStream in = getContext().getContentResolver().openInputStream((Uri) file[0])) {
            if (in == null) throw new IOException("no stream");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.size() + n > MAX_OPENED_FILE) {
                    call.reject("too-large");
                    return;
                }
                out.write(buf, 0, n);
            }
            ret.put("name", (String) file[1]);
            ret.put("data", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("unreadable", e);
        }
    }
}
