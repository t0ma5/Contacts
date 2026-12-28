// One contact
package contacts.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import contacts.app.R
import contacts.app.data.COMPANY
import contacts.app.data.Card
import contacts.app.data.DEPARTMENT
import contacts.app.data.Day
import contacts.app.data.Field
import contacts.app.data.Kind
import contacts.app.data.Person
import contacts.app.data.TITLE
import contacts.app.data.contactWith
import contacts.app.data.findContact
import contacts.app.data.partsOf
import contacts.app.data.placeName
import contacts.app.data.readCards
import contacts.app.data.readLinks
import contacts.app.data.readPhoto
import contacts.app.data.separate
import contacts.app.data.takeBack
import contacts.app.data.typeName
import contacts.app.data.visible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// What reading a contact can end with
private sealed interface Reading {
    object Gone : Reading
    object Failed : Reading
    // parts: what it would be separated into, see partsOf. Empty: nothing was joined by hand.
    class Done(val card: Card, val photo: ImageBitmap?, val places: List<String>, val parts: List<List<Long>>) : Reading
}

// known: the entries of the contact that is open. If they are gone, another one with the same name must not take its place.
private suspend fun readOne(context: Context, page: Page, known: List<Long>?): Reading = withContext(Dispatchers.IO) {
    try {
        val id = (if (known.isNullOrEmpty()) findContact(context.contentResolver, page.id, page.lookup) else contactWith(context.contentResolver, known))
            ?: return@withContext Reading.Gone
        val card = readCards(context, listOf(id)).firstOrNull() ?: return@withContext Reading.Gone
        val photo = if (card.hasPhoto) readPhoto(context.contentResolver, id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } else null
        Reading.Done(card, photo?.asImageBitmap(), card.entries.map { placeName(context, it.account) }.distinct(), partsOfCard(context, card))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Reading.Failed
    }
}

private fun partsOfCard(context: Context, card: Card): List<List<Long>> {
    val entries = card.entries.map { it.id }
    if (entries.size < 2) return emptyList()
    val together = try {
        readLinks(context.contentResolver).together
    } catch (e: RuntimeException) {
        // The contact can be shown without them
        Log.w("Contacts", "Can't read the links", e)
        emptySet()
    }
    return partsOf(entries, together)
}

// onDeleted: the page must go, but "Undo" must stay
@Composable
fun OnePage(hands: Hands, page: Page, open: (Page) -> Unit, onDeleted: () -> Unit, onClose: () -> Unit) {
    val app = hands.app
    val context = LocalContext.current
    var found by remember { mutableStateOf<Reading?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(app.people.changes, tries) {
        val now = readOne(context, page, (found as? Reading.Done)?.card?.entries?.map { it.id })
        // Deleted by another app or by synchronisation
        if (now == Reading.Gone) onClose() else found = now
    }
    val done = found as? Reading.Done
    var askSeparate by remember { mutableStateOf(false) }
    var askIcon by remember { mutableStateOf(false) }
    val takesIcons = remember { app.home.isPossible() }

    // In the scope of the app: it is done also if the page is left now. null: it didn't work.
    suspend fun <T> write(change: () -> T?): T? {
        val done = withContext(Dispatchers.IO) {
            try {
                change()
            } catch (e: Exception) {
                Log.w("Contacts", "Not separated or joined again", e)
                null
            }
        }
        app.people.read()
        if (done == null) hands.messages.show(app.getString(R.string.not_saved))
        return done
    }

    fun apart(parts: List<List<Long>>) {
        askSeparate = false
        app.scope.launch {
            val done = write { separate(context.contentResolver, parts) } ?: return@launch
            hands.messages.show(
                app.resources.getQuantityString(R.plurals.separated, done.contacts, done.contacts),
                undo = {
                    app.scope.launch {
                        write {
                            takeBack(context.contentResolver, done)
                            true
                        }
                    }
                },
            )
        }
    }

    ToolScreen(stringResource(R.string.contact), onClose, {
        if (done != null) {
            val card = done.card
            IconAction(
                if (card.starred) R.drawable.ic_star_filled else R.drawable.ic_star,
                stringResource(if (card.starred) R.string.remove_favorite else R.string.add_favorite),
                { app.scope.launch { setStars(hands, listOf(card.id), !card.starred) } },
            )
            IconAction(R.drawable.ic_edit, stringResource(R.string.edit), { open(Page(Kinds.EDIT, card.id, card.lookup)) })
            MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                listOfNotNull(
                    Choice(R.string.share) { hands.share(listOf(card.id), card.name) },
                    Choice(R.string.code) { open(Page(Kinds.CODE, card.id, card.lookup)) },
                    if (!takesIcons) null else Choice(R.string.to_home) {
                        if (card.of(Kind.PHONE).isEmpty()) hands.toHome(person(card), null) else askIcon = true
                    },
                    Choice(R.string.groups) { hands.grouping = listOf(person(card)) },
                    Choice(R.string.hide) { hands.hiding = listOf(person(card)) },
                    if (done.parts.size < 2) null else Choice(R.string.separate) { askSeparate = true },
                    Choice(R.string.delete) {
                        onDeleted()
                        hands.delete(listOf(card.id to card.entries.map { it.id }))
                    },
                )
            }
        }
    }) {
        when {
            done != null -> WholeCard(hands, done.card, done.photo, done.places.joinToString("\n"))
            found == Reading.Failed -> FailedPage(stringResource(R.string.cant_read), Action(stringResource(R.string.again)) { tries++ })
        }
    }
    if (askIcon && done != null) {
        HomeBox(done.card, { askIcon = false }) { number ->
            askIcon = false
            hands.toHome(person(done.card), number)
        }
    }
    if (askSeparate && done != null) {
        Question(
            stringResource(R.string.separate_title), stringResource(R.string.separate_text),
            stringResource(R.string.separate), { askSeparate = false }, { apart(done.parts) },
        )
    }
}

