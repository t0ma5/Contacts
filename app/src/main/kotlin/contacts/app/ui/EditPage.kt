// A new contact, or changing one
package contacts.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.ContactsContract
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import contacts.app.ContactsApp
import contacts.app.R
import contacts.app.data.Card
import contacts.app.data.ChangedMeanwhileException
import contacts.app.data.FAMILY
import contacts.app.data.Field
import contacts.app.data.GIVEN
import contacts.app.data.HIDDEN
import contacts.app.data.Kind
import contacts.app.data.PhotoChange
import contacts.app.data.Place
import contacts.app.data.contactWith
import contacts.app.data.findContact
import contacts.app.data.newPlace
import contacts.app.data.noPlaceFor
import contacts.app.data.placeName
import contacts.app.data.readCards
import contacts.app.data.readPhoto
import contacts.app.data.saveContact
import contacts.app.data.squarePhoto
import contacts.app.data.typeName
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Everything that is read before the page can be shown
private class Start(val card: Card?, val place: Place, val placeName: String, val photo: ImageBitmap?)

// known: the entries of the contact, if something was typed before Android stopped the app. If they are gone by now,
// what was typed becomes a new contact: it must not end in another one with the same name.
private suspend fun readStart(app: ContactsApp, page: Page, known: List<Long>?): Start? = withContext(Dispatchers.IO) {
    val context: Context = app
    try {
        if (page.lookup == HIDDEN) {
            // It never goes to an account
            val place = Place(null, false)
            if (page.id == 0L) return@withContext Start(null, place, "", null)
            val kept = app.keeping.hidden.get(page.id) ?: return@withContext null
            return@withContext Start(kept.card, place, "", kept.photo?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap())
        }
        val place = newPlace(context)
        val name = placeName(context, place.account)
        if (page.id == 0L) return@withContext Start(null, place, name, null)
        val id = if (known == null) findContact(context.contentResolver, page.id, page.lookup) ?: return@withContext null
        else contactWith(context.contentResolver, known) ?: return@withContext Start(null, place, name, null)
        val card = readCards(context, listOf(id)).firstOrNull() ?: return@withContext null
        val photo = if (card.hasPhoto) readPhoto(context.contentResolver, id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } else null
        Start(card, place, name, photo?.asImageBitmap())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Contacts", "Can't read the contact", e)
        null
    }
}

