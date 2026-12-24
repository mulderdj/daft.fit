package fit.daft.connectors

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class GarminThresholdsTest {
    @Test
    fun thresholdPerSportFallsBackToDefault() {
        val zones = Json.parseToJsonElement(
            """[{"sport":"DEFAULT","lactateThresholdHeartRateUsed":171},{"sport":"CYCLING","lactateThresholdHeartRateUsed":165.4}]""",
        )
        assertEquals(165 to 171, GarminMappers.thresholdsFrom(zones))
        assertEquals(null to null, GarminMappers.thresholdsFrom(Json.parseToJsonElement("""[{"sport":"RUNNING","lactateThresholdHeartRateUsed":20}]""")))
        assertEquals(null to null, GarminMappers.thresholdsFrom(null))
    }
}
