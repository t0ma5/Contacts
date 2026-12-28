// What needs a clean-up: duplicates, contacts without a number or a name, and numbers without the code of a country
package contacts.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import contacts.app.R

private enum class Untidy(val title: Int, val empty: Int) {
    DUPLICATES(R.string.duplicates, R.string.no_duplicates),
    NO_NUMBER(R.string.no_number, R.string.all_have_number),
    NO_NAME(R.string.no_name, R.string.all_have_name),
    NO_COUNTRY(R.string.no_country, R.string.all_have_country),
}

@Composable
fun CleanPage(hands: Hands, open: (Page) -> Unit, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Untidy.DUPLICATES) }
    val scroll = rememberScrollState()
    val tabs: @Composable () -> Unit = { Tabs(Untidy.entries.map { it to stringResource(it.title) }, tab, scroll) { tab = it } }
    if (tab == Untidy.DUPLICATES) {
        DuplicatesPage(hands, open, onClose, tabs)
        return
    }
    if (tab == Untidy.NO_COUNTRY) {
        NumbersPage(hands, onClose, tabs)
        return
    }
    val people = hands.app.people
    val hidden = hands.app.deleting.hidden
    val isNumber = tab == Untidy.NO_NUMBER
    val lines = remember(people.rows, hidden, isNumber) {
        people.rows?.filter { it.person.id !in hidden && if (isNumber) it.person.numbers.isEmpty() else !it.person.isNamed }
    }
    // Each list has its own selection
    key(tab) {
        SelectPage(
            hands, stringResource(R.string.clean_up), lines, stringResource(tab.empty), onClose, { open(Page(Kinds.ONE, it.person.id, it.person.lookup)) },
            choices = { picked -> listOf(Choice(R.string.delete) { hands.delete(picked.map { it.id to it.entries }) }) },
            // What there is instead
            note = { person -> (person.numbers + person.other).filter { it != person.name }.joinToString(", ").ifEmpty { null } },
            top = tabs,
        )
    }
}
