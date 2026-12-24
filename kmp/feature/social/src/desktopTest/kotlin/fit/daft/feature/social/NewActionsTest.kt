package fit.daft.feature.social

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NewActionsTest {
    private fun onOneLine(fontScale: Float, vararg names: Pair<String, String>) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                DaftTheme { Box(Modifier.width(387.dp)) { NewActions(names.map { NewAction(it.first, it.second) {} }) } }
            }
        }
        val buttons = onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertEquals(names.size, buttons.size)
        assertEquals(1, buttons.map { it.boundsInRoot.top }.toSet().size, "one line for ${names.toList()}")
        assertTrue(buttons.all { it.boundsInRoot.right <= 387f && it.boundsInRoot.height >= 48f })
        // read out by the full name, also when the short one is shown
        buttons.zip(names).forEach { (b, n) ->
            assertTrue(n.first in b.config.getOrElse(SemanticsProperties.ContentDescription) { b.config[SemanticsProperties.Text].map { it.text } })
        }
    }

    private val en = arrayOf("New post" to "Post", "New group ride" to "Group ride", "New challenge" to "Challenge")

    @Test
    fun english() = onOneLine(1f, *en)

    @Test
    fun englishInLargerText() = onOneLine(1.15f, *en)

    @Test
    fun french() = onOneLine(1f, "Nouvelle publication" to "Publication", "Nouvelle sortie de groupe" to "Sortie de groupe", "Nouveau défi" to "Défi")

    @Test
    fun dutch() = onOneLine(1f, "Nieuw bericht" to "Bericht", "Nieuwe groepsrit" to "Groepsrit", "Nieuwe uitdaging" to "Uitdaging")
}
