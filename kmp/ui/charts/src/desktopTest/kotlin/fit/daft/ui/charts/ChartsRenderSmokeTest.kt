package fit.daft.ui.charts

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import fit.daft.ui.designsystem.DaftTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

class ChartsRenderSmokeTest {

    private fun render(width: Int = 800, height: Int = 400, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(darkTheme = true) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    @Test
    fun allFiveChartsRenderEmptySingleAnd14400Points() {
        val sizes = listOf(0, 1, 14_400)
        for (n in sizes) {
            val liveSamples = List(n) { i ->
                LiveTelemetryPoint(
                    power = 180.0 + sin(i * 0.02) * 80.0,
                    heartRate = 135.0 + (i % 25),
                    cadence = 88.0 + (i % 8),
                    targetPower = 220.0,
                )
            }
            render {
                LiveTelemetryChart(
                    samples = liveSamples,
                    ftp = 250.0,
                    stepBackdrops = if (n > 10) listOf(LiveStepBackdrop(0, n / 2, 220.0)) else emptyList(),
                    modifier = Modifier.fillMaxSize(),
                )
            }

            val analysisSamples = List(n) { i ->
                RideAnalysisSample(
                    power = if (i % 100 == 0) 850.0 else 200.0 + sin(i * 0.01) * 50.0,
                    targetPower = 220.0,
                    heartRate = 140.0 + sin(i * 0.005) * 20.0,
                    cadence = 90.0,
                    speedMps = 9.0,
                    elevationM = 100.0 + sin(i * 0.002) * 80.0,
                    wbalJ = 20_000.0 - (i % 3000),
                    smo2Pct = 65.0,
                    coreTempC = 37.5,
                )
            }
            val cursor = ChartCursorState().apply { if (n > 0) setFromFraction(0.5f, n) }
            render {
                RideAnalysisChart(
                    samples = analysisSamples,
                    ftp = 250.0,
                    toggles = RideSeriesToggles(power = true, target = true, heartRate = true, cadence = true, speed = true, elevation = true, wbal = true, smo2 = true, coreTemp = true),
                    intervalBands = if (n > 10) listOf(IntervalHighlightBand(n / 4, n / 2, "Int 1")) else emptyList(),
                    cursorState = cursor,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // PmcAndHealthCharts (0, 1, 120 days)
        for (n in listOf(0, 1, 120)) {
            val pmc = List(n) { i ->
                PmcPoint("2026-01-01", ctl = 50.0 + i * 0.2, atl = 55.0 + sin(i * 0.3) * 10.0, tsb = -5.0 + sin(i * 0.2) * 12.0, isForecast = i > n - 28)
            }
            val health = List(n) { i ->
                HealthTrendPoint("2026-01-01", hrv = 60.0 + sin(i * 0.4) * 8.0, hrvNormalLow = 52.0, hrvNormalHigh = 68.0, restingHr = 50.0 + (i % 4))
            }
            val cursor = ChartCursorState().apply { if (n > 0) setFromFraction(0.4f, n) }
            render(height = 420) {
                PmcChart(points = pmc, cursorState = cursor)
                HealthTrendPanel(points = health, cursorState = cursor)
            }
        }

        // PowerDurationChart (0, 1, full)
        render { PowerDurationChart(emptyList()) }
        render { PowerDurationChart(listOf(PowerDurationPoint(300, 310.0))) }
        render {
            PowerDurationChart(
                rideCurve = listOf(PowerDurationPoint(5, 920.0), PowerDurationPoint(60, 480.0), PowerDurationPoint(300, 330.0), PowerDurationPoint(1200, 275.0)),
                curve90Day = listOf(PowerDurationPoint(5, 980.0), PowerDurationPoint(300, 345.0), PowerDurationPoint(1200, 285.0)),
                allTimeCurve = listOf(PowerDurationPoint(5, 1050.0), PowerDurationPoint(300, 360.0), PowerDurationPoint(1200, 295.0)),
                cpModel = CpModelOverlay(cpWatts = 265.0, wPrimeJoules = 20_000.0),
            )
        }

        // WorkoutProfileGraph (0, 1, structured with ramps)
        render { WorkoutProfileGraph(emptyList()) }
        render { WorkoutProfileGraph(listOf(WorkoutProfileBlock(600, 0.88))) }
        render {
            WorkoutProfileGraph(
                blocks = listOf(
                    WorkoutProfileBlock(600, 0.50, 0.75),
                    WorkoutProfileBlock(300, 1.05),
                    WorkoutProfileBlock(180, 0.55),
                    WorkoutProfileBlock(300, 1.15),
                    WorkoutProfileBlock(600, 0.75, 0.45),
                ),
                playheadSeconds = 750.0,
            )
        }
    }
}
