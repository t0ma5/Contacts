// The first page: all contacts or the favorites, search and selecting
package contacts.app.ui

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import contacts.app.R
import contacts.app.data.Row as PersonLine
import contacts.app.data.Person
import contacts.app.data.addGroup
import contacts.app.data.fold
import contacts.app.data.search
import contacts.app.data.star
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Letters at the side are of no use in a short list
private const val LONG_LIST = 30

// Deleting that many at once is asked first, although there is "Undo"
private const val MANY = 10

private enum class Tab(val title: Int) { ALL(R.string.all), FAVORITES(R.string.favorites), GROUPS(R.string.groups) }

@Composable
fun ListPage(hands: Hands, open: (Page) -> Unit) {
    val app = hands.app
    val scope = rememberCoroutineScope()
    val people = app.people
    var tab by rememberSaveable { mutableStateOf(Tab.ALL) }
    val favorites = tab == Tab.FAVORITES
    var askGroup by remember { mutableStateOf(false) }
    // null: not searching
    var words by rememberSaveable { mutableStateOf<String?>(null) }
    // null: not selecting
    var chosen by rememberSaveable { mutableStateOf<LongArray?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    val hidden = app.deleting.hidden
    val shown = remember(people.rows, hidden, favorites, words) {
        val all = people.rows.orEmpty().filter { it.person.id !in hidden && (!favorites || it.person.starred) }
        words?.let { search(all, it) } ?: all
    }
    // Only what is on the screen: nobody deletes what they can't see
    val picked = remember(shown, chosen) {
        val ids = chosen?.toSet().orEmpty()
        shown.filter { it.person.id in ids }
    }

    BackHandler(words != null) { words = null }
    BackHandler(chosen != null) { chosen = null }

    fun toggle(id: Long) {
        val now = chosen ?: LongArray(0)
        chosen = if (id in now) now.filter { it != id }.toLongArray() else now + id
    }

    fun regroup(some: List<Person>) {
        chosen = null
        hands.grouping = some
    }

    fun hide(some: List<Person>) {
        chosen = null
        hands.hiding = some
    }

    fun delete() {
        askDelete = false
        val gone = picked.map { it.person.id to it.person.entries }
        chosen = null
        hands.delete(gone)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout()) {
        when {
            chosen != null -> SelectionRow(pluralStringResource(R.plurals.selected, picked.size, picked.size), stringResource(R.string.close), { chosen = null }) {
                if (picked.isNotEmpty()) {
                    val allStarred = picked.all { it.person.starred }
                    IconAction(
                        if (allStarred) R.drawable.ic_star_filled else R.drawable.ic_star,
                        stringResource(if (allStarred) R.string.remove_favorite else R.string.add_favorite),
                        {
                            val ids = picked.map { it.person.id }
                            chosen = null
                            app.scope.launch { setStars(hands, ids, !allStarred) }
                        },
                    )
                    IconAction(R.drawable.ic_share, stringResource(R.string.share), {
                        hands.share(picked.map { it.person.id }, picked.singleOrNull()?.person?.name ?: app.getString(R.string.app_name))
                    })
                    IconAction(R.drawable.ic_delete, stringResource(R.string.delete), { if (picked.size > MANY) askDelete = true else delete() })
                }
                MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                    listOfNotNull(
                        Choice(R.string.select_all) { chosen = shown.map { it.person.id }.toLongArray() },
                        if (picked.isEmpty()) null else Choice(R.string.groups) { regroup(picked.map { it.person }) },
                        if (picked.isEmpty()) null else Choice(R.string.hide) { hide(picked.map { it.person }) },
                        if (picked.isEmpty()) null else Choice(R.string.export) { hands.export(picked.map { it.person.id }) },
                    )
                }
            }
            words != null -> SearchRow(words.orEmpty(), { words = it }, stringResource(R.string.search), stringResource(R.string.close_search)) { words = null }
            else -> TitleRow(stringResource(R.string.app_name)) {
                if (people.canRead) {
                    IconAction(R.drawable.ic_search, stringResource(R.string.search), { words = "" })
                    if (tab == Tab.GROUPS && !people.rows.isNullOrEmpty()) IconAction(R.drawable.ic_add, stringResource(R.string.new_group), { askGroup = true })
                    else IconAction(R.drawable.ic_add, stringResource(R.string.new_contact), { open(Page(Kinds.EDIT)) })
                }
                MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                    listOfNotNull(
                        if (shown.isEmpty() || tab == Tab.GROUPS) null else Choice(R.string.select) { chosen = LongArray(0) },
                        if (people.rows.isNullOrEmpty()) null else Choice(R.string.clean_up) { open(Page(Kinds.CLEAN)) },
                        if (!people.canRead || app.keeping.hiddenRows.isNullOrEmpty()) null else Choice(R.string.hidden_contacts) { open(Page(Kinds.HIDDEN)) },
                        if (!people.canRead || app.keeping.inBin.isNullOrEmpty()) null else Choice(R.string.bin) { open(Page(Kinds.BIN)) },
                        if (!people.canRead) null else Choice(R.string.import_file) { hands.import() },
                        if (people.rows.isNullOrEmpty()) null else Choice(R.string.export) { hands.export(null) },
                        Choice(R.string.settings) { open(Page(Kinds.SETTINGS)) },
                    )
                }
            }
        }
        app.files.work?.let { work ->
            JobRow(pluralStringResource(work.text, work.total, work.done, work.total), work.done, work.total, stringResource(R.string.cancel)) { app.files.cancel() }
        }
        if (app.settings.backupFailed) {
            Notice(stringResource(R.string.backup_failed), Action(stringResource(R.string.choose)) { hands.chooseBackupFolder() })
        }
        if (app.settings.backupMissing > 0) Notice(missingText(app.settings.backupMissing))
        if (!people.canRead) {
            Access(hands)
            return@Column
        }
        if (words == null && !people.rows.isNullOrEmpty()) {
            Tabs(Tab.entries.map { it to stringResource(it.title) }, tab) {
                tab = it
                chosen = null
            }
        }
        when {
            people.rows == null && people.failed -> FailedPage(stringResource(R.string.cant_read), Action(stringResource(R.string.again)) { people.refresh() })
            people.rows == null -> Later { Empty(stringResource(R.string.loading)) }
            // With no contacts at all there are no tabs, and the first step is a contact
            tab == Tab.GROUPS && words == null && !people.rows.isNullOrEmpty() -> GroupsList(hands, { askGroup = true }) { open(Page(Kinds.GROUP, lookup = it.title)) }
            shown.isNotEmpty() -> PeopleList(hands, shown, words, chosen?.toSet(), { line ->
                if (chosen != null) toggle(line.person.id) else open(Page(Kinds.ONE, line.person.id, line.person.lookup))
            }, { toggle(it.person.id) })
            words != null -> Empty(stringResource(R.string.nothing_found))
            favorites -> Empty(stringResource(R.string.no_favorites))
            else -> EmptyStart(
                stringResource(R.string.no_contacts),
                Action(stringResource(R.string.new_contact)) { open(Page(Kinds.EDIT)) },
                Action(stringResource(R.string.import_file)) { hands.import() },
            )
        }
    }
    if (askGroup) {
        GroupNameBox(hands, "", { askGroup = false }) { name -> hands.change({ addGroup(app, name) }) { open(Page(Kinds.GROUP, lookup = name)) } }
    }
    if (askDelete) {
        Question(
            pluralStringResource(R.plurals.delete_title, picked.size, picked.size), stringResource(R.string.delete_text),
            stringResource(R.string.delete), { askDelete = false }, ::delete, danger = true,
        )
    }
}

