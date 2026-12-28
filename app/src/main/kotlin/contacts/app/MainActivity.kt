package contacts.app

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import contacts.app.ui.AppTheme
import contacts.app.ui.Screens

class MainActivity : ComponentActivity() {
    private val app get() = application as ContactsApp

    // A .vcf that another app opened or shared
    private var file by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setBars(app.settings.light)
        if (savedInstanceState == null) read(intent)
        setContent {
            LaunchedEffect(app.settings.light) { setBars(app.settings.light) }
            AppTheme(app.settings.light) { Screens(app, file, { file = null }) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    override fun onStart() {
        super.onStart()
        app.lock.back()
        app.people.refresh()
    }

    override fun onStop() {
        app.lock.left()
        super.onStop()
    }

    private fun read(intent: Intent) {
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        // Not a path: another app could point to files that only this app may read
        if (uri?.scheme == ContentResolver.SCHEME_CONTENT) file = uri
    }
}

fun ComponentActivity.setBars(light: Boolean) {
    val transparent = Color.TRANSPARENT
    val style = if (light) SystemBarStyle.light(transparent, transparent) else SystemBarStyle.dark(transparent)
    enableEdgeToEdge(style, style)
}
