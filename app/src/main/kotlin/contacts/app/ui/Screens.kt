// Which page is open, and what all pages share: messages, files, questions
package contacts.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import contacts.app.ContactsApp
import contacts.app.R
import contacts.app.data.BackupResult
import contacts.app.data.ContactGroup
import contacts.app.data.HIDDEN
import contacts.app.data.Person
import contacts.app.data.Request
import contacts.app.data.Sharing
import contacts.app.data.addToGroup
import contacts.app.data.eachSafely
import contacts.app.data.putBack
import contacts.app.data.removeGroup
import contacts.app.data.renameGroup
import contacts.app.data.takeOut
import contacts.app.data.undoRemove
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val VCARD = "text/x-vcard"

// FIND and CHOOSE are only for other apps
enum class Kinds { LIST, ONE, EDIT, SETTINGS, CLEAN, CODE, GROUP, MEMBERS, HIDDEN, BIN, KEPT, FIND, CHOOSE }

// id 0 on the page EDIT: a new contact. lookup: Android's key, HIDDEN or BIN for a contact that only this app has, or the name of a group.
data class Page(val kind: Kinds, val id: Long = 0, val lookup: String = "") {
    val key get() = "$kind $id $lookup"
}

private val PagesSaver = listSaver<List<Page>, String>(
    { pages -> pages.flatMap { listOf(it.kind.name, it.id.toString(), it.lookup) } },
    { texts -> texts.chunked(3).map { (kind, id, lookup) -> Page(Kinds.valueOf(kind), id.toLong(), lookup) } },
)

