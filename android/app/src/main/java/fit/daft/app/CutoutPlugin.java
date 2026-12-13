package fit.daft.app;

import android.content.Intent;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Native Android helpers: camera cutout geometry and FileProvider-backed file export.
 */
@CapacitorPlugin(name = "Cutout")
public class CutoutPlugin extends Plugin {

    @PluginMethod
    public void get(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            View view = getActivity().getWindow().getDecorView();
            float density = getActivity().getResources().getDisplayMetrics().density;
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
        String safeName = new File(rawName).getName();
        if (safeName.isEmpty()) safeName = "export.bin";
        try {
            byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
            File dir = new File(getContext().getCacheDir(), "exports");
            if (!dir.exists()) dir.mkdirs();
            File outFile = new File(dir, safeName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(bytes);
            }
            Uri uri = FileProvider.getUriForFile(
                getContext(),
                getContext().getPackageName() + ".fileprovider",
                outFile
            );
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mimeType);
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_TITLE, safeName);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(intent, safeName);
            getActivity().runOnUiThread(() -> {
                getActivity().startActivity(chooser);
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
}
