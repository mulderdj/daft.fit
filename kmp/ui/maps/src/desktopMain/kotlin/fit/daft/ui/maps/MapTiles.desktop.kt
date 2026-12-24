package fit.daft.ui.maps

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

internal actual suspend fun loadMapTile(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("User-Agent", "DAFT.fit")
            Image.makeFromEncoded(connection.inputStream.use { it.readBytes() }).toComposeImageBitmap()
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
