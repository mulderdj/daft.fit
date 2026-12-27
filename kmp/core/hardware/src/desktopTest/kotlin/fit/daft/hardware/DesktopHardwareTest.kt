package fit.daft.hardware

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import fit.daft.hardware.audio.DesktopAudioOutput
import fit.daft.hardware.ble.KableDesktopBleTransport
import fit.daft.hardware.gps.DesktopGpsProvider
import fit.daft.hardware.qr.QrDecoder
import fit.daft.hardware.tts.DesktopTtsEngine
import fit.daft.hardware.wake.DesktopWakeLock
import fit.daft.hardware.wake.PlatformWakeLocks
import fit.daft.hardware.wake.WindowsWakeLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopHardwareTest {

    @Test
    fun desktopHardwareProvidersDegradeCleanlyWhenHeadless() {
        val ble = KableDesktopBleTransport()
        // Just confirm calling isAvailable() never throws even with no adapter/BlueZ daemon
        ble.isAvailable()

        val gps = DesktopGpsProvider()
        assertFalse(gps.isAvailable())

        val audio = DesktopAudioOutput()
        audio.isAvailable()
        audio.stop()

        val tts = DesktopTtsEngine()
        tts.isAvailable()
        tts.voices()
        tts.cancel()

        val wake = DesktopWakeLock()
        wake.isSupported()
        wake.acquire()
        wake.release()
    }

    @Test
    fun windowsKeepsTheComputerAwakeDuringARide() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val wake = PlatformWakeLocks.create() as WindowsWakeLock
        wake.acquire()
        assertTrue(wake.active)
        wake.release()
        wake.acquire()
        assertTrue(wake.active)
        wake.release()
    }

    @Test
    fun zxingQrDecoderRoundTripsPairingUri() {
        val uri = "daftfit://pair?v=2&pk=0123456789abcdef0123456789abcdef&host=192.168.1.42:8443"
        val matrix = QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 256, 256)
        val argb = IntArray(matrix.width * matrix.height)
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                argb[y * matrix.width + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        val decoded = QrDecoder.decodeArgb(matrix.width, matrix.height, argb)
        assertNotNull(decoded)
        assertEquals(uri, decoded)
    }
}
