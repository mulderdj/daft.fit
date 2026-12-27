package fit.daft.hardware.wake

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import java.io.File
import java.util.concurrent.CountDownLatch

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

/**
 * Windows: keeps the computer and its screen on. The request belongs to the thread that made it,
 * so one thread makes it and waits until [release].
 */
class WindowsWakeLock : PlatformWakeLock {
    private var held: CountDownLatch? = null

    /** Whether Windows took the last request; known once [acquire] returns. */
    @Volatile
    var active: Boolean = false
        private set

    override fun isSupported(): Boolean = true

    @Synchronized
    override fun acquire() {
        if (held != null) return
        val until = CountDownLatch(1)
        val asked = CountDownLatch(1)
        held = until
        Thread({
            try {
                active = runCatching {
                    Kernel32.INSTANCE.SetThreadExecutionState(WinBase.ES_CONTINUOUS or WinBase.ES_SYSTEM_REQUIRED or WinBase.ES_DISPLAY_REQUIRED) != 0
                }.getOrDefault(false)
            } finally {
                asked.countDown()
            }
            until.await()
            runCatching { Kernel32.INSTANCE.SetThreadExecutionState(WinBase.ES_CONTINUOUS) }
            active = false
        }, "daft-wake-lock").apply { isDaemon = true }.start()
        asked.await()
    }

    @Synchronized
    override fun release() {
        held?.countDown()
        held = null
    }
}

actual object PlatformWakeLocks {
    actual fun create(): PlatformWakeLock =
        if (System.getProperty("os.name").orEmpty().startsWith("Windows")) WindowsWakeLock() else DesktopWakeLock()
}