suspend fun setStars(hands: Hands, ids: List<Long>, on: Boolean) {
    val done = withContext(Dispatchers.IO) {
        try {
            ids.count { star(hands.app.contentResolver, it, on) } == ids.size
        } catch (_: RuntimeException) {
            // Access was taken away, or the contacts of this phone don't answer
            false
        }
    }
    hands.app.people.read()
    if (!done) hands.messages.show(hands.app.getString(R.string.not_saved))
}

// Nothing for the first moment: most phones are faster
@Composable
fun Later(content: @Composable () -> Unit) {
    var isTime by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(500)
        isTime = true
    }
    if (isTime) content()
}

@Composable
fun Access(hands: Hands) {
    val settings = hands.app.settings
    val activity = LocalActivity.current
    fun wantsReason() = activity?.shouldShowRequestPermissionRationale(READ_CONTACTS) == true
    var isBlocked by remember { mutableStateOf(settings.deniedAccess && !wantsReason()) }
    var askedAt by remember { mutableLongStateOf(0) }
    var hadReason by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(RequestMultiplePermissions()) { answers ->
        // Android was interrupted: that says nothing
        if (answers.isEmpty()) return@rememberLauncherForActivityResult
        val isDenied = answers.values.any { !it }
        // Faster than anybody can answer: Android didn't ask, for example because access was taken away in its settings
        val notAsked = isDenied && SystemClock.elapsedRealtime() - askedAt < 300
        // After the first "Don't allow" Android wants a reason shown, after the second one it doesn't ask any more.
        // If the question was only closed, nothing changes, and it can be asked again.
        val deniedBefore = settings.deniedAccess || hadReason || notAsked
        isBlocked = isDenied && !wantsReason() && deniedBefore
        settings.deniedAccess = isDenied && (deniedBefore || wantsReason())
        hands.app.people.refresh()
    }
    FailedPage(
        stringResource(if (isBlocked) R.string.access_blocked else R.string.access_needed),
        if (isBlocked) {
            Action(stringResource(R.string.open_settings)) {
                hands.start(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, "package:${hands.app.packageName}".toUri()))
            }
        } else {
            Action(stringResource(R.string.allow)) {
                askedAt = SystemClock.elapsedRealtime()
                hadReason = wantsReason()
                ask.launch(arrayOf(READ_CONTACTS, WRITE_CONTACTS))
            }
        },
    )
}

