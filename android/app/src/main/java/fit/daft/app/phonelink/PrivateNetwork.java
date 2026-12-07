package fit.daft.app.phonelink;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Which addresses the phone serves on: private IPv4 (Wi-Fi, hotspot)
 * and Tailscale, the same rule as isPrivateIPv4 in pairing-v2.ts and the computer's pinning.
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

    /** Tailscale: 100.64/10. Mobile networks use this range too, so it only counts on a VPN interface. */
    public static boolean isTailnetIPv4(String ip) {
        if (ip == null || !ip.matches("100\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.[0-9]{1,3}\\.[0-9]{1,3}")) return false;
        String[] o = ip.split("\\.");
        for (int i = 2; i < 4; i++) {
            if ((o[i].length() > 1 && o[i].charAt(0) == '0') || Integer.parseInt(o[i]) > 255) return false;
        }
        return true;
    }

    /** At most two, as many as the link holds: with Tailscale, one of each. */
    static List<String> choose(List<String> lan, List<String> tailnet) {
        List<String> out = new ArrayList<>(lan.subList(0, Math.min(lan.size(), tailnet.isEmpty() ? 2 : 1)));
        if (!tailnet.isEmpty()) out.add(tailnet.get(0));
        return out;
    }

    /**
     * The addresses to serve on: Wi-Fi or hotspot, and Tailscale. Other VPNs are left out.
     * @param vpnInterfaces names of the interfaces Android reports as a VPN
     */
    public static List<String> hosts(Set<String> vpnInterfaces) {
        List<String> lan = new ArrayList<>();
        List<String> tailnet = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                boolean vpn = vpnInterfaces.contains(ni.getName());
                if (!ni.isUp() || ni.isLoopback() || (!vpn && (ni.isPointToPoint() || ni.isVirtual()))) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    String ip = a.getHostAddress();
                    if (vpn ? isTailnetIPv4(ip) : isPrivateIPv4(ip)) {
                        List<String> to = vpn ? tailnet : lan;
                        if (!to.contains(ip)) to.add(ip);
                    }
                }
            }
        } catch (SocketException e) {
            // no interfaces: no hosts
        }
        return choose(lan, tailnet);
    }
}
