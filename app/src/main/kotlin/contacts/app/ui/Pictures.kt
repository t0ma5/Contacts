// Photos of contacts
package contacts.app.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.core.net.toUri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Small ones only, about 40 kB each
private val small = LruCache<String, ImageBitmap>(300)

// The small photo of a contact, or the first letter of the name. The name is beside it, so it is silent for screen readers.
// version: goes up when contacts change. The address of a photo stays the same when the photo is another one.
@Composable
fun Thumb(name: String, photo: String?, version: Int, side: Dp) {
    val resolver = LocalContext.current.contentResolver
    var picture by remember(photo) { mutableStateOf(photo?.let { small.get("$version $it") }) }
    LaunchedEffect(photo, version) {
        if (photo == null) return@LaunchedEffect
        val key = "$version $photo"
        val known = small.get(key)
        // The one from before stays until the new one is there
        picture = known ?: withContext(Dispatchers.IO) {
            try {
                resolver.openInputStream(photo.toUri())?.use(BitmapFactory::decodeStream)?.asImageBitmap()
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }?.also { small.put(key, it) }
    }
    Tile(picture, name, side)
}

@Composable
fun Tile(picture: ImageBitmap?, name: String, side: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(side).background(MaterialTheme.colorScheme.surfaceContainer).clearAndSetSemantics {}, Alignment.Center) {
        if (picture != null) {
            Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(firstLetter(name), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
        }
    }
}

// Not half of an emoji
private fun firstLetter(name: String): String {
    val at = name.indexOfFirst { it.isLetterOrDigit() || it.isSurrogate() }
    return if (at < 0) "" else String(Character.toChars(name.codePointAt(at))).uppercase()
}
