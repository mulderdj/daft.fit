package fit.daft.app.phonelink;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.view.WindowManager;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * "Connect a computer" (Phase 3): the phone serves WSS on its Wi-Fi or
 * hotspot address with its Keystore certificate, and passes each frame,
 * untouched, between the computer and the page (src/daft-backend/phone-host.js,
 * which runs pairing v2 and the read-only sync). See PhoneLinkServer.
 *
 *   start({port?, awake?}) -> {hosts, port, fingerprint}
 *                                            port 0: any free one; rejects: no-network,
 *                                            local-network-denied,
 *                                            local-network-undeclared, failed
 *   send({id, data}) -> {sent}
 *   disconnect({id}), stop(), awake({on})
 *   events: open {id, remote}, message {id, data}, close {id, code, reason}
 *
 * Android 17 (API 37): LAN sockets need ACCESS_LOCAL_NETWORK when the app
 * targets 37; asked only there (LocalNetworkAccess), never below.
 * Revoking it in Settings ends the app's process, and with it the server.
 */
@CapacitorPlugin(
    name = "PhoneLink",
    permissions = {
        @Permission(alias = PhoneLinkPlugin.LOCAL_NETWORK, strings = { LocalNetworkAccess.PERMISSION })
    }
)
public class PhoneLinkPlugin extends Plugin {
    static final String LOCAL_NETWORK = "localNetwork";
    /** pairing-v2.ts PAIRING_V2_MAX_FRAME_BYTES, plus room for the {seq, ct} envelope */
    static final int MAX_FRAME_BYTES = 4 * 1024 * 1024 + 1024;

    private PhoneLinkServer server;

    private String[] requestedPermissions() {
        try {
            PackageInfo info = getContext().getPackageManager()
                .getPackageInfo(getContext().getPackageName(), PackageManager.GET_PERMISSIONS);
            return info.requestedPermissions;
        } catch (PackageManager.NameNotFoundException e) {
            return new String[0];
        }
    }

    private LocalNetworkAccess.Need localNetworkNeed() {
        boolean granted = LocalNetworkAccess.enforced(Build.VERSION.SDK_INT, getContext().getApplicationInfo().targetSdkVersion)
            && ContextCompat.checkSelfPermission(getContext(), LocalNetworkAccess.PERMISSION) == PackageManager.PERMISSION_GRANTED;
        return LocalNetworkAccess.need(Build.VERSION.SDK_INT, getContext().getApplicationInfo().targetSdkVersion,
            requestedPermissions(), granted);
    }

    @PluginMethod
    public void start(PluginCall call) {
        switch (localNetworkNeed()) {
            case UNDECLARED:
                call.reject("This version of daft.fit can't use the local network on Android 17", "local-network-undeclared");
                return;
            case ASK:
                if (getPermissionState(LOCAL_NETWORK) == PermissionState.DENIED) {
                    // asked before and refused for good: only Settings can change that
                    call.reject("daft.fit isn't allowed to use the local network", "local-network-denied");
                    return;
                }
                requestPermissionForAlias(LOCAL_NETWORK, call, "localNetworkResult");
                return;
            default:
                serve(call);
        }
    }

    @PermissionCallback
    private void localNetworkResult(PluginCall call) {
        if (getPermissionState(LOCAL_NETWORK) == PermissionState.GRANTED) serve(call);
        else call.reject("daft.fit isn't allowed to use the local network", "local-network-denied");
    }

    /** What Android itself calls a VPN; empty when it can't say. */
    private Set<String> vpnInterfaces() {
        Set<String> out = new HashSet<>();
        try {
            ConnectivityManager cm = getContext().getSystemService(ConnectivityManager.class);
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                LinkProperties p = cm.getLinkProperties(n);
                if (c != null && p != null && p.getInterfaceName() != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) out.add(p.getInterfaceName());
            }
        } catch (RuntimeException e) {
            // Wi-Fi and hotspot still work
        }
        return out;
    }

    private synchronized void serve(PluginCall call) {
        stopServer();
        List<String> hosts = PrivateNetwork.hosts(vpnInterfaces());
        if (hosts.isEmpty()) {
            call.reject("Join a Wi-Fi network or turn on the hotspot", "no-network");
            return;
        }
        try {
            KeystoreIdentity id = KeystoreIdentity.load();
            PhoneLinkServer s = new PhoneLinkServer(id.serverContext(), call.getInt("port", 0), MAX_FRAME_BYTES,
                PhoneLinkServer.privateLan(new HashSet<>(hosts)), new PhoneLinkServer.Listener() {
                    @Override public void onOpen(String cid, String remote) {
                        JSObject e = new JSObject();
                        e.put("id", cid);
                        e.put("remote", remote);
                        notifyListeners("open", e);
                    }
                    @Override public void onMessage(String cid, String text) {
                        JSObject e = new JSObject();
                        e.put("id", cid);
                        e.put("data", text);
                        notifyListeners("message", e);
                    }
                    @Override public void onClose(String cid, int code, String reason) {
                        JSObject e = new JSObject();
                        e.put("id", cid);
                        e.put("code", code);
                        e.put("reason", reason);
                        notifyListeners("close", e);
                    }
                });
            int port = s.start();
            server = s;
            keepScreenOn(call.getBoolean("awake", true));
            JSObject res = new JSObject();
            res.put("hosts", new JSArray(hosts));
            res.put("port", port);
            res.put("fingerprint", id.fingerprintBase64Url());
            call.resolve(res);
        } catch (Exception e) {
            stopServer();
            call.reject("Could not start: " + e.getMessage(), "failed", e);
        }
    }

    @PluginMethod
    public void send(PluginCall call) {
        PhoneLinkServer s = server;
        String id = call.getString("id");
        String data = call.getString("data");
        JSObject res = new JSObject();
        res.put("sent", s != null && id != null && data != null && s.send(id, data));
        call.resolve(res);
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        PhoneLinkServer s = server;
        if (s != null) s.disconnect(call.getString("id"));
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        stopServer();
        call.resolve();
    }

    /** keeps the screen on while a computer is copying, not while merely serving */
    @PluginMethod
    public void awake(PluginCall call) {
        keepScreenOn(server != null && Boolean.TRUE.equals(call.getBoolean("on", false)));
        call.resolve();
    }

    @PluginMethod
    public void status(PluginCall call) {
        PhoneLinkServer s = server;
        JSObject res = new JSObject();
        res.put("running", s != null && s.running());
        res.put("connections", s == null ? 0 : s.connections());
        res.put("localNetwork", localNetworkNeed().name().toLowerCase());
        call.resolve(res);
    }

    private synchronized void stopServer() {
        if (server != null) {
            server.stop();
            server = null;
        }
        keepScreenOn(false);
    }

    /**
     * While a code is showing or a computer copies, the screen stays on: once the phone dozes,
     * Android cuts the app's network and the computer's connection just hangs
     * (seen on the OnePlus test phone).
     */
    private void keepScreenOn(boolean on) {
        if (getActivity() == null) return;
        getActivity().runOnUiThread(() -> {
            if (on) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    @Override
    protected void handleOnDestroy() {
        stopServer();
    }
}
