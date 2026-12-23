package fit.daft.hardware

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import fit.daft.hardware.gps.AndroidGpsProvider
import fit.daft.hardware.qr.QrDecoder
import fit.daft.hardware.service.RideService
import fit.daft.hardware.wake.AndroidWakeLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidHardwareTest {

    @Test
    fun rideServiceFormattingAndForegroundTypes() {
        assertEquals("0:00", RideService.formatElapsed(-5))
        assertEquals("1:05", RideService.formatElapsed(65))
        assertEquals("1:02:03", RideService.formatElapsed(3723))

        assertEquals("1:05 · 250 W · 152 bpm", RideService.notificationText(65, 250, 152, false, "Paused"))
        assertEquals("Paused · 1:05 · 0 W", RideService.notificationText(65, 0, 0, true, "Paused"))

        assertEquals(0, RideService.foregroundTypes(Build.VERSION_CODES.P, true, true))
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            RideService.foregroundTypes(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, true, true),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            RideService.foregroundTypes(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, false, true),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            RideService.foregroundTypes(Build.VERSION_CODES.TIRAMISU, false, false),
        )
    }

    @Test
    fun zxingDecoderRoundTripsArgbAndLuminance() {
        val uri = "daftfit://pair?v=2&pk=deadbeef&host=10.0.0.5:8443"
        val matrix = QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 256, 256)
        val w = matrix.width
        val h = matrix.height
        val argb = IntArray(w * h)
        val lum = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val black = matrix.get(x, y)
                argb[y * w + x] = if (black) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                lum[y * w + x] = if (black) 0 else 0xFF.toByte()
            }
        }
        assertEquals(uri, QrDecoder.decodeArgb(w, h, argb))
        assertEquals(uri, QrDecoder.decodeLuminance(w, h, lum))
    }

    @Test
    fun androidWakeLockAndGpsProviderRespectMissingPermission() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val wl = AndroidWakeLock(ctx)
        assertTrue(wl.isSupported())
        wl.acquire()
        wl.release()

        val gps = AndroidGpsProvider(ctx)
        assertFalse(gps.isAvailable())
    }

    @Test
    fun liveUpdateClockOnlyMovesWhenItDrifts() {
        assertEquals(10_000L, RideService.stopwatchZero(previous = 10_000L, now = 70_900L, elapsedSec = 60L))
        assertEquals(80_000L, RideService.stopwatchZero(previous = 10_000L, now = 140_000L, elapsedSec = 60L))
    }
}
