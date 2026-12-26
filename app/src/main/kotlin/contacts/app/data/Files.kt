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
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// A long job. text: "Importing %1$d of %2$d"
class Work(@param:PluralsRes val text: Int, val total: Int) {
    var done by mutableIntStateOf(0)
}

// What is in a file, before anything is saved
class Found(val uri: Uri, val total: Int, val known: Int, val leftOut: Int, val place: String) {
    val new get() = total - known
}

class Files(private val context: Context, private val scope: CoroutineScope, private val people: People) {
    var work by mutableStateOf<Work?>(null)
        private set

    // A file that waits for a yes
    var found by mutableStateOf<Found?>(null)

    // What the user should know, shown as messages
    val news = Channel<String>(Channel.UNLIMITED)
    private var job: Job? = null

    private fun text(id: Int) = context.getString(id)
    private fun count(id: Int, number: Int, vararg more: Any) = context.resources.getQuantityString(id, number, number, *more)

    fun cancel() {
        job?.cancel()
    }

    // One at a time
    private fun start(failed: Int, block: suspend () -> Unit) {
        // Not isActive: after Cancel the old one still tidies up
        if (job?.isCompleted == false) {
            news.trySend(text(R.string.busy))
            return
        }
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Files come from other apps and contacts from Android: both can fail in any way
                Log.w("Contacts", "File", e)
                news.trySend(text(failed))
            } finally {
                work = null
            }
        }
    }

    private suspend fun eachIn(uri: Uri, each: suspend (Incoming) -> Unit) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No file")
        VCardReader(input.buffered()).use { reader ->
            while (true) {
                coroutineContext.ensureActive()
                each(fromVCard(reader.readNext() ?: break))
            }
        }
    }

    // First only a look: how many there are and how many of them are here already
    fun look(uri: Uri) = start(R.string.cant_read_file) {
        found = null
        val result = withContext(Dispatchers.IO) {
            val here = Known(readCards(context))
            var total = 0
            var known = 0
            var leftOut = 0
            eachIn(uri) {
                if (it.fields.isEmpty()) return@eachIn
                total++
                if (here.has(it)) {
                    known++
                } else {
                    here.add(it.fields, it.photo != null)
                    leftOut += it.leftOut
                }
            }
            Found(uri, total, known, leftOut, placeName(context, newPlace(context).account))
        }
        when {
            result.total == 0 -> news.trySend(text(R.string.no_contacts_in_file))
            result.new == 0 -> news.trySend(text(R.string.all_known))
            else -> found = result
        }
    }

    fun import(file: Found) {
        found = null
        start(R.string.import_failed) {
            val now = Work(R.plurals.importing, file.new)
            work = now
            var saved = 0
            var failed = 0
            try {
                withContext(Dispatchers.IO) {
                    val here = Known(readCards(context))
                    val place = newPlace(context)
                    val groups by lazy(LazyThreadSafetyMode.NONE) { GroupFinder(context, place.account) }
                    eachIn(file.uri) { contact ->
                        if (contact.fields.isEmpty() || here.has(contact)) return@eachIn
                        try {
                            addContact(context, place, contact.fields, contact.photo?.let(::fittingPhoto), contact.starred, contact.groups.map { groups.find(it) })
                            here.add(contact.fields, contact.photo != null)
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
                val all = file.new
                news.trySend(
                    when {
                        saved == all -> count(R.plurals.imported, saved)
                        failed > 0 -> context.getString(R.string.imported_not_all, saved, failed)
                        else -> context.getString(R.string.imported_part, saved, all)
                    },
                )
                people.refresh()
            }
        }
    }

    // Writes all contacts, or those with these numbers. Returns how many.
    suspend fun write(out: OutputStream, ids: Collection<Long>?, now: Work? = null): Int {
        val cards = readCards(context, ids)
        val active = coroutineContext
        writeCards(
            out,
            cards.asSequence().map {
                active.ensureActive()
                toVCard(context, it, if (it.hasPhoto) readPhoto(context.contentResolver, it.id) else null)
            },
        ) { now?.let { it.done++ } }
        return cards.size
    }

    fun export(uri: Uri, ids: Collection<Long>?) = start(R.string.export_failed) {
        val now = Work(R.plurals.exporting, ids?.size ?: people.rows?.size ?: 0)
        work = now
        var complete = false
        try {
            val written = withContext(Dispatchers.IO) {
                val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No file")
                out.buffered().use { write(it, ids, now) }
            }
            complete = true
            news.trySend(count(R.plurals.exported, written))
        } finally {
            if (!complete) removeHalf(uri)
        }
    }

    // Half a file looks like a whole one
    private fun removeHalf(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            Log.w("Contacts", "Half a file is left", e)
        }
    }

    // A file that other apps can read, null if it failed
    suspend fun toShare(ids: Collection<Long>, name: String): Uri? = withContext(Dispatchers.IO) {
        try {
            val folder = File(File(context.cacheDir, "share"), System.currentTimeMillis().toString()).apply { mkdirs() }
            val safe = name.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().take(60).ifEmpty { "contacts" }
            val file = File(folder, "$safe.vcf")
            file.outputStream().buffered().use { write(it, ids) }
            FileProvider.getUriForFile(context, context.packageName + ".files", file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Contacts", "Can't share", e)
            null
        }
    }

    // The app that got a file may still be reading it, so only what is older than a day
    fun removeOldShared() {
        val limit = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        File(context.cacheDir, "share").listFiles()?.filter { it.lastModified() < limit }?.forEach { it.deleteRecursively() }
    }
}
