package fit.daft.feature.analysis

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import fit.daft.training.analysis.RideAnalysis
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.analysis.RunCards
import fit.daft.training.model.LapRange
import fit.daft.training.model.RideSample
import fit.daft.ui.designsystem.DaftTheme
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RunRepByRepCardTest {
    /** 6 × 60 s reps at about 3:40/km with 90 s jogs, found by detection (no laps), as on a watch run. */
    private fun analysis(): RideAnalysis.RideAnalysisResult {
        val samples = ArrayList<RideSample>()
        val laps = ArrayList<LapRange>()
        var d = 0.0
        fun part(sec: Int, speed: Double, hr: (Int) -> Double, active: Boolean) {
            val s = samples.size
            repeat(sec) { i -> d += speed; samples += RideSample(speed = speed, distance = d, heartRate = hr(i), cadence = 85.0) }
            laps += LapRange(s, samples.size, intensity = if (active) "active" else "rest")
        }
        part(600, 2.8, { 135.0 }, false)
        for (r in 0 until 6) {
            part(60, 4.5 - r * 0.03, { i -> 150.0 + r * 2 + i / 4.0 }, true)
            part(90, 2.4, { 140.0 }, false)
        }
        part(300, 2.6, { 130.0 }, false)
        return RunCards.withPace(RideAnalysis.analyseRide(samples, gap = RunAnalysis.analyseRun(samples).series.gap), samples)
    }

    @Test
    fun drawsPacePerRepForARun() = runComposeUiTest {
        val a = analysis()
        assertTrue(a.intervals.count { it.interval.kind == "work" && (it.stats?.pace ?: 0.0) > 0.0 } >= 2, "reps with pace: ${a.intervals.map { it.interval.kind }}")
        setContent { DaftTheme { RunRepByRepCard(a) } }
        onNodeWithText("Rep by rep").assertExists()
    }
}