// onLongClick: null if nothing can be selected. version: goes up when a photo may be another one. note: what is under the name, null = as in the settings.
@Composable
fun PeopleList(
    hands: Hands, lines: List<PersonLine>, words: String?, chosen: Set<Long>?, onClick: (PersonLine) -> Unit, onLongClick: ((PersonLine) -> Unit)?,
    version: Int = hands.app.people.changes, note: ((Person) -> String?)? = null,
) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val settings = hands.app.settings
    // Found ones need no headings
    val groups = remember(lines, words == null) { if (words != null) listOf("" to lines) else lines.groupBy { it.letter }.toList() }
    // Where each letter begins
    val starts = remember(groups) { groups.runningFold(0) { at, group -> at + group.second.size + 1 } }
    val found = words?.let { fold(it).trim() }.orEmpty()
    // A new search begins at the top
    var lastWords by rememberSaveable { mutableStateOf(words) }
    LaunchedEffect(words) {
        if (words != lastWords) state.scrollToItem(0)
        lastWords = words
    }
    val withLetters = words == null && lines.size > LONG_LIST && groups.size > 1
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Row(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), state, PaddingValues(bottom = bottom + 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            for ((letter, group) in groups) {
                if (letter.isNotEmpty()) {
                    item("letter $letter", "letter") {
                        Caps(
                            letter, Modifier.page().padding(horizontal = SidePadding).padding(top = 24.dp, bottom = 4.dp).semantics { heading() },
                            MaterialTheme.typography.labelSmall, MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(group, { it.person.id }, { "person" }) { line ->
                    PersonRow(
                        line, if (settings.showLastFirst) line.person.nameLast else line.person.name, found,
                        settings.showNumbers, version, note, chosen?.contains(line.person.id), { onClick(line) }, onLongClick?.let { { it(line) } },
                    )
                }
            }
        }
        if (withLetters) {
            Letters(groups.map { it.first }, Modifier.navigationBarsPadding()) { scope.launch { state.scrollToItem(starts[it]) } }
        }
    }
}

@Composable
private fun PersonRow(
    line: PersonLine, name: String, found: String, withNumber: Boolean, version: Int, about: ((Person) -> String?)?, isChosen: Boolean?, onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val person = line.person
    Column(
        Modifier
            .page()
            .combinedClickable(onLongClickLabel = if (onLongClick == null) null else stringResource(R.string.select), onLongClick = onLongClick, onClick = onClick)
            .semantics { if (isChosen != null) selected = isChosen },
    ) {
        HorizontalDivider(Modifier.padding(horizontal = SidePadding), color = colors.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = SidePadding, vertical = 8.dp),
            Arrangement.spacedBy(16.dp),
            Alignment.CenterVertically,
        ) {
            if (isChosen != null) Square(isChosen)
            Thumb(person.name, person.photo, version, 44.dp)
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(
                    marked(name.ifBlank { stringResource(R.string.no_name) }, found), color = colors.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                )
                // While searching: why it was found, if the name doesn't tell
                val why = if (found.isEmpty() || found in fold(name)) null else reason(line, found)
                val note = why ?: if (about != null) about(person) else person.numbers.firstOrNull()?.takeIf { withNumber && it != name }
                if (note != null) {
                    Text(marked(note, found), color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun reason(line: PersonLine, found: String): String? {
    val digits = found.filter { it.isDigit() }.trimStart('0')
    return line.person.other.find { found in fold(it) }
        ?: if (digits.isEmpty()) null else line.person.numbers.filterIndexed { i, _ -> digits in line.digits[i] }.firstOrNull()
}

// What was found is bright, the words around it are quiet. Without a match the text stays as it is: a contact that was
// found by its number must not look switched off. Also if folding changed the length: the places would be wrong.
@Composable
private fun marked(text: String, found: String): AnnotatedString {
    val bright = MaterialTheme.colorScheme.onSurface
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    return remember(text, found, bright, quiet) {
        val folded = fold(text)
        val at = if (found.isEmpty() || folded.length != text.length) -1 else folded.indexOf(found)
        buildAnnotatedString {
            append(text)
            if (at >= 0) {
                addStyle(SpanStyle(color = quiet), 0, text.length)
                addStyle(SpanStyle(color = bright, fontWeight = FontWeight.Medium), at, at + found.length)
            }
        }
    }
}

// A finger on it goes to that letter. Screen readers use the headings instead.
@Composable
private fun Letters(letters: List<String>, modifier: Modifier = Modifier, onLetter: (Int) -> Unit) {
    val go by rememberUpdatedState(onLetter)
    BoxWithConstraints(
        modifier.width(32.dp).fillMaxHeight().padding(vertical = 8.dp).clearAndSetSemantics {}.pointerInput(letters.size) {
            awaitEachGesture {
                var last = -1
                fun to(y: Float) {
                    val at = (y / size.height * letters.size).toInt().coerceIn(0, letters.lastIndex)
                    if (at != last) go(at)
                    last = at
                }
                val down = awaitFirstDown()
                down.consume()
                to(down.position.y)
                while (true) {
                    val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                    if (!change.pressed) break
                    change.consume()
                    to(change.position.y)
                }
            }
        },
    ) {
        // With little room only every second or third one is written
        val step = ceil(16f * letters.size / maxHeight.value.coerceAtLeast(1f)).toInt().coerceAtLeast(1)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            letters.forEachIndexed { i, letter ->
                Box(Modifier.weight(1f), Alignment.Center) {
                    if (i % step == 0) {
                        // In dp, not sp: it can't grow with the text, there is no room
                        val size = with(androidx.compose.ui.platform.LocalDensity.current) { 10.dp.toSp() }
                        Text(letter, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(fontSize = size, lineHeight = size, letterSpacing = 0.sp))
                    }
                }
            }
        }
    }
}
