// Which page is open, and what all pages share: messages, files, questions
package contacts.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import contacts.app.data.Found
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

const val VCARD = "text/x-vcard"

enum class Kinds { LIST, ONE, EDIT, SETTINGS }

// id 0 on the page EDIT: a new contact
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
    val export: (List<Long>?) -> Unit,
    val chooseBackupFolder: () -> Unit,
) {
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
            val file = app.files.toShare(ids, name)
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

// file: a .vcf that another app opened
@Composable
fun Screens(app: ContactsApp, file: Uri?, onFileTaken: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val messages = rememberMessages()
    var pages by rememberSaveable(stateSaver = PagesSaver) { mutableStateOf(listOf(Page(Kinds.LIST))) }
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
            export = {
                // Before a place is chosen, because that makes an empty file
                if (app.files.isBusy) {
                    app.files.tellBusy()
                } else {
                    toExport = it?.toLongArray()
                    exporter.open("contacts-${LocalDate.now()}.vcf")
                }
            },
            chooseBackupFolder = { folders.open(null) },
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
        if (pages.size > 1) pages = pages.dropLast(1)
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
        holder.SaveableStateProvider(page.key) {
            when (page.kind) {
                Kinds.LIST -> ListPage(hands) { pages = pages + it }
                Kinds.ONE -> OnePage(hands, page, { pages = pages + it }, ::close)
                Kinds.EDIT -> EditPage(hands, page, ::close) { id, lookup ->
                    // The contact is shown. Its number and key may be others than before.
                    val rest = pages.dropLast(1).filter { it.kind != Kinds.ONE }
                    pages = if (id == 0L) rest else rest + Page(Kinds.ONE, id, lookup)
                }
                Kinds.SETTINGS -> SettingsPage(hands, ::close)
            }
        }
        app.files.found?.let { ImportQuestion(it, { app.files.found = null }) { app.files.import(it) } }
        MessageBar(messages, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ImportQuestion(found: Found, onCancel: () -> Unit, onImport: () -> Unit) {
    val text = listOfNotNull(
        stringResource(R.string.import_place, found.place),
        if (found.known > 0) pluralStringResource(R.plurals.import_known, found.known, found.known) else null,
        if (found.leftOut > 0) pluralStringResource(R.plurals.import_left_out, found.leftOut, found.leftOut) else null,
        if (found.broken > 0) pluralStringResource(R.plurals.import_broken, found.broken, found.broken) else null,
    ).joinToString("\n\n")
    Question(pluralStringResource(R.plurals.import_title, found.new, found.new), text, stringResource(R.string.import_file), onCancel, onImport)
}
