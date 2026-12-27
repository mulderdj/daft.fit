package fit.daft.app

import android.content.Intent
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.PermissionController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Suspend wrappers over Activity Result APIs, registered once per [ComponentActivity] in onCreate.
 * One picker runs at a time; a call with no attached activity returns null (e.g. from a worker).
 */
class ActivityBridge(private val activity: ComponentActivity) {
    private val mutex = Mutex()
    private var pendingUri: CompletableDeferred<Uri?>? = null
    private var pendingGranted: CompletableDeferred<Boolean>? = null
    private var pendingScan: CompletableDeferred<QrScan>? = null

    private val openDocument: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { complete(it) }
    private val createDocument: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { complete(it) }
    private val openTree: ActivityResultLauncher<Uri?> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { complete(it) }
    private val getImage: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.GetContent()) { complete(it) }
    private var pendingUris: CompletableDeferred<List<Uri>>? = null
    private val getImages: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { completeUris(it) }
    private val openDocuments: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { completeUris(it) }
    private val requestPermission: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pendingGranted?.complete(granted)
            pendingGranted = null
        }

    private var pendingHealth: CompletableDeferred<Set<String>>? = null
    private val requestHealth: ActivityResultLauncher<Set<String>> =
        activity.registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { completeHealth(it) }

    private fun completeHealth(granted: Set<String>) {
        pendingHealth?.complete(granted)
        pendingHealth = null
    }

    /** Health Connect's own screen; which of [permissions] the rider allowed. */
    suspend fun requestHealth(permissions: Set<String>): Set<String> = mutex.withLock {
        val d = CompletableDeferred<Set<String>>()
        pendingHealth = d
        runCatching { requestHealth.launch(permissions) }.onFailure { completeHealth(emptySet()) }
        d.await()
    }

    private val scanQr: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { completeScan(QrScanActivity.resultOf(it.resultCode, it.data)) }

    private fun completeScan(scan: QrScan) {
        pendingScan?.complete(scan)
        pendingScan = null
    }

    /** The camera, looking for a QR code. */
    suspend fun scanQr(help: String, pictureLabel: String): QrScan = mutex.withLock {
        val d = CompletableDeferred<QrScan>()
        pendingScan = d
        runCatching { scanQr.launch(QrScanActivity.intent(activity, help, pictureLabel)) }.onFailure { completeScan(QrScan.Picture) }
        d.await()
    }

    private fun complete(uri: Uri?) {
        pendingUri?.complete(uri)
        pendingUri = null
    }

    private suspend fun awaitUri(launch: () -> Unit): Uri? = mutex.withLock {
        val d = CompletableDeferred<Uri?>()
        pendingUri = d
        runCatching { launch() }.onFailure { complete(null) }
        d.await()
    }

    suspend fun openDocument(mimeTypes: Array<String>): Uri? = awaitUri { openDocument.launch(mimeTypes) }

    suspend fun createDocument(name: String): Uri? = awaitUri { createDocument.launch(name) }

    suspend fun openDocumentTree(): Uri? = awaitUri { openTree.launch(null) }

    private fun completeUris(uris: List<Uri>) {
        pendingUris?.complete(uris)
        pendingUris = null
    }

    private suspend fun awaitUris(launch: () -> Unit): List<Uri> = mutex.withLock {
        val d = CompletableDeferred<List<Uri>>()
        pendingUris = d
        runCatching { launch() }.onFailure { completeUris(emptyList()) }
        d.await()
    }

    suspend fun pickImages(): List<Uri> = awaitUris { getImages.launch("image/*") }

    suspend fun openDocuments(mimeTypes: Array<String>): List<Uri> = awaitUris { openDocuments.launch(mimeTypes) }

    suspend fun pickImage(): Uri? = awaitUri { getImage.launch("image/*") }

    suspend fun requestPermission(permission: String): Boolean = mutex.withLock {
        val d = CompletableDeferred<Boolean>()
        pendingGranted = d
        runCatching { requestPermission.launch(permission) }.onFailure { d.complete(false) }
        d.await()
    }

    /** Without the status and navigation bars; a swipe from the edge shows them for a moment. */
    fun setFullScreen(on: Boolean) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (on) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
    }

    fun cancelPending() {
        complete(null)
        completeScan(QrScan.Cancelled)
        completeHealth(emptySet())
        pendingGranted?.complete(false)
        pendingGranted = null
    }
}
