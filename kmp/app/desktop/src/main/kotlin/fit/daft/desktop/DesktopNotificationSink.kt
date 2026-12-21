package fit.daft.desktop

import fit.daft.sync.background.NotificationSink
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.SystemNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage

/**
 * Desktop notifications for the background jobs. With a system tray, a tray balloon (a click on it
 * opens the target through [onOpen], in-app pages only); headless or without a tray, the notice
 * only goes to [recent], a short in-app queue. Never throws.
 */
class DesktopNotificationSink(
    private val onOpen: (String?) -> Unit = {},
    private val trayAvailable: () -> Boolean = { !GraphicsEnvironment.isHeadless() && runCatching { SystemTray.isSupported() }.getOrDefault(false) },
) : NotificationSink {
    private val _recent = MutableStateFlow<List<SystemNotification>>(emptyList())

    /** The latest notices, newest last (also when no tray could show them). */
    val recent: StateFlow<List<SystemNotification>> = _recent.asStateFlow()

    @Volatile
    private var icon: TrayIcon? = null

    @Volatile
    private var lastOpen: String? = null

    override fun permission(): NotifyPermission = if (trayAvailable()) NotifyPermission.GRANTED else NotifyPermission.UNSUPPORTED

    override suspend fun show(notification: SystemNotification): Boolean {
        _recent.value = (_recent.value.filterNot { it.kind == notification.kind && it.tag == notification.tag } + notification).takeLast(MAX_RECENT)
        if (!trayAvailable()) return false
        return runCatching {
            val tray = trayIcon() ?: return false
            lastOpen = notification.open
            tray.displayMessage(notification.title, notification.body, TrayIcon.MessageType.INFO)
            true
        }.getOrDefault(false)
    }

    /** Removes the tray icon (on app exit). */
    fun close() {
        icon?.let { runCatching { SystemTray.getSystemTray().remove(it) } }
        icon = null
    }

    @Synchronized
    private fun trayIcon(): TrayIcon? {
        icon?.let { return it }
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).apply {
            createGraphics().run {
                color = java.awt.Color(0xFF, 0x5A, 0x1F)
                fillOval(1, 1, 14, 14)
                dispose()
            }
        }
        val created = TrayIcon(image, "DAFT.fit").apply {
            isImageAutoSize = true
            addActionListener { onOpen(lastOpen) }
        }
        SystemTray.getSystemTray().add(created)
        icon = created
        return created
    }

    companion object {
        const val MAX_RECENT: Int = 20
    }
}
