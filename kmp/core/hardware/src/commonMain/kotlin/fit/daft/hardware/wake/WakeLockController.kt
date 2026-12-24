package fit.daft.hardware.wake

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Platform wake-lock / idle inhibitor hook.
 */
interface PlatformWakeLock {
    fun isSupported(): Boolean
    fun acquire()
    fun release()
}

expect object PlatformWakeLocks {
    fun create(): PlatformWakeLock
}

/**
 * Pure-Kotlin port of `src/lock.js`: multi-reason reference-counted wake lock.
 */
class WakeLockController(
    private val platformLock: PlatformWakeLock,
) {
    private val holds = LinkedHashSet<String>()
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    fun isHeld(): Boolean = holds.isNotEmpty()

    fun hold(reason: String) {
        if (reason.isBlank()) return
        val wasEmpty = holds.isEmpty()
        holds.add(reason)
        if (wasEmpty) {
            _active.value = true
            runCatching { platformLock.acquire() }
        }
    }

    fun release(reason: String) {
        holds.remove(reason)
        if (holds.isEmpty() && _active.value) {
            _active.value = false
            runCatching { platformLock.release() }
        }
    }

    fun onWatchStatus(status: String) {
        if (status == "started" || status == "paused") {
            hold("ride")
        } else {
            release("ride")
        }
    }

    fun destroy() {
        holds.clear()
        if (_active.value) {
            _active.value = false
            runCatching { platformLock.release() }
        }
    }
}
