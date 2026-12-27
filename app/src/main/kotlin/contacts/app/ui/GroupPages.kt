// Groups: the list of them, the contacts in one, adding contacts, and the groups of a contact
package contacts.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import contacts.app.R
import contacts.app.data.ContactGroup
import contacts.app.data.Person
import contacts.app.data.addGroup
import contacts.app.data.search

// The tab "Groups" of the first page
@Composable
fun GroupsList(hands: Hands, onNew: () -> Unit, onOpen: (ContactGroup) -> Unit) {
    val groups = hands.app.people.groups
    val hidden = hands.app.deleting.hidden
    if (groups.isEmpty()) {
        EmptyStart(stringResource(R.string.no_groups), Action(stringResource(R.string.new_group), onClick = onNew))
        return
    }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = bottom + 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        items(groups, { it.title }) { group ->
            val count = group.members.count { it !in hidden }
            ListRow(group.title, { onOpen(group) }, Modifier.page(), info = pluralStringResource(R.plurals.contacts, count, count))
        }
    }
}

// start: the name it has now, empty = a new group
@Composable
fun GroupNameBox(hands: Hands, start: String, onClose: () -> Unit, onDone: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(start) }
    var isChecked by rememberSaveable { mutableStateOf(false) }
    val now = name.trim()
    // Two with one name would become one
    val isTaken = now != start && hands.app.people.groups.any { it.title.equals(now, ignoreCase = true) && it.title != start }
    val problem = when {
        !isChecked -> null
        now.isEmpty() -> stringResource(R.string.group_no_name)
        isTaken -> stringResource(R.string.group_taken)
        else -> null
    }
    val done = {
        isChecked = true
        if (now.isNotEmpty() && !isTaken) {
            onClose()
            if (now != start) onDone(now)
        }
    }
    Question(
        stringResource(if (start.isEmpty()) R.string.new_group else R.string.rename_group), null,
        stringResource(if (start.isEmpty()) R.string.create else R.string.rename), onClose, done,
    ) {
        LineField(name, { name = it.take(100) }, stringResource(R.string.group_name), problem = problem, onDone = done)
    }
}

@Composable
fun GroupPage(hands: Hands, page: Page, open: (Page) -> Unit, onClose: () -> Unit) {
    val app = hands.app
    val people = app.people
    // With the name it got here: the list has it a moment later
    var titles by rememberSaveable { mutableStateOf(arrayListOf(page.lookup)) }
    val group = people.groups.find { it.title in titles }
    var askName by remember { mutableStateOf(false) }
    // Deleted here or by another app
    LaunchedEffect(group == null, people.rows == null) { if (group == null && people.rows != null) onClose() }
    if (group == null) return

    val hidden = app.deleting.hidden
    val lines = remember(people.rows, group, hidden) { people.rows?.filter { it.person.id in group.members && it.person.id !in hidden } }
    val add = { open(Page(Kinds.MEMBERS, lookup = group.title)) }
    SelectPage(
        hands, group.title, lines, stringResource(R.string.nobody_in_group), onClose, { open(Page(Kinds.ONE, it.person.id, it.person.lookup)) },
        choices = { picked ->
            // Shared without the name of the group: it can say what the user thinks of them
            listOf(
                Choice(R.string.take_out) { hands.takeOut(group, picked) },
                Choice(R.string.share) { hands.share(picked.map { it.id }, picked.singleOrNull()?.name ?: app.getString(R.string.app_name)) },
            )
        },
        icons = {
            IconAction(R.drawable.ic_add, stringResource(R.string.add_contacts), add)
            MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                listOfNotNull(
                    if (group.canEdit) Choice(R.string.rename) { askName = true } else null,
                    if (lines.isNullOrEmpty()) null else Choice(R.string.share) { hands.share(lines.map { it.person.id }, app.getString(R.string.app_name)) },
                    if (lines.isNullOrEmpty()) null else Choice(R.string.export) { hands.export(lines.map { it.person.id }) },
                    if (group.canEdit) Choice(R.string.delete_group) { hands.removeGroup(group) } else null,
                )
            }
        },
        start = Action(stringResource(R.string.add_contacts), onClick = add),
    )
    if (askName) {
        GroupNameBox(hands, group.title, { askName = false }) {
            titles = arrayListOf(group.title, it)
            hands.renameGroup(group, it)
        }
    }
}