// What the pages can ask for
class Hands(
    val app: ContactsApp,
    val messages: Messages,
    private val context: Context,
    private val scope: CoroutineScope,
    val import: () -> Unit,
    // null = all contacts
    private val toFile: (List<Long>?) -> Unit,
    private val toFolder: () -> Unit,
) {
    // At once if the hidden contacts are not locked, otherwise after Android asked who it is
    fun unlocked(then: () -> Unit = {}) {
        if (app.lock.isLocked) app.lock.ask(context, { messages.show(context.getString(R.string.cant_unlock)) }, then) else then()
    }

    // Hidden contacts can be read in these files, so without this the lock would have a second door
    private fun forFiles(then: () -> Unit) {
        val mayHaveHidden = app.settings.hiddenInFiles && app.keeping.hiddenRows?.isEmpty() != true
        if (mayHaveHidden) unlocked(then) else then()
    }

    fun export(ids: List<Long>?) = if (ids == null) forFiles { toFile(null) } else toFile(ids)

    fun chooseBackupFolder() = forFiles(toFolder)

    // number: the phone app opens with it. null: the page of the contact opens.
    fun toHome(person: Person, number: String?) {
        app.scope.launch { if (!app.home.pin(person, number)) messages.show(app.getString(R.string.no_icon)) }
    }

    // otherwise: what is told if no app can open it
    fun start(intent: Intent, otherwise: String? = null) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            messages.show(otherwise ?: context.getString(R.string.no_app))
        } catch (_: SecurityException) {
            messages.show(context.getString(R.string.no_app))
        }
    }

    // Boxes that are open, over whatever page is shown
    var sharing by mutableStateOf<Sharing?>(null)
    var hiding by mutableStateOf<List<Person>>(emptyList())
    var grouping by mutableStateOf<List<Person>>(emptyList())

    // Off the main thread, and done also if the page is left now. Then the lists are read again.
    fun <T : Any> change(what: () -> T, done: (T) -> Unit) {
        app.scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    what()
                } catch (e: Exception) {
                    // Access was taken away, or the contacts of this phone don't answer
                    Log.w("Contacts", "Not changed", e)
                    null
                }
            }
            app.people.read()
            if (result == null) messages.show(app.getString(R.string.not_saved)) else done(result)
        }
    }

    private fun tellUndone(all: Boolean) {
        if (!all) messages.show(app.getString(R.string.not_saved))
    }

    private fun count(text: Int, number: Int) = app.resources.getQuantityString(text, number, number)

    fun addToGroup(title: String, people: List<Person>): Unit = change({ addToGroup(app, title, people.map { it.entries }) }) {
        messages.show(if (it.refused > 0) count(R.plurals.group_refused, it.refused) else app.getString(R.string.group_added, title))
    }

    fun takeOut(group: ContactGroup, people: List<Person>): Unit = change({ takeOut(app, group, people.flatMap { it.entries }) }) { gone ->
        if (gone.isEmpty()) messages.show(app.getString(R.string.not_saved))
        else messages.show(app.getString(R.string.group_taken_out, group.title), undo = { change({ putBack(app, group.title, gone).size == gone.size }, ::tellUndone) })
    }

    fun setGroups(people: List<Person>, changes: List<Pair<ContactGroup, Boolean>>): Unit = change({
        changes.maxOfOrNull { (group, on) ->
            if (on) {
                addToGroup(app, group.title, people.map { it.entries }).refused
            } else {
                takeOut(app, group, people.flatMap { it.entries })
                0
            }
        } ?: 0
    }) { if (it > 0) messages.show(count(R.plurals.group_refused, it)) }

    fun renameGroup(group: ContactGroup, title: String): Unit = change({ renameGroup(app, group, title) }) {}

    fun removeGroup(group: ContactGroup): Unit = change({ removeGroup(app, group) }) { gone ->
        messages.show(app.getString(R.string.group_deleted, group.title), undo = { change({ undoRemove(app, gone) }, ::tellUndone) })
    }

    // With contacts that only this app has. text: what is told if all of them worked, 0 = nothing.
    private fun <T> each(all: List<T>, text: Int, change: (T) -> Boolean) {
        app.scope.launch {
            val failed = all.eachSafely(change)
            app.keeping.read()
            app.people.read()
            if (failed > 0) messages.show(count(R.plurals.kept_failed, failed)) else if (text != 0) messages.show(count(text, all.size))
        }
    }

    fun hide(people: List<Person>) = each(people, R.plurals.hidden_now) { app.keeping.hide(it.entries) }

    // One that isn't there any more was pressed twice, and is where it should be
    fun showAgain(ids: List<Long>) = each(ids, R.plurals.shown_again) {
        app.keeping.show(it)
        true
    }

    fun restore(ids: List<Long>) = each(ids, R.plurals.restored) {
        app.keeping.restore(it)
        true
    }

    fun deleteForGood(ids: List<Long>) = each(ids, R.plurals.deleted) {
        app.keeping.bin.remove(it)
        true
    }

    // The bin is the "Undo" here
    fun deleteHidden(ids: List<Long>) {
        app.scope.launch {
            val inBin = ArrayList<Long>()
            val failed = ids.eachSafely { id ->
                app.keeping.throwAwayHidden(id)?.let { inBin.add(it) }
                true
            }
            app.keeping.read()
            if (failed > 0) messages.show(count(R.plurals.kept_failed, failed))
            else messages.show(count(R.plurals.deleted, ids.size), undo = { each(inBin, 0) { app.keeping.restore(it) } })
        }
    }

    // contacts: number and entries
    fun delete(contacts: List<Pair<Long, List<Long>>>) {
        val batch = app.deleting.begin(contacts)
        val text = context.resources.getQuantityString(R.plurals.deleted, contacts.size, contacts.size)
        messages.show(
            text,
            undo = { if (!app.deleting.undo(batch)) messages.show(context.getString(R.string.too_late)) },
            gone = { app.deleting.finish(batch) },
        )
    }

    // name: of the file
    fun share(ids: List<Long>, name: String) {
        scope.launch {
            val what = app.files.sharing(ids, name)
            if (what == null) messages.show(context.getString(R.string.cant_share)) else share(what)
        }
    }

    // Asks what of it, if there is something to choose
    fun share(what: Sharing) {
        val parts = partsToShare(context, what)
        if (parts.size > 1) sharing = what else send(what, parts)
    }

    fun send(what: Sharing, parts: List<Part>) {
        scope.launch {
            val file = app.files.toShare(what, parts.any { it.isIn == null }) { field -> parts.any { it.isIn?.invoke(field) == true } }
            if (file == null) {
                messages.show(context.getString(R.string.cant_share))
                return@launch
            }
            val send = Intent(Intent.ACTION_SEND).setType(VCARD).putExtra(Intent.EXTRA_STREAM, file).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // The chooser passes the permission on only for what is in here
            send.clipData = android.content.ClipData.newRawUri(null, file)
            start(Intent.createChooser(send, null))
        }
    }
}

