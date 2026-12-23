package fit.daft.app

import android.net.Network
import android.net.ConnectivityManager
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import fit.daft.app.shared.DaftApp
import kotlinx.coroutines.launch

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
            DaftApp(
                container = app.container,
                onStatus = ::toast,
            )
        }
        if (savedInstanceState == null) {
            handleIncoming(intent)
            requestSensorPermissions()
            if (app.consumeLegacyNotice()) {
                toast("Data from the previous DAFT.fit version was found. Restore it from a backup file in Settings.")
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
                val picked = app.services.readUri(action.uri, action.nameHint) ?: return@launch toast("Could not read that file")
                if (!IncomingIntentRouter.isSupportedFileName(picked.name)) return@launch toast("Unsupported file: ${picked.name}")
                app.container.importFile(picked.name, picked.bytes)
                    .onSuccess(::toast)
                    .onFailure { toast(it.message ?: "Import failed") }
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

    private fun toast(message: String) {
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }
}
