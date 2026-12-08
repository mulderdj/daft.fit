package fit.daft.app;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Base64;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The backup folder on Android (src/backup/folders.js): a folder the rider picks
 * once through the system picker (Documents, an SD card, a synced folder), kept
 * with a persistable permission. The page sends only file names that match a
 * backup name and the file's bytes in chunks; it never sees or sends a path.
 *
 *   pick() -> {label}           status() -> {ready, label}
 *   open({name}) -> {id}        writes <name>.part
 *   writeChunk({id, data})      data: base64, at most 1 MiB decoded
 *   close({id})                 renames <name>.part to <name>
 *   abort({id})                 deletes <name>.part
 *   list() -> {names}           remove({name})
 *
 * Capacitor's call logging is off ("loggingBehavior": "none"), and the bytes
 * are the encrypted backup anyway.
 */
@CapacitorPlugin(name = "BackupFolder")
public class BackupFolderPlugin extends Plugin {

    private static final String PREFS = "daftfit.backup";
    private static final String TREE = "tree";
    private static final String MIME = "application/octet-stream";
    private static final int MAX_CHUNK = 1024 * 1024;
    private static final Pattern NAME = Pattern.compile("^daft-[a-z0-9-]+-[0-9a-f]{8}-\\d{4}-\\d{2}-\\d{2}-\\d{6}(-before-restore)?\\.daftbackup$");

    private static final class Open {
        final Uri doc;
        final String name;
        final OutputStream out;
        Open(Uri doc, String name, OutputStream out) { this.doc = doc; this.name = name; this.out = out; }
    }

    private final Map<String, Open> open = new HashMap<>();

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE);
    }

    /** the picked folder, while we still hold write permission to it */
    private Uri tree() {
        String s = prefs().getString(TREE, null);
        if (s == null) return null;
        Uri uri = Uri.parse(s);
        for (UriPermission p : getContext().getContentResolver().getPersistedUriPermissions()) {
            if (p.getUri().equals(uri) && p.isWritePermission()) return uri;
        }
        return null;
    }

    private Uri dirDoc(Uri tree) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }

    private String label(Uri tree) {
        if (tree == null) return null;
        String id = DocumentsContract.getTreeDocumentId(tree);
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        return path.isEmpty() ? id : path;
    }

    /** name -> document uri, for files directly in the folder */
    private Map<String, Uri> children(Uri tree) {
        Map<String, Uri> out = new HashMap<>();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor c = getContext().getContentResolver().query(kids, cols, null, null, null)) {
            while (c != null && c.moveToNext()) {
                out.put(c.getString(1), DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)));
            }
        }
        return out;
    }

    private String checkName(PluginCall call) {
        String name = call.getString("name");
        if (name == null || !NAME.matcher(name).matches()) { call.reject("Not a backup file name."); return null; }
        return name;
    }

    @PluginMethod
    public void status(PluginCall call) {
        Uri tree = tree();
        JSObject ret = new JSObject();
        ret.put("ready", tree != null);
        ret.put("label", label(tree));
        call.resolve(ret);
    }

    @PluginMethod
    public void pick(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(call, intent, "picked");
    }

    @ActivityCallback
    private void picked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        Intent data = result.getData();
        Uri uri = data != null ? data.getData() : null;
        JSObject ret = new JSObject();
        if (result.getResultCode() != android.app.Activity.RESULT_OK || uri == null) {
            ret.put("label", label(tree()));
            call.resolve(ret);
            return;
        }
        ContentResolver cr = getContext().getContentResolver();
        try {
            cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            call.reject("No permission for that folder.");
            return;
        }
        Uri old = tree();
        if (old != null && !old.equals(uri)) {
            try { cr.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (SecurityException ignored) {}
        }
        prefs().edit().putString(TREE, uri.toString()).apply();
        ret.put("label", label(uri));
        call.resolve(ret);
    }

    @PluginMethod
    public void open(PluginCall call) {
        String name = checkName(call);
        if (name == null) return;
        Uri tree = tree();
        if (tree == null) { call.reject("Choose a backup folder first."); return; }
        try {
            ContentResolver cr = getContext().getContentResolver();
            Uri stale = children(tree).get(name + ".part");
            if (stale != null) DocumentsContract.deleteDocument(cr, stale);
            Uri doc = DocumentsContract.createDocument(cr, dirDoc(tree), MIME, name + ".part");
            if (doc == null) { call.reject("Could not create the backup file."); return; }
            OutputStream out = cr.openOutputStream(doc, "w");
            if (out == null) { call.reject("Could not open the backup file."); return; }
            String id = UUID.randomUUID().toString();
            synchronized (open) { open.put(id, new Open(doc, name, out)); }
            JSObject ret = new JSObject();
            ret.put("id", id);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("Could not create the backup file.");
        }
    }

    private Open get(PluginCall call) {
        String id = call.getString("id");
        Open f;
        synchronized (open) { f = id == null ? null : open.get(id); }
        if (f == null) call.reject("No such backup file open.");
        return f;
    }

    @PluginMethod
    public void writeChunk(PluginCall call) {
        Open f = get(call);
        if (f == null) return;
        String data = call.getString("data");
        if (data == null) { call.reject("data is required"); return; }
        try {
            byte[] bytes = Base64.decode(data, Base64.NO_WRAP);
            if (bytes.length > MAX_CHUNK) { call.reject("Chunk too large."); return; }
            f.out.write(bytes);
            call.resolve();
        } catch (Exception e) {
            call.reject("Could not write the backup file.");
        }
    }

    @PluginMethod
    public void close(PluginCall call) {
        Open f = get(call);
        if (f == null) return;
        synchronized (open) { open.remove(call.getString("id")); }
        try {
            f.out.flush();
            f.out.close();
            Uri renamed = DocumentsContract.renameDocument(getContext().getContentResolver(), f.doc, f.name);
            if (renamed == null) { call.reject("Could not finish the backup file."); return; }
            call.resolve();
        } catch (Exception e) {
            call.reject("Could not finish the backup file.");
        }
    }

    @PluginMethod
    public void abort(PluginCall call) {
        String id = call.getString("id");
        Open f;
        synchronized (open) { f = id == null ? null : open.remove(id); }
        if (f != null) {
            try { f.out.close(); } catch (Exception ignored) {}
            try { DocumentsContract.deleteDocument(getContext().getContentResolver(), f.doc); } catch (Exception ignored) {}
        }
        call.resolve();
    }

    @PluginMethod
    public void list(PluginCall call) {
        Uri tree = tree();
        JSArray names = new JSArray();
        if (tree != null) {
            try {
                for (String n : children(tree).keySet()) if (NAME.matcher(n).matches()) names.put(n);
            } catch (Exception ignored) {}
        }
        JSObject ret = new JSObject();
        ret.put("names", names);
        call.resolve(ret);
    }

    @PluginMethod
    public void remove(PluginCall call) {
        String name = checkName(call);
        if (name == null) return;
        Uri tree = tree();
        if (tree == null) { call.reject("Choose a backup folder first."); return; }
        try {
            Uri doc = children(tree).get(name);
            if (doc != null) DocumentsContract.deleteDocument(getContext().getContentResolver(), doc);
            call.resolve();
        } catch (Exception e) {
            call.reject("Could not remove the backup file.");
        }
    }
}
