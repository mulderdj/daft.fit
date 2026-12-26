package fit.daft.feature.ride

import fit.daft.training.history.KeyValueStore
import fit.daft.feature.ride.layout.RideTilePlacement
import fit.daft.feature.ride.layout.RideScreenConfig
import fit.daft.feature.ride.layout.RideLayoutStore
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.feature.ride.layout.RideTileCatalog
import fit.daft.ui.charts.LiveTelemetryPoint
import fit.daft.ui.charts.WorkoutProfileBlock
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import fit.daft.ui.maps.RouteMapPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class RideRenderSmokeTest {

    private fun render(
        width: Int,
        height: Int,
        mode: DaftThemeMode = DaftThemeMode.DARK,
        content: @Composable () -> Unit,
    ) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(mode = mode) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    private fun sampleState(
        showFinish: Boolean = false,
        showEditor: Boolean = false,
        withDropout: Boolean = false,
        beaconOn: Boolean = false,
    ): RideUiState = RideUiState(
        watchStatus = TimerStatus.STARTED,
        workoutStatus = TimerStatus.STARTED,
        controlMode = ControlMode.ERG,
        ftp = 250.0,
        powerTarget = 220.0,
        powerMatchEnabled = true,
        powerMatchActive = true,
        powerMatchOffset = -8,
        effectiveErgSetpoint = 212,
        power = 218.0,
        power3s = 220.0,
        heartRate = 152.0,
        cadence = 91.0,
        speedMps = 9.4,
        distanceM = 12_450.0,
        elapsedSec = 1_325,
        lapTimeSec = 240,
        stepTimeSec = 60,
        activeTextCue = "Hold steady cadence",
        workoutBlocks = listOf(
            WorkoutProfileBlock(300, 0.55, 0.70),
            WorkoutProfileBlock(600, 0.90, 0.90),
            WorkoutProfileBlock(300, 0.50, 0.50),
        ),
        workoutPlayheadSec = 420.0,
        liveChartSamples = List(60) { i ->
            LiveTelemetryPoint(power = 190.0 + (i % 40), heartRate = 140.0 + (i % 15), cadence = 88.0, targetPower = 220.0)
        },
        routePoints = listOf(
            RouteMapPoint(52.3702, 4.8952),
            RouteMapPoint(52.3740, 4.9010),
            RouteMapPoint(52.3785, 4.9080),
        ),
        livePosition = RouteMapPoint(52.3740, 4.9010),
        dropoutSensors = if (withDropout) listOf("ble:heartRateMonitor") else emptyList(),
        liveBeaconActive = beaconOn,
        showFinishDialog = showFinish,
        showLayoutEditor = showEditor,
    )

    @Test
    fun rideScreenRendersAcrossWindowSizesAndThemes() {
        val configs = listOf(
            Triple(DaftWindowSizeClass.COMPACT, 390, 844),
            Triple(DaftWindowSizeClass.MEDIUM, 844, 390),
            Triple(DaftWindowSizeClass.EXPANDED, 1280, 800),
        )
        val themes = listOf(DaftThemeMode.DARK, DaftThemeMode.LIGHT, DaftThemeMode.OUTDOOR)
        for ((sizeClass, w, h) in configs) {
            for (theme in themes) {
                render(w, h, mode = theme) {
                    RideScreen(
                        state = sampleState(withDropout = theme == DaftThemeMode.OUTDOOR, beaconOn = theme == DaftThemeMode.DARK),
                        layoutScreens = RideTileCatalog.defaultScreensFor(sizeClass),
                        windowSizeClass = sizeClass,
                        onIntent = {},
                        preferNativeMap = false,
                    )
                }
            }
        }
    }

    /** Every tile of the catalog draws, with a full sample state and with nothing connected. */
    @Test
    fun everyTileRenders() {
        for (state in listOf(sampleState(), RideUiState())) {
            for (tiles in RideTileCatalog.TILES.chunked(12)) {
                render(1280, 1600) {
                    RideScreen(
                        state = state,
                        layoutScreens = listOf(RideScreenConfig("all", "All", tiles.map { RideTilePlacement(it.id, it.defaultSize.wireName) })),
                        windowSizeClass = DaftWindowSizeClass.EXPANDED,
                        onIntent = {},
                        preferNativeMap = false,
                    )
                }
            }
        }
    }

    private object NoKv : KeyValueStore {
        override fun getString(key: String): String? = null
        override fun putString(key: String, value: String) = Unit
    }

    @Test
    fun rideDialogsRenderOffScreen() {
        render(1280, 800) {
            RideScreen(
                state = sampleState(showEditor = true).copy(watchStatus = TimerStatus.STOPPED),
                layoutScreens = RideTileCatalog.defaultExpandedScreens(),
                windowSizeClass = DaftWindowSizeClass.EXPANDED,
                onIntent = {},
                preferNativeMap = false,
                layoutActions = RideLayoutActions(RideLayoutStore(NoKv), DaftWindowSizeClass.EXPANDED, run = false),
            )
        }
        render(1280, 800) {
            RideScreen(
                state = sampleState(showFinish = true),
                layoutScreens = RideTileCatalog.defaultExpandedScreens(),
                windowSizeClass = DaftWindowSizeClass.EXPANDED,
                onIntent = {},
                preferNativeMap = false,
            )
        }
    }
}