// given: what another app wants to add. onSaved: number and key of the contact.
@Composable
fun EditPage(hands: Hands, page: Page, given: List<Field>, onClose: () -> Unit, onSaved: (Long, String) -> Unit) {
    val app = hands.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var start by remember { mutableStateOf<Start?>(null) }
    var draft by rememberSaveable(stateSaver = Draft.Keeper) { mutableStateOf<Draft?>(null) }
    var askLeave by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    // Saving was tried: what is wrong is shown now
    var isChecked by rememberSaveable { mutableStateOf(false) }
    val isHidden = page.lookup == HIDDEN
    // Another app changed it, and the user was told
    var force by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val now = readStart(app, page, draft?.entries)
        if (now == null) {
            hands.messages.show(app.getString(R.string.cant_read))
            onClose()
            return@LaunchedEffect
        }
        start = now
        if (draft == null) draft = Draft.of(now.card, given)
    }

    fun leave() {
        draft?.photo?.let { File(it).delete() }
        onClose()
    }

    fun close() {
        if (isSaving) return
        val now = draft
        // What came from another app and was not touched is no loss
        val isAsGiven = given.isNotEmpty() && now != null && now.photo == null && !now.noPhoto && now.fields == Draft.of(start?.card, given).fields
        if (now?.isChanged == true && !isAsGiven) askLeave = true else leave()
    }

    fun save() {
        val now = draft ?: return
        val card = start?.card
        if (isSaving) return
        isChecked = true
        if (now.lines.any { it.isWrong }) return
        val fields = now.fields.filterNot { it.isEmpty }
        if (fields.isEmpty() && now.photo == null) {
            hands.messages.show(app.getString(R.string.nothing_typed))
            return
        }
        if (card != null && !now.isChanged) {
            onSaved(card.id, if (isHidden) HIDDEN else card.lookup)
            return
        }
        isSaving = true
        // In the scope of the app: it is saved also if the app is left now
        app.scope.launch {
            try {
                val (id, lookup) = withContext(Dispatchers.IO) {
                    val photo = now.photo?.let { PhotoChange.New(File(it).readBytes()) } ?: if (now.noPhoto) PhotoChange.Remove else PhotoChange.Keep
                    if (isHidden) {
                        val id = app.keeping.save(page.id, fields, photo)
                        now.photo?.let { File(it).delete() }
                        return@withContext id to HIDDEN
                    }
                    val id = saveContact(context, card, now.before, fields, photo, force)
                    now.photo?.let { File(it).delete() }
                    // It is saved. If it can't be read now, that must not look like a failure, or it would be saved twice.
                    val lookup = try {
                        readCards(context, listOf(id)).firstOrNull()?.lookup
                    } catch (e: Exception) {
                        Log.w("Contacts", "Saved, but not read", e)
                        null
                    }
                    id to lookup.orEmpty()
                }
                if (isHidden) app.keeping.read() else app.people.read()
                onSaved(id, lookup)
            } catch (_: ChangedMeanwhileException) {
                force = true
                hands.messages.show(app.getString(R.string.changed_meanwhile))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Android refused it, or access was taken away. The page stays with everything that was typed.
                Log.w("Contacts", "Not saved", e)
                hands.messages.show(app.getString(R.string.not_saved_typed))
            } finally {
                isSaving = false
            }
        }
    }

    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    squarePhoto(context.contentResolver, uri)?.let { bytes -> File.createTempFile("draft", ".jpg", context.cacheDir).apply { writeBytes(bytes) } }
                } catch (_: IOException) {
                    null
                }
            }
            if (file == null) {
                hands.messages.show(app.getString(R.string.cant_read_photo))
            } else {
                draft?.photo?.let { File(it).delete() }
                draft?.photo = file.path
                draft?.noPhoto = false
            }
        }
    }

    ToolScreen(stringResource(if (page.id != 0L) R.string.edit else if (isHidden) R.string.new_hidden else R.string.new_contact), ::close, {
        if (draft != null && start != null) IconAction(R.drawable.ic_check, stringResource(R.string.save), ::save, enabled = !isSaving)
    }) {
        val now = draft
        val from = start
        if (now != null && from != null) {
            Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (from.place.online && from.card?.home == null) OnlineNotice(hands, from.placeName)
                // Not dropped without a word: the other app may have sent a note that matters
                val left = remember(from.card, given) { from.card?.fields.orEmpty().noPlaceFor(given) }
                if (left.isNotEmpty()) Notice(stringResource(R.string.not_added, left.map { stringResource(it.title) }.joinToString(", ")))
                Column(Modifier.page().padding(horizontal = SidePadding).padding(top = 12.dp, bottom = 32.dp), Arrangement.spacedBy(16.dp)) {
                    PhotoLine(now, from) {
                        try {
                            pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        } catch (_: ActivityNotFoundException) {
                            hands.messages.show(app.getString(R.string.no_app))
                        }
                    }
                    for (line in now.lines) key(line.key) { LineEditor(now, line, isChecked) }
                    AddField(now)
                }
            }
        }
    }
    if (askLeave) {
        Question(stringResource(R.string.leave_title), stringResource(R.string.leave_text), stringResource(R.string.leave), { askLeave = false }, {
            askLeave = false
            leave()
        }, danger = true)
    }
}

// Android doesn't allow contacts that are only on the phone while its own setting says something else
@Composable
private fun OnlineNotice(hands: Hands, place: String) =
    Notice(stringResource(R.string.online_notice, place), Action(stringResource(R.string.change)) { openPlaceSettings(hands) })

fun openPlaceSettings(hands: Hands) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) hands.start(Intent(ContactsContract.Settings.ACTION_SET_DEFAULT_ACCOUNT))
}

@Composable
private fun PhotoLine(draft: Draft, start: Start, onChoose: () -> Unit) {
    val new = remember(draft.photo) { draft.photo?.let { BitmapFactory.decodeFile(it) }?.asImageBitmap() }
    val shown = new ?: start.photo.takeIf { !draft.noPhoto }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (shown != null) Tile(shown, "", 72.dp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LineButton(stringResource(if (shown == null) R.string.choose_photo else R.string.other_photo), onChoose)
            if (shown != null) {
                LineButton(stringResource(R.string.remove), {
                    draft.photo?.let { File(it).delete() }
                    draft.photo = null
                    draft.noPhoto = start.card?.hasPhoto == true
                })
            }
        }
    }
}

private val NameLabels = listOf(R.string.name_prefix, R.string.name_first, R.string.name_middle, R.string.name_last, R.string.name_suffix)
private val WorkLabels = listOf(R.string.work_company, R.string.work_department, R.string.work_title)
private val AddressLabels = listOf(
    R.string.address_street, R.string.address_box, R.string.address_area, R.string.address_code, R.string.address_city, R.string.address_region, R.string.address_country,
)

// Shown only if something is in them, or if they were asked for
private val RareAddressParts = setOf(1, 2, 5)

