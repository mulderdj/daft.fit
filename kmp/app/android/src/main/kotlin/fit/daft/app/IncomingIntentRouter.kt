package fit.daft.app

import android.content.Intent
import android.net.Uri
import android.os.Build

/** What an incoming Intent asks the app to do. */
sealed interface IncomingAction {
    /** A `daftfit://` link: shown as a preview only, never acted on by itself. */
    data class DeepLink(val raw: String) : IncomingAction

    /** A `.fit/.gpx/.tcx/.zwo/.erg/.mrc` file opened or shared into the app. */
    data class ImportFile(val uri: Uri, val nameHint: String?) : IncomingAction

    /** A tap on one of the app's notifications: opens an in-app page, nothing else. */
    data class OpenTarget(val open: String?) : IncomingAction
}

object IncomingIntentRouter {
    const val SCHEME: String = "daftfit"
    private val FILE_EXT = setOf("fit", "gpx", "tcx", "zwo", "erg", "mrc")

    fun route(intent: Intent?): IncomingAction? {
        if (intent == null) return null
        return when (intent.action) {
            AndroidNotificationSink.ACTION_OPEN -> IncomingAction.OpenTarget(intent.getStringExtra(AndroidNotificationSink.EXTRA_OPEN))
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return null
                when {
                    data.scheme.equals(SCHEME, ignoreCase = true) -> IncomingAction.DeepLink(data.toString())
                    data.scheme == "content" || data.scheme == "file" -> IncomingAction.ImportFile(data, data.lastPathSegment)
                    else -> null
                }
            }
            Intent.ACTION_SEND -> {
                val stream = streamOf(intent) ?: return null
                IncomingAction.ImportFile(stream, stream.lastPathSegment)
            }
            else -> null
        }
    }

    fun isSupportedFileName(name: String?): Boolean {
        val n = name?.lowercase() ?: return false
        return n.substringAfterLast('.', "") in FILE_EXT || n.endsWith(".fit.gz")
    }

    @Suppress("DEPRECATION")
    private fun streamOf(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
}
