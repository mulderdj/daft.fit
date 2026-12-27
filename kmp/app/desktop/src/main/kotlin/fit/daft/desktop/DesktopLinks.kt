package fit.daft.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER

/**
 * `daftfit://` links on Windows open the installed app: jpackage's installer only knows file types,
 * so the app writes the link type itself, for this user only. Linux and macOS have it in the package.
 */
object DesktopLinks {
    private const val KEY = "Software\\Classes\\daftfit"

    fun register() {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
        // Set by the packaged launcher only, so a development run never takes the links.
        val exe = System.getProperty("jpackage.app-path") ?: return
        runCatching {
            Advapi32Util.registryCreateKey(HKEY_CURRENT_USER, "$KEY\\shell\\open\\command")
            Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, KEY, "", "URL:DAFT.fit link")
            Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, KEY, "URL Protocol", "")
            Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, "$KEY\\shell\\open\\command", "", "\"$exe\" \"%1\"")
        }
    }
}
