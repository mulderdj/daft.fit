package app.soigneur.studio.phonelink;

/**
 * Android 17 (API 37) local network protection: an app that targets 37 needs
 * ACCESS_LOCAL_NETWORK, granted at runtime, for LAN sockets in and out. Below
 * API 37 (or targeting below 37) INTERNET is enough, and the permission must
 * not be requested at all. Pure Java: unit-tested on the JVM.
 */
public final class LocalNetworkAccess {
    public static final String PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK";
    public static final int SINCE_SDK = 37;

    /** What start() has to do before it may open a server socket. */
    public enum Need { NOTHING, UNDECLARED, ASK }

    private LocalNetworkAccess() {}

    public static boolean enforced(int deviceSdk, int targetSdk) {
        return deviceSdk >= SINCE_SDK && targetSdk >= SINCE_SDK;
    }

    public static boolean declared(String[] requestedPermissions) {
        if (requestedPermissions == null) return false;
        for (String p : requestedPermissions) if (PERMISSION.equals(p)) return true;
        return false;
    }

    /**
     * NOTHING: go ahead. UNDECLARED: this build can't ask (the manifest lacks
     * the permission), say so. ASK: ask the rider, unless already granted.
     */
    public static Need need(int deviceSdk, int targetSdk, String[] requestedPermissions, boolean granted) {
        if (!enforced(deviceSdk, targetSdk)) return Need.NOTHING;
        if (!declared(requestedPermissions)) return Need.UNDECLARED;
        return granted ? Need.NOTHING : Need.ASK;
    }
}
