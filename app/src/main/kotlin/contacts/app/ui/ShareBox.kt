// What is given away of a contact: chosen before it is shared or put in a QR code
package contacts.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import contacts.app.R
import contacts.app.data.Field
import contacts.app.data.Kind
import contacts.app.data.Sharing
import contacts.app.data.typeName
import contacts.app.data.visible

@Composable
fun CheckRow(text: String, note: String?, isOn: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().toggleable(isOn, role = Role.Checkbox, onValueChange = onChange).heightIn(min = 48.dp).padding(vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Square(isOn)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(text, color = colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (note != null) Text(note, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// Something that can be left out. isIn: which fields belong to it, null = the photo.
class Part(val text: String, val note: String?, val isIn: ((Field) -> Boolean)?)

fun partOf(context: Context, field: Field) = Part(textOf(field), typeName(context, field)) { it.id == field.id }

// Of one contact each detail, of several only the kinds
fun partsToShare(context: Context, sharing: Sharing): List<Part> {
    val one = sharing.cards.singleOrNull()
    val parts = if (one != null) {
        one.visible().filter { it.kind != Kind.NAME }.map { partOf(context, it) }
    } else {
        val kinds = sharing.cards.flatMapTo(HashSet<Kind>()) { card -> card.fields.map { it.kind } }
        Kind.entries.filter { it in kinds && it != Kind.NAME }.map { kind -> Part(context.getString(kind.title), null) { it.kind == kind } }
    }
    return parts + if (sharing.cards.any { it.hasPhoto }) listOf(Part(context.getString(R.string.photo_title), null, null)) else emptyList()
}

// before: the places of those that are left out. onDone gets them too.
@Composable
fun PartsBox(title: String, parts: List<Part>, before: Set<Int>, action: String, onClose: () -> Unit, onDone: (Set<Int>) -> Unit) {
    var out by remember { mutableStateOf(before) }
    Question(title, stringResource(R.string.name_always), action, onClose, { onDone(out) }) {
        Column {
            parts.forEachIndexed { i, part -> CheckRow(part.text, part.note, i !in out) { out = if (it) out - i else out + i } }
        }
    }
}

@Composable
fun ShareBox(hands: Hands, sharing: Sharing, onClose: () -> Unit) {
    val context = LocalContext.current
    val parts = remember(sharing) { partsToShare(context, sharing) }
    PartsBox(stringResource(R.string.what_to_share), parts, emptySet(), stringResource(R.string.share), onClose) { out ->
        onClose()
        hands.send(sharing, parts.filterIndexed { i, _ -> i !in out })
    }
}