// Goes on when the page is left
fun backUp(app: ContactsApp, always: Boolean) {
    app.scope.launch {
        val text = when (app.backup.run(always)) {
            BackupResult.DONE -> app.getString(R.string.backup_done)
            BackupResult.EMPTY -> app.getString(R.string.backup_empty)
            BackupResult.PARTLY -> app.settings.backupMissing.toInt().let { app.resources.getQuantityString(R.plurals.backup_missing, it, it) }
            BackupResult.FAILED -> app.getString(R.string.backup_failed)
        }
        app.files.news.trySend(text)
    }
}

@Composable
fun missingText(count: Long) = pluralStringResource(R.plurals.backup_missing, count.toInt(), count.toInt())

private fun firstPage(request: Request?) = Page(
    when (request) {
        null -> Kinds.LIST
        is Request.Choose, is Request.AddTo -> Kinds.CHOOSE
        is Request.Add -> Kinds.EDIT
        is Request.Show, is Request.Edit, is Request.ShowOrAdd -> Kinds.FIND
    },
)

// file: a .vcf that another app opened. visit: another app wants something else, null = the app was opened by itself.
@Composable
fun Screens(app: ContactsApp, file: Uri?, onFileTaken: () -> Unit, visit: Visit? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = rememberMessages()
    var pages by rememberSaveable(stateSaver = PagesSaver) { mutableStateOf(listOf(firstPage(visit?.request))) }
    // Survives when Android stops the app while the user chooses a place for the file
    var toExport by rememberSaveable { mutableStateOf<LongArray?>(null) }

    val importer = rememberLauncherForActivityResult(OpenDocument()) { if (it != null) app.files.look(it) }
    val exporter = rememberLauncherForActivityResult(CreateDocument(VCARD)) { if (it != null) app.files.export(it, toExport?.toList()) }
    val folders = rememberLauncherForActivityResult(OpenDocumentTree()) { folder ->
        if (folder != null) {
            app.backup.turnOn(folder)
            backUp(app, always = false)
        }
    }
    val life = LocalLifecycleOwner.current
    val hands = remember(messages) {
        fun <T> ActivityResultLauncher<T>.open(what: T) = try {
            launch(what)
        } catch (_: ActivityNotFoundException) {
            messages.show(app.getString(R.string.no_app))
        }
        Hands(
            app, messages, context, scope,
            // Many file managers don't know what a .vcf is
            import = { importer.open(arrayOf("*/*")) },
            toFile = {
                // Before a place is chosen, because that makes an empty file
                if (app.files.isBusy) {
                    app.files.tellBusy()
                } else {
                    toExport = it?.toLongArray()
                    exporter.open("contacts-${LocalDate.now()}.vcf")
                }
            },
            toFolder = { folders.open(null) },
        )
    }

    // Only while somebody can see it
    LaunchedEffect(messages, life) {
        life.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val text = app.files.news.receive()
                try {
                    messages.undoOver()
                } catch (e: CancellationException) {
                    app.files.news.trySend(text)
                    throw e
                }
                messages.show(text)
            }
        }
    }
    LaunchedEffect(file, app.people.canRead) {
        if (file != null && app.people.canRead) {
            app.files.look(file)
            onFileTaken()
        }
    }
    // "Undo" ends when the app is left: it could be stopped at any time after that
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        messages.clear()
        app.deleting.finishAll()
    }

    fun close() {
        if (pages.size > 1) pages = pages.dropLast(1) else visit?.leave()
    }

    // The contact is shown. Its number and key may be others than before.
    fun saved(id: Long, lookup: String) {
        if (visit != null && (visit.request is Request.Add || visit.request is Request.AddTo || visit.request is Request.Edit)) {
            visit.answer(answerFor(id, lookup), false)
            return
        }
        val rest = pages.dropLast(1).filter { it.kind != Kinds.ONE && it.kind != Kinds.KEPT }
        pages = (if (id == 0L) rest else rest + Page(if (lookup == HIDDEN) Kinds.KEPT else Kinds.ONE, id, lookup)).ifEmpty { listOf(Page(Kinds.LIST)) }
    }

    val holder = rememberSaveableStateHolder()
    // Forgets what was typed and where a page was when it is closed
    var before by remember { mutableStateOf(pages) }
    LaunchedEffect(pages) {
        for (gone in before - pages.toSet()) holder.removeState(gone.key)
        before = pages
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val page = pages.last()
        // Not over the page of another app: what it asked for comes first. The app itself asks when it is opened.
        val toImport = app.files.found.takeIf { visit == null }
        val isHidden = page.kind == Kinds.HIDDEN || page.lookup == HIDDEN
        val isLocked = isHidden && app.lock.isLocked
        if (visit != null && !app.people.canRead) {
            ToolScreen(stringResource(R.string.app_name), visit.leave) { Access(hands) }
        } else if (toImport != null) {
            ImportPage(toImport, { app.files.found = null }) { app.files.import(toImport) }
        } else if (isLocked) {
            // What was typed on the page is kept until it is open again
            LockedPage(hands, isTyping = page.kind == Kinds.EDIT) {
                // A box that was open over it must not come up again over a page that isn't locked
                hands.sharing = null
                close()
            }
        } else holder.SaveableStateProvider(page.key) {
            if (isHidden) NotInRecents(hands)
            when (page.kind) {
                Kinds.LIST -> ListPage(hands) { pages = pages + it }
                Kinds.ONE -> OnePage(
                    hands, page, { pages = pages + it },
                    // If another app opened it, the list takes its place: "Undo" would be gone with the app
                    onDeleted = { pages = pages.dropLast(1).ifEmpty { listOf(Page(Kinds.LIST)) } }, ::close,
                )
                Kinds.EDIT -> {
                    val request = visit?.request
                    // Somebody has the number already: the rest was meant for a new contact, not for this one
                    val given = request?.fields.orEmpty().takeUnless { request is Request.ShowOrAdd && page.id != 0L }.orEmpty()
                    EditPage(hands, page, given, ::close, ::saved)
                }
                Kinds.SETTINGS -> SettingsPage(hands, ::close)
                Kinds.CLEAN -> CleanPage(hands, { pages = pages + it }, ::close)
                Kinds.CODE -> CodePage(app, page, ::close)
                Kinds.GROUP -> GroupPage(hands, page, { pages = pages + it }, ::close)
                Kinds.MEMBERS -> MembersPage(hands, page, ::close)
                Kinds.HIDDEN -> HiddenPage(hands, { pages = pages + it }, ::close)
                Kinds.BIN -> BinPage(hands, { pages = pages + it }, ::close)
                Kinds.KEPT -> KeptPage(hands, page, { pages = pages + it }, ::close)
                Kinds.FIND -> {
                    val request = visit?.request
                    if (request != null) {
                        FindPage(request, ::close, if (request is Request.ShowOrAdd) ({ pages = listOf(Page(Kinds.EDIT)) }) else null) { id, lookup ->
                            pages = listOf(Page(if (request is Request.Edit) Kinds.EDIT else Kinds.ONE, id, lookup))
                        }
                    }
                }
                Kinds.CHOOSE -> if (visit != null) {
                    val isAdding = visit.request is Request.AddTo
                    ChoosePage(hands, visit, if (isAdding) ({ pages = pages + Page(Kinds.EDIT) }) else null) {
                        if (isAdding) pages = pages + Page(Kinds.EDIT, it.id, it.lookup) else visit.answer(answerFor(it.id, it.lookup), true)
                    }
                }
            }
        }
        if (!isLocked) hands.sharing?.let { ShareBox(hands, it) { hands.sharing = null } }
        if (hands.grouping.isNotEmpty()) GroupsBox(hands, hands.grouping) { hands.grouping = emptyList() }
        if (hands.hiding.isNotEmpty()) HideQuestion(hands)
        MessageBar(messages, Modifier.align(Alignment.BottomCenter))
    }
}

// It can be taken back, but people must know what it does to their other apps
@Composable
private fun HideQuestion(hands: Hands) {
    val people = hands.hiding
    Question(
        pluralStringResource(R.plurals.hide_title, people.size, people.size), stringResource(if (hands.app.settings.hiddenInFiles) R.string.hide_text else R.string.hide_text_no_backup),
        stringResource(R.string.hide), { hands.hiding = emptyList() },
        {
            hands.hiding = emptyList()
            hands.hide(people)
        },
    )
}
