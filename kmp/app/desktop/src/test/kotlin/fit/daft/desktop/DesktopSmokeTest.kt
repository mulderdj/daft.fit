package fit.daft.desktop

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopSmokeTest {
    @Test
    fun allRuntimeSmokeChecksPass() = runTest {
        val results = runDesktopSmokeChecks()
        val summary = results.joinToString("\n") { "[${if (it.passed) "PASS" else "FAIL"}] ${it.name}: ${it.detail}" }
        println(summary)
        assertTrue("Expected all smoke checks to pass:\n$summary", results.isNotEmpty() && results.all { it.passed })
    }

    @Test
    fun goldenFixturesExistAndParse() {
        val cwd = File(System.getProperty("user.dir"))
        val fixturesDir = generateSequence(cwd) { it.parentFile }
            .map { File(it, "test-fixtures") }
            .firstOrNull { it.isDirectory }
            ?: error("Could not locate kmp/test-fixtures/ starting from $cwd")

        val jsonFixtures = listOf(
            "analytics.json",
            "physics.json",
            "power-match.json",
            "fit-roundtrip.json",
            "workouts.json",
            "daft-protocol.json",
            "segment-and-challenges.json",
            "coach-plan-check.json",
        )
        for (name in jsonFixtures) {
            val file = File(fixturesDir, name)
            assertTrue("Missing fixture $name at ${file.absolutePath}", file.isFile && file.length() > 10)
            val parsed = Json.parseToJsonElement(file.readText()).jsonObject
            assertTrue("Empty JSON fixture $name", parsed.isNotEmpty())
        }
        val fitBinary = File(fixturesDir, "fit-roundtrip.fit")
        assertTrue("Missing binary FIT fixture at ${fitBinary.absolutePath}", fitBinary.isFile && fitBinary.length() > 14)
    }
}
