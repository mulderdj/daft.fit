package fit.daft.sync.phonelink

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import fit.daft.protocol.PairingV2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

class PhoneLinkStartException(
    val code: String, // "no-network" | "local-network-denied" | "local-network-undeclared" | "unavailable"
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Android implementation of [NativePhoneLink] backed by [KeystoreIdentity],
 * [PrivateNetwork], [LocalNetworkAccess], and [PhoneLinkServer].
 */
class AndroidPhoneLinkHost(
    private val context: Context,
    private val maxFrameBytes: Int = PairingV2.PAIRING_V2_MAX_FRAME_BYTES + 256,
) : NativePhoneLink {
    private val openListeners = CopyOnWriteArrayList<(String, String) -> Unit>()
    private val messageListeners = CopyOnWriteArrayList<(String, String) -> Unit>()
    private val closeListeners = CopyOnWriteArrayList<(String, Int, String) -> Unit>()
    private var server: PhoneLinkServer? = null

    fun localNetworkNeed(): LocalNetworkAccess.Need {
        val pm = context.packageManager
        val pkg = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val granted = ContextCompat.checkSelfPermission(context, LocalNetworkAccess.PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
        return LocalNetworkAccess.need(
            deviceSdk = Build.VERSION.SDK_INT,
            targetSdk = context.applicationInfo.targetSdkVersion,
            requestedPermissions = pkg.requestedPermissions,
            granted = granted,
        )
    }

    @Suppress("DEPRECATION")
    private fun vpnInterfaceNames(): Set<String> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptySet()
        val out = LinkedHashSet<String>()
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val lp = cm.getLinkProperties(net) ?: continue
            lp.interfaceName?.let { out.add(it) }
        }
        return out
    }

    override suspend fun start(port: Int, awake: Boolean, ask: Boolean): StartedPhoneLink =
        withContext(Dispatchers.IO) {
            val need = localNetworkNeed()
            when (need) {
                LocalNetworkAccess.Need.UNDECLARED ->
                    throw PhoneLinkStartException(
                        "local-network-undeclared",
                        "Missing ACCESS_LOCAL_NETWORK permission in manifest",
                    )
                LocalNetworkAccess.Need.ASK ->
                    throw PhoneLinkStartException(
                        "local-network-denied",
                        "Local network permission has not been granted",
                    )
                LocalNetworkAccess.Need.NOTHING -> Unit
            }

            val hosts = PrivateNetwork.hosts(vpnInterfaceNames())
            if (hosts.isEmpty()) {
                throw PhoneLinkStartException("no-network", "No private Wi-Fi, hotspot, or Tailscale address found")
            }

            val identity = KeystoreIdentity.load()
            val policy = PhoneLinkServer.Policy.privateLan(hosts.toSet())
            val listener = object : PhoneLinkServer.Listener {
                override fun onOpen(id: String, remote: String) {
                    openListeners.forEach { it(id, remote) }
                }

                override fun onMessage(id: String, text: String) {
                    messageListeners.forEach { it(id, text) }
                }

                override fun onClose(id: String, code: Int, reason: String) {
                    closeListeners.forEach { it(id, code, reason) }
                }
            }

            server?.stop()
            val srv = PhoneLinkServer(
                tls = identity.serverContext(),
                requestedPort = port,
                maxFrameBytes = maxFrameBytes,
                policy = policy,
                listener = listener,
            )
            val boundPort = srv.start()
            server = srv
            StartedPhoneLink(
                hosts = hosts,
                port = boundPort,
                fingerprintBase64Url = identity.fingerprintBase64Url(),
            )
        }

    override suspend fun send(connectionId: String, data: String): Boolean =
        withContext(Dispatchers.IO) { server?.send(connectionId, data) == true }

    override suspend fun disconnect(connectionId: String) {
        withContext(Dispatchers.IO) { server?.disconnect(connectionId) }
    }

    override suspend fun stop() {
        withContext(Dispatchers.IO) {
            server?.stop()
            server = null
        }
    }

    override fun onOpen(listener: (String, String) -> Unit): () -> Unit {
        openListeners.add(listener)
        return { openListeners.remove(listener) }
    }

    override fun onMessage(listener: (String, String) -> Unit): () -> Unit {
        messageListeners.add(listener)
        return { messageListeners.remove(listener) }
    }

    override fun onClose(listener: (String, Int, String) -> Unit): () -> Unit {
        closeListeners.add(listener)
        return { closeListeners.remove(listener) }
    }
}
