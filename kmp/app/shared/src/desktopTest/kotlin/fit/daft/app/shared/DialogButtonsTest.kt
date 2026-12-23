package fit.daft.app.shared

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftDialog
import fit.daft.ui.designsystem.DaftTheme
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DialogButtonsTest {
    @Test
    fun threeButtonsKeepTheirLabelsOnOneLineOnAPhone() {
        for (labels in listOf(listOf("Discard", "Keep riding", "Finish & save"), listOf("Abandonner", "Continuer la sortie", "Terminer et enregistrer"))) {
            runDesktopComposeUiTest(width = 360, height = 700) {
                setContent {
                    DaftTheme {
                        DaftDialog(
                            onDismissRequest = {},
                            title = "Finish ride",
                            confirmLabel = labels[2],
                            onConfirm = {},
                            dismissLabel = labels[1],
                            leadingAction = { TextButton(onClick = {}) { Text(labels[0]) } },
                        ) { Text("3:55") }
                    }
                }
                waitForIdle()
                for (label in labels) {
                    val box = onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
                    assertTrue(box.bottom - box.top < 30.dp, "$label is squeezed: $box")
                }
            }
        }
    }
}
