package fit.daft.app

import fit.daft.ui.designsystem.i18n.DaftStrings
import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import fit.daft.app.shared.AppContainer
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.RideIntent
import fit.daft.hardware.service.RideService
import fit.daft.hardware.service.RideServiceBus
import fit.daft.storage.vault.LegacyCapacitorStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Owns the process-wide [AppContainer]; activities and workers attach to it. */
open class DaftApplication : Application() {
    lateinit var services: AndroidPlatformServices
        private set
    lateinit var container: AppContainer
        private set

    /** True once per install when data from the Capacitor build was found (shown as a one-time notice). */
    @Volatile
    var legacyNoticePending: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        services = createServices()
        container = AppContainer(services)
        services.notifyLocale = { container.localeController.locale }
        checkLegacyCapacitorData()
        container.appScope.launch {
            runCatching { container.boot() }.onFailure { Log.w(TAG, "boot failed: ${it::class.simpleName}") }
        }
        services.onBackgroundSettings = {
            scheduleBackground()
            scheduleReminder()
        }
        // Each rider's own interval and reminder time: planned again whenever the active rider changes.
        container.appScope.launch {
            container.rider.filterNotNull().collect { services.onBackgroundSettings() }
        }
        connectRideService()
    }

    /** Plans the background run at the active rider's interval, or takes it off. */
    private fun scheduleBackground() {
        val bg = container.rider.value?.backgroundSettings?.getSettings() ?: return
        runCatching {
            if (bg.on) DaftBackgroundWorker.schedule(this, bg.everyH) else DaftBackgroundWorker.cancel(this)
        }.onFailure { Log.w(TAG, "background work not scheduled: ${it::class.simpleName}") }
    }

    /** Schedules the active rider's workout reminder at their reminder time (next occurrence). */
    fun scheduleReminder() {
        val rider = container.rider.value ?: return
        runCatching {
            DaftBackgroundWorker.scheduleReminder(this, rider.riderId, rider.notifyStore.settings().reminderAt)
        }.onFailure { Log.w(TAG, "reminder not scheduled: ${it::class.simpleName}") }
    }

    /** Platform services; host unit tests override this to swap the SQLite driver and sealer. */
    protected open fun createServices(): AndroidPlatformServices = AndroidPlatformServices(this)

    private fun checkLegacyCapacitorData() {
        val vault = services.vaultStorage
        if (vault.getItem(LEGACY_CHECKED_KEY) != null) return
        val found = runCatching { LegacyCapacitorStorage.readAll(this).isNotEmpty() }.getOrDefault(false)
        vault.setItem(LEGACY_CHECKED_KEY, if (found) "found" else "none")
        legacyNoticePending = found
    }

    fun consumeLegacyNotice(): Boolean = legacyNoticePending.also { legacyNoticePending = false }

    /** Keeps RideService (connectedDevice|location) in the foreground for exactly as long as a ride records. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun connectRideService() {
        val scope = container.appScope
        scope.launch {
            container.rider.filterNotNull()
                .flatMapLatest { it.ride.state }
                .distinctUntilChanged { a, b -> a.watchStatus == b.watchStatus && a.elapsedSec == b.elapsedSec }
                .collect { ride ->
                    when (ride.watchStatus) {
                        TimerStatus.STARTED, TimerStatus.PAUSED -> {
                            if (RideService.current == null) startRideService()
                            RideService.current?.update(
                                elapsedSec = ride.elapsedSec.toLong(),
                                watts = ride.power?.roundToInt() ?: -1,
                                bpm = ride.heartRate?.roundToInt() ?: -1,
                                isPaused = ride.watchStatus == TimerStatus.PAUSED,
                            )
                        }
                        TimerStatus.STOPPED, TimerStatus.DONE -> stopService(Intent(this@DaftApplication, RideService::class.java))
                    }
                }
        }
        scope.launch {
            RideServiceBus.actions.collect { action ->
                val ride = container.rider.value?.ride ?: return@collect
                when (action) {
                    "pause" -> ride.dispatch(RideIntent.Pause)
                    "resume" -> ride.dispatch(RideIntent.Resume)
                    "lap" -> ride.dispatch(RideIntent.Lap)
                }
            }
        }
    }

    private fun startRideService() {
        val intent = Intent(this, RideService::class.java).setAction(RideService.ACTION_START)
        container.rider.value?.let { rider ->
            for (k in listOf("title", "channel", "pause", "resume", "lap", "paused")) {
                intent.putExtra(k, DaftStrings.t("rideSvc.$k", emptyMap(), rider.localeController.locale))
            }
            for ((k, key) in listOf("time" to "analysis.time", "power" to "ride.power", "heartRate" to "sensor.hr")) {
                intent.putExtra(k, DaftStrings.t(key, emptyMap(), rider.localeController.locale))
            }
        }
        runCatching { ContextCompat.startForegroundService(this, intent) }
            .onFailure { Log.w(TAG, "ride service not started: ${it::class.simpleName}") }
    }

    companion object {
        private const val TAG = "DaftApplication"
        const val LEGACY_CHECKED_KEY: String = "daftfit:legacy-capacitor:checked.v1"
    }
}
