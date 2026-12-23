package fit.daft.app.shared

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import fit.daft.ui.charts.ChartCursorState
import fit.daft.ui.charts.HealthTrendChart
import fit.daft.ui.charts.HealthTrendPoint
import fit.daft.ui.designsystem.DaftTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HealthChartDragTest {
    @get:Rule val rule = createComposeRule()

    /** The day follows the finger while it moves, as on the other charts, and not only when it lifts. */
    @Test
    fun theDayFollowsTheFinger() {
        val cursor = ChartCursorState()
        val points = List(60) { HealthTrendPoint("2026-11-${(it % 30 + 1).toString().padStart(2, '0')}", hrv = 50.0 + it % 7, restingHr = 48.0) }
        rule.setContent { DaftTheme { HealthTrendChart(points, Modifier.width(360.dp).height(180.dp).testTag("health"), cursor) } }
        val seen = mutableListOf<Int?>()
        rule.onNodeWithTag("health").performTouchInput { down(Offset(width * 0.2f, height / 2f)) }
        for (x in listOf(0.4f, 0.5f, 0.6f, 0.7f)) {
            rule.onNodeWithTag("health").performTouchInput { moveTo(Offset(width * x, height / 2f)) }
            rule.runOnIdle { seen += cursor.activeIndex }
        }
        assertTrue("$seen", seen.filterNotNull().size >= 3 && seen.filterNotNull().zipWithNext().all { (a, b) -> b > a })
    }
}
