package fit.daft.app

import fit.daft.ui.designsystem.DaftThemeMode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.SystemBarStyle
import fit.daft.ui.designsystem.i18n.DaftStrings
import android.net.Network
import android.net.ConnectivityManager
import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import fit.daft.app.shared.DaftApp
import kotlinx.coroutines.launch
import fit.daft.ui.designsystem.DaftBackActions
import fit.daft.ui.designsystem.LocalDaftBack

/**
 * The single Android activity: hosts the shared [DaftApp] and routes incoming intents.
 * `daftfit://` links only open a preview; `.fit/.gpx/.tcx/.zwo` files are imported.
 */
class MainActivity : ComponentActivity() {
    private lateinit var bridge: ActivityBridge
    private val app: DaftApplication get() = application as DaftApplication

    private val askRuntimePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        bridge = ActivityBridge(this)
        app.services.bridge = bridge
        setContent {
            val theme by app.container.theme.collectAsState()
            val dark = when (theme.mode) {
                DaftThemeMode.DARK -> true
                DaftThemeMode.SYSTEM -> isSystemInDarkTheme()
                else -> false
            }
            // the clock, battery and buttons follow the app's colours, not the phone's
            LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, 0x66000000)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            val back = remember { DaftBackActions() }
            BackHandler(enabled = back.canGoBack) { back.goBack() }
            CompositionLocalProvider(LocalDaftBack provides back) { DaftApp(container = app.container) }
        }
        if (savedInstanceState == null) {
            handleIncoming(intent)
            requestSensorPermissions()
            if (app.consumeLegacyNotice()) {
                app.container.say(tr("kmp.app.legacyData"))
            }
        }
    }

    /** Paired computers can come in while the app is open; the network may have changed meanwhile. */
    private val onNetwork = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = wakePhoneLink()
    }

    private fun wakePhoneLink() {
        app.container.rider.value?.phoneLink?.wake()
    }

    override fun onStart() {
        super.onStart()
        wakePhoneLink()
        runCatching { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(onNetwork) }
    }

    override fun onStop() {
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(onNetwork) }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    override fun onDestroy() {
        if (app.services.bridge === bridge) app.services.bridge = null
        bridge.cancelPending()
        super.onDestroy()
    }

    internal fun handleIncoming(intent: Intent?) {
        when (val action = IncomingIntentRouter.route(intent)) {
            is IncomingAction.DeepLink -> lifecycleScope.launch { app.container.handleDeepLink(action.raw) }
            is IncomingAction.ImportFile -> lifecycleScope.launch {
                val picked = app.services.readUri(action.uri, action.nameHint) ?: return@launch app.container.say(tr("open.failed"))
                if (!IncomingIntentRouter.isSupportedFileName(picked.name)) return@launch app.container.say(tr("kmp.import.unsupported", mapOf("name" to picked.name)))
                app.container.openFile(picked.name, picked.bytes)
            }
            is IncomingAction.OpenTarget -> app.container.openTarget(action.open)
            null -> Unit
        }
    }

    private fun requestSensorPermissions() {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 31) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = wanted.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) askRuntimePermissions.launch(missing.toTypedArray())
    }

    private fun tr(key: String, params: Map<String, Any?> = emptyMap()): String =
        DaftStrings.t(key, params, app.container.localeController.locale)
}
