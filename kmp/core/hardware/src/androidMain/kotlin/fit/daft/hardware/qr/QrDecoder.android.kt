package fit.daft.hardware.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

actual object QrDecoder {
    actual fun decodeArgb(width: Int, height: Int, argb: IntArray): String? {
        if (width <= 0 || height <= 0 || argb.size < width * height) return null
        return runCatching {
            val source = RGBLuminanceSource(width, height, argb)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            QRCodeReader().decode(bitmap).text
        }.getOrNull()
    }

    actual fun decodeLuminance(width: Int, height: Int, luminance: ByteArray): String? {
        if (width <= 0 || height <= 0 || luminance.size < width * height) return null
        return runCatching {
            val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            QRCodeReader().decode(bitmap).text
        }.getOrNull()
    }
}
