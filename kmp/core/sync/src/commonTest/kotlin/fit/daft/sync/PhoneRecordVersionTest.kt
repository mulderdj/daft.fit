package fit.daft.sync

import fit.daft.sync.phonelink.PhoneRecords
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** Both sides compare versions, so they must hash as `src/daft-backend/device-records.js` does (values from there). */
class PhoneRecordVersionTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun versionsAreTheWebApps() {
        assertEquals(
            "78dbb39593c363287b8269ff5dfe196294bb96cb676e6ad404a125752f885da9",
            PhoneRecords.versionOf("plan", json("""{"id":"a","day":"2026-12-24","workout":{"meta":{"name":"Zone 2 \"é\"\n\u0001"},"intervals":[{"duration":600,"steps":[{"duration":600,"power":0.65}]}]},"rideId":null,"updatedAt":5,"dirty":true}""")),
        )
        assertEquals("31bacb1444c7a43c71cc0cfa6e67d4989e45d104b33ec00ed16079911f870921", PhoneRecords.versionOf("ratings", json("""{"id":"r","rpe":7,"notes":"ok","shoeId":null}""")))
        assertEquals("none", PhoneRecords.versionOf("ratings", json("""{"id":"r","rpe":null,"dirty":true}""")))
        assertEquals(
            "412d7466af71f09103b508494e7f8f95cd0e1d59af4cdfe20993f4d0503f866f",
            PhoneRecords.versionOf("bikes", json("""{"id":"b","name":"Road","type":"road","isDefault":true,"initialKm":1234.5,"serviceKm":40.0,"zero":1}""")),
        )
        assertEquals(
            "ee9802e1a4337a622520fc5cfda80f9e4c63a743c9c1ae80464d4ca35ea1a367",
            PhoneRecords.versionOf("workouts", json("""{"id":"w","from":"x","updatedAt":1,"meta":{"name":"n"},"intervals":[],"v":[1e21,1e-7,0.000001,123456789012,0.1,-2.5,1e20,12345.678,1.5e-10,0]}""")),
        )
    }

    @Test
    fun healthHasItsSources() {
        val health = PhoneRecords.healthOf(json("""{"day":"2026-12-20","hrv":55.5,"restingHr":48,"sources":{"hrv":"garmin"},"source":"manual"}"""))
        assertEquals(mapOf("hrv" to "garmin", "restingHr" to "manual"), health["sources"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content })
        assertEquals("a5719ba62fbf5a6bbe47c40e6d7b7e222cc71d78b91579641e6c6bc5954df570", PhoneRecords.versionOf("wellness", health))
    }
}
