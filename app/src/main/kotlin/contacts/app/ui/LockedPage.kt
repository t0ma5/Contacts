// In the place of hidden contacts while they are locked
package contacts.app.ui

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import contacts.app.R

// isTyping: something may be half typed behind it
@Composable
fun LockedPage(hands: Hands, isTyping: Boolean = false, onClose: () -> Unit) {
    var askLeave by remember { mutableStateOf(false) }
    val life = LocalLifecycleOwner.current.lifecycle
    // By itself only once: who closed the question has the button. Android asks only over an app that is in front.
    LaunchedEffect(Unit) { life.withResumed { hands.unlocked() } }
    ToolScreen(stringResource(R.string.hidden_contacts), { if (isTyping) askLeave = true else onClose() }) {
        FailedPage(stringResource(R.string.hidden_locked), Action(stringResource(R.string.unlock)) { hands.unlocked() })
    }
    if (askLeave) Question(stringResource(R.string.leave_title), stringResource(R.string.leave_text), stringResource(R.string.leave), { askLeave = false }, onClose, danger = true)
}

// While hidden contacts are on the screen: Android's list of recent apps would show a picture of them without asking
@Composable
fun NotInRecents(hands: Hands) {
    val activity = LocalActivity.current ?: return
    if (!hands.app.lock.isOn) return
    DisposableEffect(activity) {
        activity.showInRecents(false)
        onDispose { activity.showInRecents(true) }
    }
}

private fun Activity.showInRecents(on: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(on)
    // Older ones can only forbid all pictures of the screen
    else if (on) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
}
