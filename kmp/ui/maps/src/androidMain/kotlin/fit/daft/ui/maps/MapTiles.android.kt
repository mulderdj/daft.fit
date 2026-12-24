package fit.daft.ui.maps

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FILES_KEPT = 600

/** In the app's own cache folder, which Android empties when it needs the room. */
private val folder: File by lazy {
    File(System.getProperty("java.io.tmpdir").orEmpty(), "map-tiles").apply {
        mkdirs()
        listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(FILES_KEPT).forEach { it.delete() }
    }
}

internal actual suspend fun loadMapTile(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        // A hash: the address can hold the rider's map key.
        val file = File(folder, MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })
        val stored = file.takeIf { it.isFile }?.readBytes()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (stored != null) return@runCatching stored.asImageBitmap()
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", "DAFT.fit")
            val bytes = connection.inputStream.use { it.readBytes() }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
                val part = File.createTempFile("tile", null, folder)
                part.writeBytes(bytes)
                part.renameTo(file)
            }?.asImageBitmap()
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
