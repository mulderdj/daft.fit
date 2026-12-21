package fit.daft.app

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Suspend wrappers over Activity Result APIs, registered once per [ComponentActivity] in onCreate.
 * One picker runs at a time; a call with no attached activity returns null (e.g. from a worker).
 */
class ActivityBridge(activity: ComponentActivity) {
    private val mutex = Mutex()
    private var pendingUri: CompletableDeferred<Uri?>? = null
    private var pendingGranted: CompletableDeferred<Boolean>? = null

    private val openDocument: ActivityResultLauncher<Array<String>> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { complete(it) }
    private val createDocument: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { complete(it) }
    private val openTree: ActivityResultLauncher<Uri?> =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { complete(it) }
    private val getImage: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.GetContent()) { complete(it) }
    private val requestPermission: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pendingGranted?.complete(granted)
            pendingGranted = null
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

    suspend fun pickImage(): Uri? = awaitUri { getImage.launch("image/*") }

    suspend fun requestPermission(permission: String): Boolean = mutex.withLock {
        val d = CompletableDeferred<Boolean>()
        pendingGranted = d
        runCatching { requestPermission.launch(permission) }.onFailure { d.complete(false) }
        d.await()
    }

    fun cancelPending() {
        complete(null)
        pendingGranted?.complete(false)
        pendingGranted = null
    }
}
