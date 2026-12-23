package fit.daft.feature.analysis

import fit.daft.training.model.RideSummary
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import fit.daft.training.analysis.Insights
import fit.daft.training.analysis.Intervals
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.model.AiNote
import fit.daft.training.model.LapRange
import fit.daft.training.model.RideSample
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.ChartViewportState
import fit.daft.ui.charts.RideAnalysisSample
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import fit.daft.ui.designsystem.DaftWindowSizeClass
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The intervals card while the rider marks their own, with a climb open; the picture goes to build/activity. */
class IntervalsCardTest {
    private fun effort(i: Int) = i % 420 in 120..299

    private val samples = List(1800) { i ->
        val climbing = i in 900..1500
        RideSample(
            power = if (effort(i)) 290.0 else 150.0,
            heartRate = if (effort(i)) 165.0 + (i % 420) / 30 else 135.0,
            cadence = 88.0,
            speed = 6.0,
            distance = i * 6.0,
            altitude = if (climbing) 100.0 + (i - 900) * 0.36 else if (i < 900) 100.0 else 316.0,
        )
    }

    @Test
    fun showsMarkedIntervalsAndClimbDetails() {
        val own = List(4) { LapRange(120 + it * 420, 300 + it * 420) }
        val ride = RideAnalysis.analyseRide(samples, ftp = 260.0, choice = Intervals.IntervalChoice("mine", own))
        assertEquals(7, ride.intervals.size)
        assertEquals(1, ride.climbs.size)
        val state = AnalysisUiState(
            isLoading = false, rideId = "r1", hasSamples = true, ftp = 260.0, summary = RideSummary(id = "r1", day = "2026-12-19", name = "Hill reps", duration = 1800.0, distance = 10_800.0), rideAnalysis = ride, samples = samples, hasHr = true, hasCadence = true,
            chartSamples = samples.map { RideAnalysisSample(power = it.power, heartRate = it.heartRate, cadence = it.cadence, speedMps = it.speed, elevationM = it.altitude, distanceM = it.distance) },
            intervalChoice = IntervalMode.MINE, activeIntervalSource = ride.intervalSource, editingIntervals = true,
            expandedIntervalIndex = 2, selectedClimbIndex = 0,
            cyclingEfforts = Insights.efforts(ride, 260.0), cyclingReps = Insights.reps(ride, 260.0),
            aiNotes = listOf(AiNote("ai-1", 1_766_000_000_000L, "Even pacing over all four efforts.")),
        )
        val scene = ImageComposeScene(width = 390, height = 3600, density = Density(1f)) {
            DaftTheme(mode = DaftThemeMode.LIGHT) {
                AnalysisContent(state = state, cursorState = ChartCursorState(), viewportState = ChartViewportState(), windowSizeClass = DaftWindowSizeClass.COMPACT, preferNativeMap = false)
            }
        }
        try {
            for (frame in 0..5) scene.render(nanoTime = frame * 16_000_000L)
            val img = scene.render(nanoTime = 1_000_000_000L)
            File(System.getProperty("user.dir"), "build/activity").apply { mkdirs() }.resolve("activity-phone.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        } finally {
            scene.close()
        }
    }
}
