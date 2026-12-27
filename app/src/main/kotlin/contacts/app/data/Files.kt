// Import, export and sharing. The work goes on when the page is left.
package contacts.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.PluralsRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import contacts.app.R
import ezvcard.io.text.VCardReader
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// A long job. text: "Importing %1$d of %2$d"
class Work(@param:PluralsRes val text: Int, val total: Int) {
    var done by mutableIntStateOf(0)
}

// The contacts of the phone could not be read
private class NoContactsException(cause: Exception) : IOException(cause)

// failed: how many contacts could not be written. hidden: how many of those that are done are hidden ones.
class Written(val done: Int, val failed: Int, val hidden: Int = 0)

// One of a file that isn't here yet. at: its place in the file. about: numbers and e-mails, or what is new if somebody
// here has the same name. leftOut: how many details have no place in this app.
class NewContact(val at: Int, val name: String, val about: String, val leftOut: Int = 0)

// What is in a file, before anything is saved. known: how many are here already. broken: how many can't be read.
class Found(val uri: Uri, val known: Int, val broken: Int, val place: String, val contacts: List<NewContact>) {
    // Their places in the file. All of them, until the user takes some away.
    var chosen by mutableStateOf(contacts.mapTo(HashSet<Int>()) { it.at }.toSet())
}

// What is shared: contacts of which the user chooses the parts. photoOf: null if there is none.
class Sharing(val name: String, val cards: List<Card>, val photoOf: (Card) -> ByteArray?)

