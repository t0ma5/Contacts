// Numbers without the code of a country, and what they would be with it
package contacts.app.ui

import android.icu.text.Collator
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import contacts.app.R
import contacts.app.data.LocalNumber
import contacts.app.data.NumberChange
import contacts.app.data.changeNumbers
import contacts.app.data.countryName
import contacts.app.data.findLocal
import contacts.app.data.fold
import contacts.app.data.homeCountry
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// top: what is above the list
@Composable
fun NumbersPage(hands: Hands, onClose: () -> Unit, top: @Composable () -> Unit) {
    val app = hands.app
    val people = app.people
    val hidden = app.deleting.hidden
    val colors = MaterialTheme.colorScheme
    var country by rememberSaveable { mutableStateOf(homeCountry(app)) }
    var isChoosing by remember { mutableStateOf(country.isEmpty()) }
    // null: not looked yet
    var found by remember { mutableStateOf<List<LocalNumber>?>(null) }
    var failed by remember { mutableStateOf(false) }
    // Those that stay as they are
    var out by rememberSaveable { mutableStateOf(LongArray(0)) }
    // Until the list is a new one
    var isWriting by remember { mutableStateOf(false) }

    LaunchedEffect(people.changes, hidden, country) {
        val rows = people.rows ?: return@LaunchedEffect
        try {
            found = withContext(Dispatchers.IO) { if (country.isEmpty()) emptyList() else findLocal(app, rows.map { it.person }.filter { it.id !in hidden }, country) }
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Contacts", "Can't look for numbers", e)
            failed = true
        }
        isWriting = false
    }

    val numbers = found
    val chosen = numbers.orEmpty().filter { it.id !in out }

    fun change() {
        if (isWriting) return
        isWriting = true
        val changes = chosen.flatMap { it.changes }
        hands.change({ changeNumbers(app.contentResolver, changes) }) { done -> hands.tellNumbers(done) }
    }

    ToolScreen(stringResource(R.string.clean_up), onClose) {
        Column(Modifier.fillMaxSize()) {
            top()
            Press(stringResource(R.string.address_country), if (country.isEmpty()) stringResource(R.string.choose) else countryName(country)) { isChoosing = true }
            when {
                failed || (people.rows == null && people.failed) -> FailedPage(stringResource(R.string.cant_read), Action(stringResource(R.string.again)) { people.refresh() })
                numbers == null -> Later { Empty(stringResource(R.string.loading)) }
                // The row above asks for one
                country.isEmpty() -> {}
                numbers.isEmpty() -> Empty(stringResource(R.string.all_have_country))
                else -> {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        item("text") {
                            Column(Modifier.page().padding(horizontal = SidePadding, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
                                Text(
                                    pluralStringResource(R.plurals.change_numbers, chosen.size, chosen.size), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    colors.onSurface, style = MaterialTheme.typography.titleMedium,
                                )
                                Text(stringResource(R.string.change_numbers_text), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (numbers.size > 1) {
                            item("all") {
                                val isAll = chosen.size == numbers.size
                                ListRow(stringResource(R.string.all), { out = if (isAll) numbers.map { it.id }.toLongArray() else LongArray(0) }, Modifier.page(), selected = isAll)
                            }
                        }
                        items(numbers, { it.id }) { number ->
                            val isIn = number.id !in out
                            ListRow(
                                number.person.name.ifBlank { stringResource(R.string.no_name) },
                                { out = if (isIn) out + number.id else out.filter { it != number.id }.toLongArray() },
                                Modifier.page(), note = stringResource(R.string.number_becomes, number.from, number.to), selected = isIn,
                            )
                        }
                    }
                    HorizontalDivider(color = colors.outlineVariant)
                    FlowRow(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = SidePadding, vertical = 12.dp),
                        Arrangement.spacedBy(8.dp, Alignment.End), Arrangement.spacedBy(8.dp),
                    ) {
                        LineButton(stringResource(R.string.change), ::change, strong = true, enabled = chosen.isNotEmpty() && !isWriting)
                    }
                }
            }
        }
    }
    if (isChoosing) {
        CountryBox({ isChoosing = false }) {
            isChoosing = false
            if (it != country) {
                found = null
                out = LongArray(0)
                country = it
            }
        }
    }
}

private fun Hands.tellNumbers(done: List<NumberChange>) {
    if (done.isEmpty()) {
        messages.show(app.getString(R.string.not_saved))
        return
    }
    messages.show(
        app.resources.getQuantityString(R.plurals.numbers_changed, done.size, done.size),
        undo = {
            change({ changeNumbers(app.contentResolver, done.map { NumberChange(it.row, it.to, it.from) }) }) {
                if (it.size < done.size) messages.show(app.getString(R.string.not_saved))
            }
        },
    )
}

@Composable
private fun CountryBox(onClose: () -> Unit, onChoose: (String) -> Unit) {
    var words by remember { mutableStateOf("") }
    val all = remember {
        val collator = Collator.getInstance()
        Locale.getISOCountries().map { it to countryName(it) }.sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
    val shown = remember(words) { all.filter { fold(words.trim()) in fold(it.second) } }
    ActionBox(stringResource(R.string.address_country), null, onClose, listOf(Action(stringResource(R.string.cancel), onClick = onClose)), scroll = false) {
        LineField(words, { words = it }, stringResource(R.string.search))
        // Low enough for the keyboard
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
            items(shown, { it.first }) { (code, name) -> BoxRow(name, null) { onChoose(code) } }
        }
    }
}
