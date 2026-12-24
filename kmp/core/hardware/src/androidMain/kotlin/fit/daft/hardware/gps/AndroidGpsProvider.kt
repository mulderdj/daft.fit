package fit.daft.hardware.gps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow

class AndroidGpsProvider(
    private val context: Context? = null,
) : GpsProvider {
    private fun hasPermission(): Boolean {
        val ctx = context ?: return false
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    override fun isAvailable(): Boolean {
        val ctx = context ?: return false
        if (!hasPermission()) return false
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    override fun fixes(): Flow<GpsFix> {
        val ctx = context ?: return emptyFlow()
        if (!hasPermission()) return emptyFlow()
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return emptyFlow()
        return callbackFlow {
            val listener = LocationListener { loc: Location ->
                trySend(
                    GpsFix(
                        lat = loc.latitude,
                        lon = loc.longitude,
                        altitude = if (loc.hasAltitude()) loc.altitude else null,
                        altitudeAccuracy = if (loc.hasVerticalAccuracy()) loc.verticalAccuracyMeters.toDouble() else null,
                        speed = if (loc.hasSpeed()) loc.speed.toDouble() else null,
                        speedAccuracy = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else null,
                        accuracy = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
                        timestampMs = loc.time,
                    ),
                )
            }
            val requested = runCatching {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1000L,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
                true
            }.getOrDefault(false)
            if (!requested) close()
            awaitClose {
                runCatching { lm.removeUpdates(listener) }
            }
        }
    }
}

actual object PlatformGpsProviders {
    @Volatile
    var appContext: Context? = null

    actual fun create(): GpsProvider = AndroidGpsProvider(appContext)
}
