package fit.daft.ui.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.key.KeyEvent

/** The keyboard shortcuts of what is on the page now. The app root asks the last one added first. */
class DaftShortcuts {
    private val handlers = mutableListOf<(KeyEvent) -> Boolean>()

    fun handle(event: KeyEvent): Boolean = handlers.toList().asReversed().any { it(event) }

    internal fun add(handler: (KeyEvent) -> Boolean): () -> Unit {
        handlers += handler
        return { handlers -= handler }
    }
}

val LocalDaftShortcuts = compositionLocalOf<DaftShortcuts?> { null }

/** Handles key presses nothing in focus used, while this is on the page and no dialog is open. True: used. */
@Composable
fun OnShortcut(handler: (KeyEvent) -> Boolean) {
    val shortcuts = LocalDaftShortcuts.current ?: return
    val current by rememberUpdatedState(handler)
    DisposableEffect(shortcuts) {
        val remove = shortcuts.add { current(it) }
        onDispose { remove() }
    }
}
