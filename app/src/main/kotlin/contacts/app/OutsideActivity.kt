package contacts.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import contacts.app.data.requestOf
import contacts.app.ui.AppTheme
import contacts.app.ui.Screens
import contacts.app.ui.Visit

// What other apps open: choosing, showing, adding and changing a contact. Not in MainActivity, where something may be half typed.
class OutsideActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as ContactsApp
        setBars(app.settings.light)
        // The answer unless there is a better one
        setResult(RESULT_CANCELED)
        val request = requestOf(this, intent)
        if (request == null) {
            finish()
            return
        }
        val visit = Visit(request, ::answer, ::finish)
        setContent {
            LaunchedEffect(app.settings.light) { setBars(app.settings.light) }
            AppTheme(app.settings.light) { Screens(app, null, {}, visit) }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as ContactsApp).people.refresh()
    }

    // mayRead: the other app may have no access to contacts, but this one was chosen for it
    private fun answer(uri: Uri?, mayRead: Boolean) {
        val result = Intent().setData(uri)
        if (uri != null && mayRead) result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        setResult(RESULT_OK, result)
        finish()
    }
}
