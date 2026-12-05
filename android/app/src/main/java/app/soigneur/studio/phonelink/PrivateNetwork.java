package app.soigneur.studio.phonelink;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Which addresses the phone serves on: private IPv4 only (Wi-Fi, hotspot),
 * the same rule as isPrivateIPv4 in pairing-v2.ts and the computer's pinning.
 * Pure Java: unit-tested on the JVM.
 */
public final class PrivateNetwork {
    private PrivateNetwork() {}

    /** 10/8, 172.16/12, 192.168/16; dotted quad, no leading zeros. */
    public static boolean isPrivateIPv4(String ip) {
        if (ip == null) return false;
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return false;
            for (int j = 0; j < p.length(); j++) if (p.charAt(j) < '0' || p.charAt(j) > '9') return false;
            if (p.length() > 1 && p.charAt(0) == '0') return false;
            o[i] = Integer.parseInt(p);
            if (o[i] > 255) return false;
        }
        return o[0] == 10 || (o[0] == 172 && o[1] >= 16 && o[1] <= 31) || (o[0] == 192 && o[1] == 168);
    }

    /** This phone's private IPv4 addresses on interfaces that are up (not loopback, not a VPN tunnel). */
    public static List<String> hosts() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || ni.isPointToPoint() || ni.isVirtual()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && isPrivateIPv4(a.getHostAddress()) && !out.contains(a.getHostAddress())) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (SocketException e) {
            // no interfaces: no hosts
        }
        return out;
    }
}
