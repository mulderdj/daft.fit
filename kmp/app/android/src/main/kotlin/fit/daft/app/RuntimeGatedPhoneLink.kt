package fit.daft.app

import android.os.Build
import fit.daft.sync.phonelink.AndroidPhoneLinkHost
import fit.daft.sync.phonelink.LocalNetworkAccess
import fit.daft.sync.phonelink.NativePhoneLink
import fit.daft.sync.phonelink.StartedPhoneLink

/**
 * Asks for ACCESS_LOCAL_NETWORK (Android 17 / API 37+) only when the rider starts connecting a
 * computer, never at app start. Below API 37 it is a plain pass-through.
 */
class RuntimeGatedPhoneLink(
    private val host: AndroidPhoneLinkHost,
    private val askPermission: suspend (String) -> Boolean,
) : NativePhoneLink by host {
    override suspend fun start(port: Int, awake: Boolean, ask: Boolean): StartedPhoneLink {
        if (ask && Build.VERSION.SDK_INT >= LocalNetworkAccess.SINCE_SDK && host.localNetworkNeed() == LocalNetworkAccess.Need.ASK) {
            askPermission(LocalNetworkAccess.PERMISSION)
        }
        return host.start(port, awake, ask)
    }
}
