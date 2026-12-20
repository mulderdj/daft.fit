package fit.daft.hardware.qr

/**
 * Pure frame representation for QR decoding (CameraX/webcam wiring stays in UI slices).
 */
data class QrImageFrame(
    val width: Int,
    val height: Int,
    val argb: IntArray? = null,
    val luminance: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is QrImageFrame &&
            width == other.width &&
            height == other.height &&
            ((argb == null && other.argb == null) || (argb != null && other.argb != null && argb.contentEquals(other.argb))) &&
            ((luminance == null && other.luminance == null) || (luminance != null && other.luminance != null && luminance.contentEquals(other.luminance)))

    override fun hashCode(): Int = 31 * width + height
}

expect object QrDecoder {
    fun decodeArgb(width: Int, height: Int, argb: IntArray): String?
    fun decodeLuminance(width: Int, height: Int, luminance: ByteArray): String?
}
