package fit.daft.app.shared

import fit.daft.sync.social.PhotoUpload
import kotlin.math.roundToInt

/** A photo made small enough for a circle post, as the web app's photo-shrink.js does. */
object PostPhoto {
    const val LONG_SIDE: Int = 1600
    private const val MAX_BYTES = 400_000
    private val TRIES = listOf(LONG_SIDE to 82, LONG_SIDE to 70, 1280 to 70, 1024 to 65, 800 to 60)

    /** [encode] draws the photo at a size and gives it as a JPEG, so nothing the camera wrote with it goes along. */
    fun shrink(width: Int, height: Int, encode: (w: Int, h: Int, quality: Int) -> ByteArray?): PhotoUpload? =
        TRIES.firstNotNullOfOrNull { (side, quality) ->
            val scale = minOf(1.0, side.toDouble() / maxOf(width, height))
            val w = (width * scale).roundToInt().coerceAtLeast(1)
            val h = (height * scale).roundToInt().coerceAtLeast(1)
            encode(w, h, quality)?.takeIf { it.size <= MAX_BYTES }?.let { PhotoUpload(it, w, h) }
        }
}
