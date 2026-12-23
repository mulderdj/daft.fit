package fit.daft.desktop

import fit.daft.ai.bridge.AiEndpoint
import fit.daft.ai.bridge.AiGate
import fit.daft.ai.bridge.AiSocketBridge
import fit.daft.ai.coach.CoachContract
import fit.daft.ai.coach.CoachToolDispatcher
import fit.daft.ai.coach.RoomCoachSource
import fit.daft.app.shared.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * In-process coroutine timer for background sync and backups while the desktop app runs
 * (Desktop has no OS job scheduler hook). Runs once shortly after start, then every N hours.
 */
class DesktopBackgroundTimer(
    private val container: AppContainer,
    private val firstDelayMs: Long = 60_000L,
    private val reminderFirstDelayMs: Long = 30_000L,
) {
    private var job: Job? = null

    private var reminderJob: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            delay(firstDelayMs)
            while (isActive) {
                // "timer" runs every job except the reminder, which has its own minute tick below.
                runCatching { container.runBackgroundJobs(reason = "timer") }
                // Counted per minute, so a shorter interval chosen meanwhile counts at once.
                var minutes = 0
                while (minutes < 60 * (container.rider.value?.backgroundSettings?.getSettings()?.everyH ?: 3).coerceIn(1, 24)) {
                    delay(60_000L)
                    minutes++
                }
            }
        }
        // The workout reminder, checked each minute like the web app (told once a day per rider).
        reminderJob = scope.launch {
            delay(reminderFirstDelayMs)
            while (isActive) {
                runCatching { container.runBackgroundJobs(reason = "reminder") }
                delay(60_000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        reminderJob?.cancel()
        reminderJob = null
    }
}

/**
 * Local AI coach door (a Unix socket on Linux and macOS, a named pipe on Windows). Each tool call is checked against
 * the grant's scopes by [AiGate] and answered from the active rider's own database only.
 */
object DesktopAiBridge {
    fun create(container: AppContainer, services: DesktopPlatformServices): AiSocketBridge {
        val gate = AiGate(
            grants = services.aiGrants,
            ask = { tool, args, scopes, rider ->
                val scope = container.rider.value
                if (scope == null || scope.riderId != rider) {
                    CoachContract.refusalJson("unavailable", "That athlete is not open in DAFT.fit right now")
                } else {
                    val source = RoomCoachSource(scope.store, scope::todayIso, services::nowMs)
                    CoachToolDispatcher(source).call(tool, args, scopes)
                }
            },
        )
        val dataDir = services.dataDir.toPath()
        runCatching { DesktopAiBridge::class.java.getResourceAsStream("/daft-mcp.mjs")?.use { AiEndpoint.installMcp(dataDir, it.readBytes()) } }
        return AiSocketBridge(dataDir = dataDir, gate = gate)
    }
}
