package fit.daft.ui.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf

/** What the phone's Back button does: the page opened last closes first. Nothing left: Back leaves the app. */
class DaftBackActions {
    internal class Entry(val action: () -> Unit) {
        var enabled by mutableStateOf(false)
    }

    internal val entries = mutableStateListOf<Entry>()

    val canGoBack: Boolean get() = entries.any { it.enabled }

    /** Closes the page on top; false when there is none. */
    fun goBack(): Boolean {
        val top = entries.lastOrNull { it.enabled } ?: return false
        top.action()
        return true
    }
}

val LocalDaftBack = staticCompositionLocalOf<DaftBackActions?> { null }

/** Runs [action] on the Back button while [enabled]. Dialogs do not need this, they close on Back by themselves. */
@Composable
fun OnBack(enabled: Boolean = true, action: () -> Unit) {
    val back = LocalDaftBack.current ?: return
    val current by rememberUpdatedState(action)
    val entry = remember(back) { DaftBackActions.Entry { current() } }
    SideEffect { entry.enabled = enabled }
    DisposableEffect(entry) {
        back.entries.add(entry)
        onDispose { back.entries.remove(entry) }
    }
}
