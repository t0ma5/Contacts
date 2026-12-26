// The pages that only other apps open
package contacts.app.ui

import android.content.ContentUris
import android.net.Uri
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import contacts.app.R
import contacts.app.data.Field
import contacts.app.data.Kind
import contacts.app.data.Person
import contacts.app.data.Request
import contacts.app.data.contactFor
import contacts.app.data.contactUri
import contacts.app.data.readCards
import contacts.app.data.search
import contacts.app.data.typeName
import contacts.app.data.visible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Another app is waiting. answer: what it gets, and whether it may read that without access to contacts. leave: it gets nothing.
class Visit(val request: Request, val answer: (Uri?, Boolean) -> Unit, val leave: () -> Unit)

// As Android wants it: the key finds the contact also after its number has changed. 0: saved, but the number isn't known.
fun answerFor(id: Long, lookup: String): Uri? = if (id == 0L) null else if (lookup.isEmpty()) contactUri(id) else Contacts.getLookupUri(id, lookup)

// Looks which contact the other app means. onMissing: what is done if it isn't here, null = the user is told.
@Composable
fun FindPage(request: Request, onClose: () -> Unit, onMissing: (() -> Unit)?, onFound: (Long, String) -> Unit) {
    val context = LocalContext.current
    var isGone by remember { mutableStateOf(false) }
    LaunchedEffect(request) {
        val contact = withContext(Dispatchers.IO) {
            try {
                contactFor(context.contentResolver, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Contacts", "Can't find the contact", e)
                null
            }
        }
        when {
            contact != null -> onFound(contact.first, contact.second)
            onMissing != null -> onMissing()
            else -> isGone = true
        }
    }
    ToolScreen(stringResource(R.string.contact), onClose) {
        if (isGone) FailedPage(stringResource(R.string.contact_gone), Action(stringResource(R.string.close), onClick = onClose))
    }
}

// onNew: null if only a contact that is here can be chosen. onContact: what was chosen, if not only a part of it is wanted.
@Composable
fun ChoosePage(hands: Hands, visit: Visit, onNew: (() -> Unit)?, onContact: (Person) -> Unit) {
    val app = hands.app
    val people = app.people
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kind = (visit.request as? Request.Choose)?.kind
    // null: not searching
    var words by rememberSaveable { mutableStateOf<String?>(null) }
    // Several numbers of one contact
    var several by remember { mutableStateOf<List<Field>>(emptyList()) }
    val hidden = app.deleting.hidden
    val shown = remember(people.rows, hidden, words) {
        val all = people.rows.orEmpty().filter {
            it.person.id !in hidden && when (kind) {
                Kind.PHONE -> it.person.numbers.isNotEmpty()
                Kind.EMAIL -> it.person.emails.isNotEmpty()
                else -> true
            }
        }
        words?.let { search(all, it) } ?: all
    }

    fun give(field: Field) = visit.answer(ContentUris.withAppendedId(Data.CONTENT_URI, field.id), true)

    fun choose(person: Person) {
        if (kind == null) {
            onContact(person)
            return
        }
        scope.launch {
            val fields = withContext(Dispatchers.IO) {
                try {
                    readCards(context, listOf(person.id)).firstOrNull()?.visible()?.filter { it.kind == kind }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Contacts", "Can't read the contact", e)
                    emptyList()
                }
            }
            when (fields.size) {
                0 -> hands.messages.show(
                    app.getString(
                        when (kind) {
                            Kind.PHONE -> R.string.contact_no_number
                            Kind.EMAIL -> R.string.contact_no_email
                            else -> R.string.contact_no_address
                        },
                    ),
                )
                1 -> give(fields[0])
                else -> several = fields
            }
        }
    }

    val content: @Composable () -> Unit = {
        if (onNew != null && words == null) {
            val new = visit.request.fields.joinToString(", ") { field -> field.values.filter { it.isNotBlank() }.joinToString(" ") }
            Press(stringResource(R.string.new_contact), new.ifEmpty { stringResource(R.string.new_contact_note) }) { onNew() }
        }
        when {
            people.rows == null && people.failed -> FailedPage(stringResource(R.string.cant_read), Action(stringResource(R.string.again)) { people.refresh() })
            people.rows == null -> Later { Empty(stringResource(R.string.loading)) }
            shown.isNotEmpty() -> PeopleList(hands, shown, words, null, { choose(it.person) }, null)
            words != null -> Empty(stringResource(R.string.nothing_found))
            else -> Empty(
                stringResource(
                    when (kind) {
                        Kind.PHONE -> R.string.nobody_with_number
                        Kind.EMAIL -> R.string.nobody_with_email
                        else -> R.string.no_contacts
                    },
                ),
            )
        }
    }
    if (words != null) {
        BackHandler { words = null }
        Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout()) {
            SearchRow(words.orEmpty(), { words = it }, stringResource(R.string.search), stringResource(R.string.close_search)) { words = null }
            content()
        }
    } else {
        ToolScreen(stringResource(if (onNew != null) R.string.add_to_contacts else R.string.choose_contact), visit.leave, {
            IconAction(R.drawable.ic_search, stringResource(R.string.search), { words = "" })
        }) { content() }
    }
    if (several.isNotEmpty()) {
        ActionBox(stringResource(several[0].kind.title), null, { several = emptyList() }, listOf(Action(stringResource(R.string.cancel)) { several = emptyList() })) {
            Column {
                for (field in several) BoxRow(field.values.filter { it.isNotBlank() }.joinToString(", "), typeName(context, field)) { give(field) }
            }
        }
    }
}
