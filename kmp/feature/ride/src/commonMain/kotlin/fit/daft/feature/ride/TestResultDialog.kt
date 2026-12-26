package fit.daft.feature.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import fit.daft.domain.tests.FitnessTests
import fit.daft.domain.tests.TestResultValues
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.abs
import kotlin.math.roundToInt

private val TEST_NAMES = mapOf("3-12" to "3 + 12 min Test", "ramp" to "Ramp Test", "20min" to "20 min Test", "2x8" to "2 × 8 min Test", "sprint" to "Sprint Test", FitnessTests.RUN_TEST to "30 min Run Test")

private fun kj(j: Double): String = "${formatOneDecimal(j / 1000.0)} kJ"

/** The result of a built-in test (Capacitor `<test-result>`): one tap takes it over, Close keeps everything as it was. */
@Composable
internal fun TestResultDialog(outcome: RideTestOutcome, onIntent: (RideIntent) -> Unit) {
    val result = outcome.result
    val v = result.values ?: TestResultValues()
    val name = TEST_NAMES[outcome.test] ?: "Test"
    val cpTest = outcome.test == "3-12"
    val ftpNow = outcome.ftp.roundToInt()
    val runTest = outcome.test == FitnessTests.RUN_TEST
    val units = LocalDaftUnits.current
    fun pace(secPerKm: Int): String = "${formatPace(units.ofSecPerKm(secPerKm.toDouble()))} ${units.pace}"
    val same = if (runTest) v.pace == outcome.pace else if (cpTest) v.cp == outcome.cp.roundToInt() && v.wprime == outcome.wprime.roundToInt() else v.ftp == null || v.ftp == ftpNow
    val close = { onIntent(RideIntent.DismissTestResult) }
    val offer = result.ok && !outcome.applied && !same
    DaftDialog(
        title = if (result.ok) name else daftString("testr.noResult", mapOf("name" to name)),
        onDismissRequest = close,
        dismissLabel = daftString("common.close"),
        confirmLabel = if (offer) daftString(if (runTest) "kmp.test.usePace" else if (cpTest) "testr.useModel" else "testr.useFtp") else null,
        onConfirm = if (offer) ({ onIntent(RideIntent.ApplyTestResult) }) else null,
    ) {
        if (!result.ok) {
            Line(result.reason.orEmpty())
            if (cpTest && v.p3 != null) {
                Value("3 min", "${v.p3} W")
                Value("12 min", "${v.p12} W")
            }
            Line(daftString("testr.nothingChanged"))
            return@DaftDialog
        }
        when (outcome.test) {
            "3-12" -> {
                Value("CP", "${v.cp} W", main = true)
                Value("W′", kj((v.wprime ?: 0).toDouble()), main = true)
                Value("3 min", "${v.p3} W")
                Value("12 min", "${v.p12} W")
                Value(daftString("testr.wbalNow"), "${outcome.cp.roundToInt()} W · ${kj(outcome.wprime)}")
            }
            FitnessTests.RUN_TEST -> {
                Value(daftString("kmp.test.thresholdPace"), v.pace?.let(::pace).orEmpty(), main = true)
                outcome.pace?.let { Value(daftString("kmp.test.paceNow"), pace(it)) }
            }
            "sprint" -> {
                Value(daftString("testr.peak"), "${v.peak} W" + (v.peakWkg?.let { " · $it W/kg" } ?: ""), main = true)
                Value(daftString("testr.best5"), "${v.best5} W" + (v.best5Wkg?.let { " · $it W/kg" } ?: ""), main = true)
                Line(daftString(if (v.sprints == 1) "testr.fromSprint" else "testr.fromSprints", mapOf("n" to v.sprints)))
            }
            else -> {
                Value("FTP", "${v.ftp} W", main = true)
                v.best60?.let { Value(daftString("testr.bestMinute"), "$it W") }
                v.p20?.let { Value("20 min", "$it W") }
                v.p8a?.let { Value(daftString("testr.first8"), "$it W") }
                v.p8b?.let { Value(daftString("testr.second8"), "$it W") }
                val d = (v.ftp ?: ftpNow) - ftpNow
                Value(daftString("testr.ftpNow"), "$ftpNow W (${if (d > 0) "+" else if (d < 0) "−" else "±"}${abs(d)} W)")
            }
        }
        if (outcome.applied) {
            Text(
                if (runTest) daftString("kmp.test.paceDone") else if (cpTest) daftString("testr.modelDone") else daftString("testr.ftpDone", mapOf("w" to v.ftp)),
                style = MaterialTheme.typography.bodyMedium,
                color = DaftThemeTokens.colors.good,
            )
        }
    }
}

@Composable
private fun Value(label: String, value: String, main: Boolean = false) {
    val colors = DaftThemeTokens.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.muted)
        Text(value, style = if (main) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium, color = colors.ink)
    }
}

@Composable
private fun Line(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = DaftThemeTokens.colors.ink)
}
