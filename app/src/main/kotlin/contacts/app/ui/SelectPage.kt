// A page with a list of contacts in which several can be selected: a group, the bin, the hidden ones, what needs a clean-up
package contacts.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import contacts.app.R
import contacts.app.data.Person
import contacts.app.data.Row as PersonLine

// lines: null = not read yet. choices: what can be done with those that are selected. icons: at the right while nothing is
// selected. start: the first step while the list is empty. version: goes up when a photo may be another one.
@Composable
fun SelectPage(
    hands: Hands,
    title: String,
    lines: List<PersonLine>?,
    empty: String,
    onClose: () -> Unit,
    onOpen: (PersonLine) -> Unit,
    choices: (List<Person>) -> List<Choice>,
    icons: @Composable () -> Unit = {},
    start: Action? = null,
    version: Int = hands.app.people.changes,
    note: ((Person) -> String?)? = null,
    top: @Composable () -> Unit = {},
) {
    // null: not selecting
    var chosen by rememberSaveable { mutableStateOf<LongArray?>(null) }
    val picked = remember(lines, chosen) {
        val ids = chosen?.toSet().orEmpty()
        lines.orEmpty().filter { it.person.id in ids }.map { it.person }
    }
    BackHandler(onBack = onClose)
    BackHandler(chosen != null) { chosen = null }

    fun toggle(id: Long) {
        val now = chosen ?: LongArray(0)
        chosen = if (id in now) now.filter { it != id }.toLongArray() else now + id
    }

    // One column for both: otherwise the list would begin at the top again
    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout()) {
        if (chosen != null) {
            SelectionRow(pluralStringResource(R.plurals.selected, picked.size, picked.size), stringResource(R.string.close), { chosen = null }) {
                MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                    val all = Choice(R.string.select_all) { chosen = lines.orEmpty().map { it.person.id }.toLongArray() }
                    val more = if (picked.isEmpty()) emptyList() else choices(picked).map { choice ->
                        Choice(choice.text, choice.checked, choice.divider) {
                            chosen = null
                            choice.action()
                        }
                    }
                    listOf(all) + more
                }
            }
        } else {
            TopRow {
                IconAction(R.drawable.ic_back, stringResource(R.string.back), onClose, Modifier.padding(start = 6.dp))
                Caps(title, Modifier.weight(1f).padding(start = 6.dp, end = 12.dp).semantics { heading() }, MaterialTheme.typography.labelLarge)
                icons()
            }
            top()
        }
        when {
            lines == null -> Later { Empty(stringResource(R.string.loading)) }
            lines.isNotEmpty() -> PeopleList(
                hands, lines, null, chosen?.toSet(), { if (chosen != null) toggle(it.person.id) else onOpen(it) }, { toggle(it.person.id) }, version, note,
            )
            start != null -> EmptyStart(empty, start)
            else -> Empty(empty)
        }
    }
}
