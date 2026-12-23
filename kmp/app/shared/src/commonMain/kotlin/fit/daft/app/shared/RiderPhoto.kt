package fit.daft.app.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Athlete photos: square, [SIZE_PX] wide, kept as a data URL with the web app's rules (src/avatar.js). */
@OptIn(ExperimentalEncodingApi::class)
object RiderPhoto {
    const val SIZE_PX: Int = 128
    private const val MAX_LENGTH = 48_000
    private val FORMAT = Regex("^data:image/(jpeg|png|webp);base64,[A-Za-z0-9+/=]+$")

    fun isValid(url: String?): Boolean = url != null && url.length <= MAX_LENGTH && FORMAT.matches(url)

    /** The photo as a JPEG data URL, at the best quality that fits; [encode] gets a quality of 0-100. */
    fun toDataUrl(encode: (quality: Int) -> ByteArray?): String? =
        listOf(82, 68, 54, 40).firstNotNullOfOrNull { q ->
            encode(q)?.let { "data:image/jpeg;base64," + Base64.encode(it) }?.takeIf(::isValid)
        }

    internal fun bitmap(url: String?): ImageBitmap? {
        if (url == null || !isValid(url)) return null
        return runCatching { Base64.decode(url.substringAfter("base64,")).decodeToImageBitmap() }.getOrNull()
    }
}

@Composable
internal fun rememberRiderPhoto(url: String?): ImageBitmap? = remember(url) { RiderPhoto.bitmap(url) }
