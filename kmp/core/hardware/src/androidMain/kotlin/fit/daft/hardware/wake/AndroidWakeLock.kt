package fit.daft.hardware.wake

import android.content.Context
import android.os.PowerManager

class AndroidWakeLock(
    private val context: Context? = null,
) : PlatformWakeLock {
    private var lock: PowerManager.WakeLock? = null

    override fun isSupported(): Boolean =
        context?.getSystemService(Context.POWER_SERVICE) is PowerManager

    override fun acquire() {
        val pm = context?.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = lock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "daftfit:wakelock").apply {
            setReferenceCounted(false)
            lock = this
        }
        if (!wl.isHeld) {
            wl.acquire(MAX_HOLD_MS)
        }
    }

    override fun release() {
        val wl = lock ?: return
        if (wl.isHeld) runCatching { wl.release() }
    }

    companion object {
        private const val MAX_HOLD_MS = 24L * 60 * 60 * 1000
    }
}

actual object PlatformWakeLocks {
    @Volatile
    var appContext: Context? = null

    actual fun create(): PlatformWakeLock = AndroidWakeLock(appContext)
}
