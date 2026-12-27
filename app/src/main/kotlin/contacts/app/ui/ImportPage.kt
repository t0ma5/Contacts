// What is new in a file, before anything of it is saved
package contacts.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import contacts.app.R
import contacts.app.data.Found

@Composable
fun ImportPage(found: Found, onClose: () -> Unit, onImport: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val chosen = found.chosen
    val leftOut = found.contacts.filter { it.at in chosen }.sumOf { it.leftOut }
    val text = listOfNotNull(
        stringResource(R.string.import_place, found.place),
        if (found.known > 0) pluralStringResource(R.plurals.import_known, found.known, found.known) else null,
        if (leftOut > 0) pluralStringResource(R.plurals.import_left_out, leftOut, leftOut) else null,
        if (found.broken > 0) pluralStringResource(R.plurals.import_broken, found.broken, found.broken) else null,
    ).joinToString("\n\n")
    ToolScreen(stringResource(R.string.import_file), onClose) { Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            item("text") {
                Column(Modifier.page().padding(horizontal = SidePadding, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
                    Text(
                        pluralStringResource(R.plurals.import_title, chosen.size, chosen.size), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        colors.onSurface, style = MaterialTheme.typography.titleMedium,
                    )
                    Text(text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (found.contacts.size > 1) {
                item("all") {
                    val isAll = chosen.size == found.contacts.size
                    ListRow(stringResource(R.string.all), { found.chosen = if (isAll) emptySet() else found.contacts.mapTo(HashSet()) { it.at } }, Modifier.page(), selected = isAll)
                }
            }
            items(found.contacts, { it.at }) { contact ->
                ListRow(
                    contact.name.ifBlank { stringResource(R.string.no_name) }, { found.chosen = if (contact.at in chosen) chosen - contact.at else chosen + contact.at },
                    Modifier.page(), note = contact.about.ifEmpty { null }, selected = contact.at in chosen,
                )
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        FlowRow(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = SidePadding, vertical = 12.dp),
            Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp),
        ) {
            LineButton(stringResource(R.string.cancel), onClose)
            LineButton(stringResource(R.string.import_file), onImport, strong = true, enabled = chosen.isNotEmpty())
        }
    } }
}