class Files(
    private val context: Context, private val scope: CoroutineScope, private val people: People, private val keeping: Keeping, private val settings: Settings,
) {
    var work by mutableStateOf<Work?>(null)
        private set

    // A file that waits for a yes
    var found by mutableStateOf<Found?>(null)

    // What the user should know, shown as messages
    val news = Channel<String>(Channel.UNLIMITED)
    private var job: Job? = null

    private fun text(id: Int) = context.getString(id)
    private fun count(id: Int, number: Int, vararg more: Any) = context.resources.getQuantityString(id, number, number, *more)

    // After Cancel the old job still tidies up for a moment
    val isBusy get() = job?.isCompleted == false

    fun tellBusy() {
        news.trySend(text(R.string.busy))
    }

    fun cancel() {
        job?.cancel()
    }

    // One at a time. false: another one is still going on.
    private fun start(failed: Int, block: suspend () -> Unit): Boolean {
        if (isBusy) {
            tellBusy()
            return false
        }
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Files come from other apps and contacts from Android: both can fail in any way
                Log.w("Contacts", "File", e)
                // Not the fault of the file
                news.trySend(text(if (e is NoContactsException) R.string.cant_read else failed))
            } finally {
                work = null
            }
        }
        return true
    }

    private fun contacts(ids: Collection<Long>?) = try {
        readCards(context, ids)
    } catch (e: Exception) {
        throw NoContactsException(e)
    }

    // null: this one can't be read, the next one may be fine
    private suspend fun eachIn(uri: Uri, each: suspend (Incoming?) -> Unit) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No file")
        VCardReader(input.buffered()).use { reader ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val card = reader.readNext() ?: break
                each(
                    try {
                        fromVCard(card)
                    } catch (e: RuntimeException) {
                        Log.w("Contacts", "Can't read one", e)
                        null
                    },
                )
            }
        }
    }

    // First only a look: how many there are and how many of them are here already
    fun look(uri: Uri) = start(R.string.cant_read_file) {
        found = null
        val result = withContext(Dispatchers.IO) {
            // Hidden ones count too: an old file must not bring them back for all apps
            val here = Known(context, contacts(null) + keeping.hidden.all().map { it.card })
            val new = ArrayList<NewContact>()
            var known = 0
            var broken = 0
            var at = -1
            eachIn(uri) {
                at++
                if (it == null) broken++
                if (it == null || it.fields.isEmpty()) return@eachIn
                if (here.has(it)) {
                    known++
                } else {
                    new += NewContact(at, shownName(it.fields), about(it, here), it.leftOut)
                    here.add(it.fields, it.photo != null)
                }
            }
            Found(uri, known, broken, placeName(context, newPlace(context).account), new.sortedBy { fold(it.name) })
        }
        when {
            result.contacts.isNotEmpty() -> found = result
            result.known == 0 && result.broken > 0 -> news.trySend(text(R.string.cant_read_file))
            result.known == 0 -> news.trySend(text(R.string.no_contacts_in_file))
            result.broken > 0 -> news.trySend(count(R.plurals.all_known_but, result.broken))
            else -> news.trySend(text(R.string.all_known))
        }
    }

    private fun about(contact: Incoming, here: Known): String {
        fun words(field: Field) = if (field.kind == Kind.DATE) Day.parse(field.value)?.inWords() ?: field.value else field.values.filter { it.isNotBlank() }.joinToString(" ")
        val missing = here.missing(contact)
        val fields = missing?.fields ?: contact.fields.filter { it.kind == Kind.PHONE || it.kind == Kind.EMAIL }
        val all = fields.map(::words) + if (missing?.photo == true) listOf(text(R.string.photo)) else emptyList()
        val some = oneLine(all.joinToString(", ")).take(200)
        val about = if (missing == null) some else context.getString(R.string.import_differs, some)
        return if (contact.isHidden) listOf(text(R.string.hidden), about).filter { it.isNotEmpty() }.joinToString(" · ") else about
    }

    // Only those that are chosen
    fun import(file: Found) {
        val chosen = file.chosen
        found = null
        start(R.string.import_failed) {
            val now = Work(R.plurals.importing, chosen.size)
            work = now
            var saved = 0
            var failed = 0
            try {
                withContext(Dispatchers.IO) {
                    val place = newPlace(context)
                    val groups by lazy(LazyThreadSafetyMode.NONE) { GroupFinder(context, place.account) }
                    var at = -1
                    eachIn(file.uri) { contact ->
                        at++
                        if (at !in chosen) return@eachIn
                        try {
                            when {
                                // The file isn't the same any more
                                contact == null -> throw IOException("Can't read it now")
                                contact.isHidden -> keeping.add(contact)
                                else -> addContact(context, place, contact.fields, contact.photo?.let(::fittingPhoto), contact.starred, contact.groups.mapNotNull { groups.findOrNull(it) })
                            }
                            saved++
                        } catch (e: Exception) {
                            // One that Android refuses doesn't stop the others
                            Log.w("Contacts", "Not imported", e)
                            failed++
                        }
                        now.done = saved + failed
                    }
                }
            } finally {
                // Also after Cancel or an error in the middle of the file: what is saved stays
                val all = chosen.size
                news.trySend(
                    when {
                        saved == all -> count(R.plurals.imported, saved)
                        failed > 0 -> count(R.plurals.imported_not_all, saved, failed)
                        else -> count(R.plurals.imported_part, all, saved)
                    },
                )
                people.refresh()
                // Also after Cancel, so not in here
                scope.launch { keeping.read() }
            }
        }
    }

    // Hidden ones are in files with all contacts only, and only if the user wants that
    private fun hiddenOnes() = if (settings.hiddenInFiles) keeping.hidden.all() else emptyList()

    // Writes all contacts, or those with these numbers
    suspend fun write(out: OutputStream, ids: Collection<Long>?, now: Work? = null): Written {
        val cards = contacts(ids)
        var failed = 0
        for (card in cards) {
            currentCoroutineContext().ensureActive()
            val bytes = try {
                cardBytes(toVCard(context, card, if (card.hasPhoto) readPhoto(context.contentResolver, card.id) else null))
            } catch (e: RuntimeException) {
                Log.w("Contacts", "Can't write one", e)
                null
            }
            // A full disk is an error for the whole file, so not in there
            if (bytes == null) failed++ else out.write(bytes)
            if (now != null) now.done++
        }
        val done = cards.size - failed
        var hidden = 0
        if (ids == null) for (kept in hiddenOnes()) {
            currentCoroutineContext().ensureActive()
            val bytes = try {
                // Marked, so this app hides them again when the file is imported
                cardBytes(toVCard(context, kept.card, kept.photo?.readBytes()).apply { addExtendedProperty(HIDDEN_MARK, "1") })
            } catch (e: Exception) {
                Log.w("Contacts", "Can't write a hidden one", e)
                failed++
                continue
            }
            out.write(bytes)
            hidden++
            if (now != null) now.done++
        }
        return Written(done + hidden, failed, hidden)
    }

    fun export(uri: Uri, ids: Collection<Long>?) {
        val began = start(R.string.export_failed) {
            val now = Work(R.plurals.exporting, ids?.size ?: ((people.rows?.size ?: 0) + if (settings.hiddenInFiles) keeping.hiddenRows?.size ?: 0 else 0))
            work = now
            var complete = false
            try {
                val written = withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No file")
                    out.buffered().use { write(it, ids, now) }
                }
                if (written.done == 0 && written.failed > 0) throw IOException("No contact could be written")
                complete = true
                news.trySend(
                    if (written.failed == 0) count(R.plurals.exported, written.done)
                    else count(R.plurals.exported_not_all, written.done, written.failed),
                )
            } finally {
                if (!complete) removeHalf(uri)
            }
        }
        // Android made an empty file already when its place was chosen
        if (!began) scope.launch(Dispatchers.IO) { if (isEmpty(uri)) removeHalf(uri) }
    }

    // Only if the storage app says so: the user may have chosen an older file, and that one must stay
    private fun isEmpty(uri: Uri): Boolean {
        try {
            context.contentResolver.rows(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE)) { return !it.isNull(0) && it.getLong(0) == 0L }
        } catch (e: Exception) {
            Log.w("Contacts", "Size not known", e)
        }
        return false
    }

    // Half a file looks like a whole one
    private fun removeHalf(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            Log.w("Contacts", "Half a file is left", e)
        }
    }

    // What there is to share. null: it can't be read.
    suspend fun sharing(ids: Collection<Long>, name: String): Sharing? = withContext(Dispatchers.IO) {
        try {
            Sharing(name, contacts(ids)) { if (it.hasPhoto) readPhoto(context.contentResolver, it.id) else null }.takeIf { it.cards.isNotEmpty() }
        } catch (e: IOException) {
            Log.w("Contacts", "Nothing to share", e)
            null
        }
    }

    // A file that other apps can read, null if it failed. The groups and the star say something about the user, not
    // about the contact, so they are never in it.
    suspend fun toShare(what: Sharing, withPhoto: Boolean, keep: (Field) -> Boolean): Uri? = withContext(Dispatchers.IO) {
        try {
            val folder = File(File(context.cacheDir, "share"), System.currentTimeMillis().toString()).apply { mkdirs() }
            val safe = what.name.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().take(60).ifEmpty { "contacts" }
            val file = File(folder, "$safe.vcf")
            file.outputStream().buffered().use { out ->
                for (card in what.cards) {
                    ensureActive()
                    out.write(cardBytes(toVCard(context, card.only(keep), if (withPhoto) what.photoOf(card) else null)))
                }
            }
            FileProvider.getUriForFile(context, context.packageName + ".files", file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Contacts", "Can't share", e)
            null
        }
    }

    // The app that got a file may still be reading it, so only what is older than a day. What was left behind when
    // Android stopped the app goes after a week: a new contact may still be open with its photo.
    fun tidy() {
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60 * 1000L
        File(context.cacheDir, "share").listFiles()?.filter { now - it.lastModified() > day }?.forEach { it.deleteRecursively() }
        context.cacheDir.listFiles()
            ?.filter { it.isFile && (it.name.startsWith("draft") || it.name.startsWith("backup")) && now - it.lastModified() > 7 * day }
            ?.forEach { it.delete() }
    }
}