// As far as groups, hiding and the home screen need it
private fun person(card: Card) = Person(card.id, card.lookup, card.name, card.name, card.starred, null, emptyList(), emptyList(), card.entries.map { it.id })

// places: where it is kept
@Composable
fun WholeCard(hands: Hands, card: Card, photo: ImageBitmap?, places: String) {
    val name = card.name.ifBlank { stringResource(R.string.no_name) }
    val fields = remember(card) { card.visible().filter { it.kind != Kind.NAME } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.page().padding(bottom = 24.dp)) {
            if (photo != null) {
                Tile(photo, name, 160.dp, Modifier.padding(start = SidePadding, top = 8.dp, bottom = 8.dp))
            }
            Text(
                name, Modifier.padding(horizontal = SidePadding, vertical = 12.dp).semantics { heading() },
                MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.headlineSmall,
            )
            fields.forEach { FieldRow(hands, it) }
            if (card.groups.isNotEmpty()) {
                Group(R.string.groups)
                Quiet(card.groups.joinToString(", "))
            }
            Group(R.string.kept_in)
            Quiet(places)
        }
    }
}

@Composable
private fun Quiet(text: String) =
    Text(text, Modifier.padding(horizontal = SidePadding, vertical = 4.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

// What a tap opens. null: nothing.
private fun opens(field: Field): Intent? = when (field.kind) {
    // The phone app with the number in it. It calls only when the user presses its button.
    Kind.PHONE -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", field.value, null))
    Kind.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", field.value, null))
    Kind.ADDRESS -> Intent(Intent.ACTION_VIEW, ("geo:0,0?q=" + Uri.encode(field.values.filter { it.isNotBlank() }.joinToString(", "))).toUri())
    Kind.WEBSITE -> {
        val address = if ("://" in field.value) field.value else "https://" + field.value
        // Contacts can come from anywhere, so nothing but web pages
        address.toUri().takeIf { it.scheme.equals("https", true) || it.scheme.equals("http", true) }?.let { Intent(Intent.ACTION_VIEW, it) }
    }
    else -> null
}

fun textOf(field: Field): String = when (field.kind) {
    Kind.DATE -> Day.parse(field.value)?.inWords() ?: field.value
    Kind.WORK -> listOf(field.values[TITLE], field.values[DEPARTMENT], field.values[COMPANY]).filter { it.isNotBlank() }.joinToString("\n")
    Kind.ADDRESS -> {
        val (street, box, area, code, city) = field.values
        listOf(street, box, area, "$code $city".trim()).plus(field.values.drop(5)).filter { it.isNotBlank() }.joinToString("\n")
    }
    else -> field.value
}

@Composable
private fun FieldRow(hands: Hands, field: Field) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val text = textOf(field)
    val intent = remember(field) { opens(field) }
    val copied = stringResource(R.string.copied)
    val copy = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
        // Newer ones show it by themselves
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) hands.messages.show(copied)
    }
    Column {
        HorizontalDivider(Modifier.padding(horizontal = SidePadding), color = colors.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                // Without something to open, a tap copies as well
                .combinedClickable(onLongClickLabel = stringResource(R.string.copy), onLongClick = copy, onClick = { if (intent != null) hands.start(intent) else copy() })
                .heightIn(min = 60.dp)
                .padding(start = SidePadding, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp), Arrangement.spacedBy(2.dp)) {
                Text(text, color = colors.onSurface, style = MaterialTheme.typography.bodyLarge)
                Text(typeName(context, field), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (field.kind == Kind.PHONE) {
                IconAction(R.drawable.ic_message, stringResource(R.string.message), { hands.start(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", field.value, null))) })
            } else {
                Box(Modifier.padding(end = SidePadding - 4.dp))
            }
        }
    }
}
