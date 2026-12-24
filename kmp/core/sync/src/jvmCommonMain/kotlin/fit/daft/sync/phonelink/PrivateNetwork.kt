package fit.daft.sync.phonelink

import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Collections

/**
 * Determines which private IPv4 (Wi-Fi/hotspot) and Tailscale VPN addresses the
 * phone may serve on — matching `isPrivateIPv4` in `PairingV2` and `PrivateNetwork.java`.
 */
object PrivateNetwork {
    private val TAILNET_REGEX = Regex("^100\\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\\.[0-9]{1,3}\\.[0-9]{1,3}$")

    /** 10/8, 172.16/12, 192.168/16; dotted quad, no leading zeros. */
    fun isPrivateIPv4(ip: String?): Boolean {
        if (ip == null) return false
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val o = IntArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3) return false
            if (p.any { it < '0' || it > '9' }) return false
            if (p.length > 1 && p[0] == '0') return false
            val n = p.toInt()
            if (n > 255) return false
            o[i] = n
        }
        return o[0] == 10 || (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168)
    }

    /** Tailscale: 100.64/10 (valid only on a VPN interface). */
    fun isTailnetIPv4(ip: String?): Boolean {
        if (ip == null || !TAILNET_REGEX.matches(ip)) return false
        val parts = ip.split('.')
        for (i in 2..3) {
            if ((parts[i].length > 1 && parts[i][0] == '0') || parts[i].toInt() > 255) return false
        }
        return true
    }

    /** At most two hosts (what the pairing link holds): with Tailscale, one LAN + one tailnet. */
    internal fun choose(lan: List<String>, tailnet: List<String>): List<String> {
        val out = ArrayList<String>(2)
        val lanLimit = if (tailnet.isEmpty()) 2 else 1
        out.addAll(lan.take(lanLimit))
        if (tailnet.isNotEmpty()) out.add(tailnet.first())
        return out
    }

    fun hosts(vpnInterfaces: Set<String>): List<String> {
        val lan = ArrayList<String>()
        val tailnet = ArrayList<String>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (ni in Collections.list(ifaces)) {
                val vpn = vpnInterfaces.contains(ni.name)
                if (!ni.isUp || ni.isLoopback || (!vpn && (ni.isPointToPoint || ni.isVirtual))) continue
                for (a in Collections.list(ni.inetAddresses)) {
                    if (a !is Inet4Address) continue
                    val ip = a.hostAddress ?: continue
                    if (vpn) {
                        if (isTailnetIPv4(ip) && ip !in tailnet) tailnet.add(ip)
                    } else {
                        if (isPrivateIPv4(ip) && ip !in lan) lan.add(ip)
                    }
                }
            }
        } catch (_: SocketException) {
            // No interfaces available
        }
        return choose(lan, tailnet)
    }
}
