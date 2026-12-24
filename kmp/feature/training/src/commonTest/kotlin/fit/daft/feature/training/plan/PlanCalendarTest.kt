package fit.daft.feature.training.plan

import fit.daft.training.model.PlanEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlanCalendarTest {
    @Test
    fun stepsByWeekMonthOrYear() {
        assertEquals("2026-12-28", stepDay("2026-12-23", 1, CalendarMode.DAYS, weekList = true))
        assertEquals("2027-01-01", stepDay("2026-12-23", 1, CalendarMode.DAYS, weekList = false))
        assertEquals("2025-12-01", stepDay("2026-12-23", -1, CalendarMode.YEAR, weekList = true))
    }

    @Test
    fun weekListReachesPastTheLastPlan() {
        val state = PlanUiState(today = "2026-12-23", anchor = "2026-12-23", planByDay = mapOf("2027-06-01" to listOf(PlanEntry(id = "a", day = "2027-06-01"))))
        val weeks = calendarWeeks(state)
        assertTrue(weeks.first() < "2026-12-01" && weeks.last() > "2027-09-01", "$weeks")
        assertTrue("2026-12-21" in weeks)
    }

    @Test
    fun shadesByLoad() {
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(dayLevel(0, 0.0), dayLevel(1, 0.0), dayLevel(1, 50.0), dayLevel(2, 149.9 - 40), dayLevel(1, 150.0)))
    }
}
