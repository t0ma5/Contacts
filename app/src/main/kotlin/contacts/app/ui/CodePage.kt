// A contact as a QR code
package contacts.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.google.zxing.common.BitMatrix
import contacts.app.R
import contacts.app.data.findContact
import contacts.app.data.qrCode
import contacts.app.data.readCards
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface Making {
    object Failed : Making

    // code: null if nothing of the contact can be in one
    class Done(val name: String, val code: ImageBitmap?, val leftOut: Int) : Making
}

private suspend fun make(context: Context, page: Page): Making = withContext(Dispatchers.IO) {
    try {
        val card = findContact(context.contentResolver, page.id, page.lookup)?.let { readCards(context, listOf(it)).firstOrNull() } ?: return@withContext Making.Failed
        val code = qrCode(context, card)
        Making.Done(card.name, code?.let { picture(it.squares) }, code?.leftOut ?: 0)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Contacts", "No code", e)
        Making.Failed
    }
}

// One point for each square
private fun picture(squares: BitMatrix): ImageBitmap {
    val side = squares.width
    val points = IntArray(side * side) { if (squares[it % side, it / side]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(points, side, side, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
fun CodePage(page: Page, onClose: () -> Unit) {
    val context = LocalContext.current
    var made by remember { mutableStateOf<Making?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(tries) { made = make(context, page) }
    ToolScreen(stringResource(R.string.code), onClose) {
        when (val now = made) {
            null -> {}
            Making.Failed -> FailedPage(stringResource(R.string.cant_read), Action(stringResource(R.string.again)) { tries++ })
            is Making.Done -> if (now.code == null) Empty(stringResource(R.string.code_empty)) else Whole(now.name, now.code, now.leftOut)
        }
    }
}

@Composable
private fun Whole(name: String, code: ImageBitmap, leftOut: Int) {
    val colors = MaterialTheme.colorScheme
    val shown = name.ifBlank { stringResource(R.string.no_name) }
    val label = stringResource(R.string.code_label, shown)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(SidePadding),
        Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally,
    ) {
        // Always dark on white, also in the dark theme: many readers don't know it the other way round
        Canvas(
            Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f).background(Color.White).semantics {
                contentDescription = label
                role = Role.Image
            },
        ) {
            // All squares of the same size, so in whole points
            val side = (size.width / code.width).toInt().coerceAtLeast(1) * code.width
            val edge = ((size.width - side) / 2).toInt()
            drawImage(code, dstOffset = IntOffset(edge, edge), dstSize = IntSize(side, side), filterQuality = FilterQuality.None)
        }
        Column(Modifier.widthIn(max = 360.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Text(shown, color = colors.onSurface, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.code_note), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (leftOut > 0) Text(pluralStringResource(R.plurals.code_left_out, leftOut, leftOut), color = colors.onSurface, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
