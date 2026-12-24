package fit.daft.hardware.wake

import java.io.File

/**
 * Desktop idle inhibitor: uses `systemd-inhibit` on Linux when present and
 * degrades cleanly to a safe no-op in headless/containerized environments.
 */
class DesktopWakeLock : PlatformWakeLock {
    @Volatile
    private var proc: Process? = null

    private fun findInhibit(): String? {
        val path = System.getenv("PATH").orEmpty()
        for (dir in path.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val f = File(dir, "systemd-inhibit")
            if (f.isFile && f.canExecute()) return f.absolutePath
        }
        return null
    }

    override fun isSupported(): Boolean =
        findInhibit() != null && !System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank()

    override fun acquire() {
        if (proc?.isAlive == true) return
        if (!isSupported()) return
        val bin = findInhibit() ?: return
        runCatching {
            proc = ProcessBuilder(
                bin,
                "--what=idle:sleep",
                "--who=DAFT.fit",
                "--why=Recording workout",
                "sleep",
                "86400",
            ).start()
        }
    }

    override fun release() {
        val p = proc
        proc = null
        runCatching { p?.destroy() }
    }
}

actual object PlatformWakeLocks {
    actual fun create(): PlatformWakeLock = DesktopWakeLock()
}