@Composable
private fun LineEditor(draft: Draft, line: Line, isChecked: Boolean) {
    val kind = line.field.kind
    // Only what is typed most, until more is asked for
    var isWhole by rememberSaveable { mutableStateOf(false) }

    fun type(at: Int, text: String) = draft.change(line.copy(parts = line.parts.toMutableList().also { it[at] = text }))

    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        if (kind != Kind.NAME) {
            HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (kind.typeColumn != null) TypeButton(line.field) { draft.change(line.copy(field = it)) }
                    else Caps(stringResource(kind.title), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconAction(R.drawable.ic_close, stringResource(R.string.remove_field, stringResource(kind.title)), { draft.remove(line) })
            }
        }
        when {
            kind == Kind.NAME -> {
                line.parts.forEachIndexed { i, text ->
                    if (isWhole || i == GIVEN || i == FAMILY || line.field.values[i].isNotEmpty() || text.isNotEmpty()) {
                        Typed(text, { type(i, it) }, stringResource(NameLabels[i]), KeyboardType.Text, KeyboardCapitalization.Words)
                    }
                }
                if (!isWhole) LineButton(stringResource(R.string.more_name), { isWhole = true })
            }
            kind == Kind.WORK -> line.parts.forEachIndexed { i, text ->
                Typed(text, { type(i, it) }, stringResource(WorkLabels[i]), KeyboardType.Text, KeyboardCapitalization.Sentences)
            }
            kind == Kind.ADDRESS -> {
                line.parts.forEachIndexed { i, text ->
                    if (isWhole || i !in RareAddressParts || line.field.values[i].isNotEmpty() || text.isNotEmpty()) {
                        Typed(text, { type(i, it) }, stringResource(AddressLabels[i]), KeyboardType.Text, KeyboardCapitalization.Words, lines = i == 0 && '\n' in text)
                    }
                }
                if (!isWhole) LineButton(stringResource(R.string.more_address), { isWhole = true })
            }
            line.isDate -> {
                val problem = if (isChecked && line.isWrong) stringResource(R.string.wrong_date) else null
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.day, R.string.month, R.string.year).forEachIndexed { i, label ->
                        Box(Modifier.weight(1f)) { Typed(line.parts[i], { type(i, it.filter(Char::isDigit).take(4)) }, stringResource(label), KeyboardType.Number, problem = problem) }
                    }
                }
                if (problem != null) {
                    Text(problem, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            else -> Typed(
                line.parts[0], { type(0, it) }, stringResource(kind.title),
                when (kind) {
                    Kind.PHONE -> KeyboardType.Phone
                    Kind.EMAIL -> KeyboardType.Email
                    Kind.WEBSITE -> KeyboardType.Uri
                    else -> KeyboardType.Text
                },
                if (kind == Kind.NOTE) KeyboardCapitalization.Sentences else if (kind == Kind.RELATION || kind == Kind.NICKNAME) KeyboardCapitalization.Words else KeyboardCapitalization.None,
                lines = kind == Kind.NOTE,
            )
        }
    }
}

@Composable
private fun Typed(
    text: String, onChange: (String) -> Unit, label: String, type: KeyboardType, capitals: KeyboardCapitalization = KeyboardCapitalization.None, lines: Boolean = false,
    problem: String? = null,
) {
    val focus = LocalFocusManager.current
    LineField(
        text, onChange, label, problem = problem, showProblem = false,
        keyboard = KeyboardOptions(capitalization = capitals, keyboardType = type, imeAction = if (lines) ImeAction.Default else ImeAction.Next),
        lines = lines,
    ) { focus.moveFocus(FocusDirection.Next) }
}

// "Mobile", and a tap offers the others
@Composable
private fun TypeButton(field: Field, onChange: (Field) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    // null: not asking for a name of its own
    var own by remember { mutableStateOf<String?>(null) }
    Box {
        LineButton(typeName(context, field), { open = true })
        ChoiceMenu(open, { open = false }) {
            field.kind.types.map { (type, name) -> Choice(name, type == field.type) { onChange(field.copy(type = type, label = "")) } } +
                Choice(R.string.own_type, field.type == field.kind.custom) { own = field.label }
        }
    }
    own?.let { text ->
        val done = {
            if (text.isNotBlank()) onChange(field.copy(type = field.kind.custom, label = text.trim()))
            own = null
        }
        Question(stringResource(R.string.own_type), null, stringResource(R.string.done), { own = null }, done) {
            LineField(text, { own = it }, stringResource(R.string.own_type_label), onDone = done)
        }
    }
}

@Composable
private fun AddField(draft: Draft) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 8.dp)) {
        LineButton(stringResource(R.string.add_field), { open = true })
        ChoiceMenu(open, { open = false }) {
            Kind.entries
                .filter { kind -> kind != Kind.NAME && !(kind.single && draft.lines.any { it.field.kind == kind }) }
                .map { kind -> Choice(kind.title) { draft.add(Field.empty(kind)) } }
        }
    }
}