// Who else should be in the group
@Composable
fun MembersPage(hands: Hands, page: Page, onClose: () -> Unit) {
    val people = hands.app.people
    var chosen by rememberSaveable { mutableStateOf(LongArray(0)) }
    // null: not searching
    var words by rememberSaveable { mutableStateOf<String?>(null) }
    val hidden = hands.app.deleting.hidden
    val others = remember(people.rows, people.groups, hidden) {
        val inIt = people.groups.find { it.title == page.lookup }?.members.orEmpty()
        people.rows.orEmpty().filter { it.person.id !in inIt && it.person.id !in hidden }
    }
    val shown = remember(others, words) { words?.let { search(others, it) } ?: others }
    // Also those that the search doesn't show now: they are counted at the top
    val picked = remember(others, chosen) {
        val ids = chosen.toSet()
        others.filter { it.person.id in ids }.map { it.person }
    }
    BackHandler(onBack = onClose)
    BackHandler(words != null) { words = null }

    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout()) {
        if (words != null) {
            SearchRow(words.orEmpty(), { words = it }, stringResource(R.string.search), stringResource(R.string.close_search)) { words = null }
        } else {
            SelectionRow(pluralStringResource(R.plurals.selected, picked.size, picked.size), stringResource(R.string.close), onClose) {
                IconAction(R.drawable.ic_search, stringResource(R.string.search), { words = "" })
                if (picked.isNotEmpty()) {
                    IconAction(R.drawable.ic_check, stringResource(R.string.add_to_group, page.lookup), {
                        onClose()
                        hands.addToGroup(page.lookup, picked)
                    })
                }
            }
        }
        when {
            people.rows == null -> Later { Empty(stringResource(R.string.loading)) }
            shown.isNotEmpty() -> PeopleList(
                hands, shown, words, chosen.toSet(),
                { line -> line.person.id.let { id -> chosen = if (id in chosen) chosen.filter { it != id }.toLongArray() else chosen + id } }, null,
            )
            words != null -> Empty(stringResource(R.string.nothing_found))
            else -> Empty(stringResource(R.string.all_in_group))
        }
    }
}

// In which groups these contacts are. A group is on only if all of them are in it.
@Composable
fun GroupsBox(hands: Hands, people: List<Person>, onClose: () -> Unit) {
    val groups = hands.app.people.groups
    // Only what was pressed: the others stay as they are
    val pressed = remember { mutableStateMapOf<String, Boolean>() }
    var askName by remember { mutableStateOf(false) }
    fun isIn(group: ContactGroup) = people.all { it.id in group.members }

    if (askName) {
        GroupNameBox(hands, "", { askName = false }) { name ->
            hands.change({ addGroup(hands.app, name) }) { pressed[name] = true }
        }
        return
    }
    ActionBox(
        stringResource(R.string.groups), if (people.size == 1) null else pluralStringResource(R.plurals.contacts, people.size, people.size), onClose,
        listOf(
            Action(stringResource(R.string.new_group)) { askName = true },
            Action(stringResource(R.string.cancel), onClick = onClose),
            Action(stringResource(R.string.done), strong = true) {
                onClose()
                hands.setGroups(people, groups.mapNotNull { group -> pressed[group.title]?.takeIf { it != isIn(group) }?.let { group to it } })
            },
        ),
    ) {
        if (groups.isEmpty()) {
            Text(stringResource(R.string.no_groups), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        } else {
            Column { for (group in groups) CheckRow(group.title, null, pressed[group.title] ?: isIn(group)) { pressed[group.title] = it } }
        }
    }
}
