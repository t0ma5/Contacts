// Contacts that may be the same person, two by two
package contacts.app.ui

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import contacts.app.R
import contacts.app.data.Change
import contacts.app.data.Duplicate
import contacts.app.data.Person
import contacts.app.data.findDuplicates
import contacts.app.data.join
import contacts.app.data.keepApart
import contacts.app.data.readLinks
import contacts.app.data.takeBack
import contacts.app.data.undoJoin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// top: what is above the list
@Composable
fun DuplicatesPage(hands: Hands, open: (Page) -> Unit, onClose: () -> Unit, top: @Composable () -> Unit) {
    val app = hands.app
    val people = app.people
    val hidden = app.deleting.hidden
    // null: not looked yet
    var found by remember { mutableStateOf<List<Duplicate>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var isWriting by remember { mutableStateOf(false) }
    // The pairs that are shown were looked for at this value of people.changes. Older ones than "awaited" show what is not true any more.
    var shown by remember { mutableIntStateOf(-1) }
    var awaited by remember { mutableIntStateOf(0) }
    val state = rememberLazyListState()

    LaunchedEffect(people.changes, hidden) {
        val seen = people.changes
        val rows = people.rows
        if (rows != null) {
            try {
                found = withContext(Dispatchers.IO) { findDuplicates(rows.map { it.person }.filter { it.id !in hidden }, readLinks(app.contentResolver).apart) }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Contacts", "Can't look for duplicates", e)
                failed = true
            }
        }
        shown = seen
    }

    // In the scope of the app: it is done also if the page is left now. null: it didn't work.
    suspend fun <T> write(change: () -> T?): T? {
        val done = withContext(Dispatchers.IO) {
            try {
                change()
            } catch (e: Exception) {
                // Access was taken away, or the contacts of this phone don't answer
                Log.w("Contacts", "Not joined or separated", e)
                null
            }
        }
        people.read()
        awaited = people.changes
        if (done == null) hands.messages.show(app.getString(R.string.not_saved))
        return done
    }

    // text: what is told when it worked. undo gets what change wrote.
    fun decide(text: Int, change: () -> Change?, undo: (Change) -> Boolean) {
        // Not on a row that is still shown as it was before the last decision: its contacts may be joined or gone
        if (isWriting || shown < awaited) return
        isWriting = true
        app.scope.launch {
            val done = write(change)
            isWriting = false
            if (done != null) hands.messages.show(app.getString(text), undo = { app.scope.launch { write { undo(done).takeIf { it } } } })
        }
    }

    ToolScreen(stringResource(R.string.clean_up), onClose) {
        top()
        val pairs = found
        when {
            failed || (people.rows == null && people.failed) -> FailedPage(stringResource(R.string.cant_read), Action(stringResource(R.string.again)) { people.refresh() })
            pairs == null -> Later { Empty(stringResource(R.string.loading)) }
            pairs.isEmpty() -> Empty(stringResource(R.string.no_duplicates))
            else -> {
                val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(bottom = bottom + 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    items(pairs, { "${it.one.id} ${it.two.id}" }) { pair ->
                        val one = pair.one.entries
                        val two = pair.two.entries
                        PairRow(
                            hands, pair, open,
                            onJoin = { decide(R.string.joined, { join(app.contentResolver, one, two) }, { undoJoin(app.contentResolver, it) }) },
                            onApart = {
                                decide(R.string.kept_apart, { keepApart(app.contentResolver, one, two) }) {
                                    takeBack(app.contentResolver, it)
                                    true
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PairRow(hands: Hands, pair: Duplicate, open: (Page) -> Unit, onJoin: () -> Unit, onApart: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.page()) {
        HorizontalDivider(Modifier.padding(horizontal = SidePadding), color = colors.outlineVariant)
        Caps(
            pair.why.map { stringResource(it.text) }.joinToString(" · "),
            Modifier.padding(horizontal = SidePadding).padding(top = 16.dp, bottom = 4.dp), MaterialTheme.typography.labelSmall, colors.onSurfaceVariant,
        )
        for (person in listOf(pair.one, pair.two)) One(hands, person) { open(Page(Kinds.ONE, person.id, person.lookup)) }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = SidePadding).padding(top = 8.dp, bottom = 16.dp),
            Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp),
        ) {
            // A screen reader goes from button to button and must tell which pair each belongs to
            val one = pair.one.name.ifBlank { stringResource(R.string.no_name) }
            val two = pair.two.name.ifBlank { stringResource(R.string.no_name) }
            val apart = stringResource(R.string.not_same_label, one, two)
            val join = stringResource(R.string.join_label, one, two)
            LineButton(stringResource(R.string.not_same), onApart, Modifier.semantics { contentDescription = apart })
            LineButton(stringResource(R.string.join), onJoin, Modifier.semantics { contentDescription = join }, strong = true)
        }
    }
}

@Composable
private fun One(hands: Hands, person: Person, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 60.dp).padding(horizontal = SidePadding, vertical = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Thumb(person.name, person.photo, hands.app.people.changes, 44.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(
                person.name.ifBlank { stringResource(R.string.no_name) }, color = colors.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
            )
            // To see what is different
            val details = (person.numbers + person.other).filter { it != person.name }.joinToString(", ")
            if (details.isNotEmpty()) {
                Text(details, color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
