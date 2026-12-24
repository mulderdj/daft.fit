package fit.daft.hardware.gps

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Desktop JVM GPS provider: clean no-op (desktop setups use indoor sensors or imported routes).
 */
class DesktopGpsProvider : GpsProvider {
    override fun isAvailable(): Boolean = false
    override fun fixes(): Flow<GpsFix> = emptyFlow()
}

actual object PlatformGpsProviders {
    actual fun create(): GpsProvider = DesktopGpsProvider()
}
