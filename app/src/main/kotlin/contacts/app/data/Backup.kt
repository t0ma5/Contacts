// A .vcf of all contacts in a folder of the user's choice, once a day if something changed
package contacts.app.data

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.core.net.toUri
import contacts.app.BackupJob
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val JOB = 1
private const val DAY = 24 * 60 * 60 * 1000L
const val KEEP_BACKUPS = 10

// Only files with such a name are ever removed. Some storage apps add " (1)" or the ending once more.
private val BackupName = Regex("""contacts-backup-\d{4}-\d{2}-\d{2}-\d{6}( ?\(\d+\))?(\.vcf){1,2}""")

// A file in the folder
class Stored(val name: String, val id: String) {
    // Some storage apps change the name, others give a new number once the file is uploaded
    fun isSame(made: Stored) = id == made.id || (made.name.isNotEmpty() && name.startsWith(made.name.removeSuffix(".vcf")))
}

// Which files are too old. Never the one that was just made: if the clock is wrong, its name can be the oldest.
fun tooOld(files: List<Stored>, justMade: Stored): List<Stored> =
    files.filter { BackupName.matches(it.name) }.sortedByDescending { it.name }.drop(KEEP_BACKUPS).filterNot { it.isSame(justMade) }

// EMPTY: there are no contacts, so nothing was written. PARTLY: some contacts could not be written.
enum class BackupResult { DONE, EMPTY, PARTLY, FAILED }

class Backup(private val context: Context, private val settings: Settings, private val files: Files) {
    private val resolver = context.contentResolver
    private val one = Mutex()

    val isOn get() = settings.backupFolder.isNotEmpty()

    // "Documents/Contacts", as far as the folder tells
    fun folderName(): String {
        val path = DocumentsContract.getTreeDocumentId(settings.backupFolder.toUri())
        return path.substringAfter(':').ifEmpty { path.substringBefore(':') }
    }

    fun turnOn(folder: Uri) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.takePersistableUriPermission(folder, both)
        val before = settings.backupFolder
        if (before.isNotEmpty() && before != folder.toString()) giveBack(before.toUri())
        settings.backupFolder = folder.toString()
        settings.backupHash = ""
        settings.backupFile = ""
        settings.backupName = ""
        settings.backupTime = 0
        settings.backupMissing = 0
        settings.backupFailed = false
        plan()
    }

    fun turnOff() {
        if (isOn) giveBack(settings.backupFolder.toUri())
        settings.backupFolder = ""
        settings.backupFailed = false
        settings.backupMissing = 0
        context.getSystemService(JobScheduler::class.java).cancel(JOB)
    }

    private fun giveBack(folder: Uri) {
        try {
            resolver.releasePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Android took it back already
        }
    }

    // Also at each start of the app: a job can get lost, for example when the app was stopped in the settings
    fun plan() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!isOn || scheduler.getPendingJob(JOB) != null) return
        scheduler.schedule(JobInfo.Builder(JOB, ComponentName(context, BackupJob::class.java)).setPeriodic(DAY).setPersisted(true).build())
    }

    // always: also if nothing changed
    suspend fun run(always: Boolean = false): BackupResult = one.withLock {
        val folder = settings.backupFolder
        if (folder.isEmpty()) return BackupResult.EMPTY
        try {
            val result = withContext(Dispatchers.IO) { save(folder.toUri(), always) }
            if (settings.backupFolder == folder) settings.backupFailed = false
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The folder is gone, the card was taken out, access to contacts was taken away
            Log.w("Contacts", "No backup", e)
            // Another folder may have been chosen meanwhile
            if (settings.backupFolder == folder) settings.backupFailed = true
            BackupResult.FAILED
        }
    }

    private suspend fun save(tree: Uri, always: Boolean): BackupResult {
        val whole = File.createTempFile("backup", ".vcf", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val written = DigestOutputStream(whole.outputStream().buffered(), digest).use { files.write(it, null) }
            // An empty list is more likely a mistake than a wish. It must not push out the good files.
            if (written.done == 0) {
                if (written.failed > 0) throw IOException("No contact could be written")
                return BackupResult.EMPTY
            }
            val hash = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            // The user may have deleted the last one
            val last = Stored(settings.backupName, settings.backupFile)
            val isThere = list(tree).any { it.isSame(last) }
            if (always || hash != settings.backupHash || !isThere) {
                val name = "contacts-backup-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)) + ".vcf"
                val file = DocumentsContract.createDocument(resolver, folder, "text/x-vcard", name) ?: throw IOException("No new file")
                copy(whole, file)
                val made = Stored(name, DocumentsContract.getDocumentId(file))
                settings.backupHash = hash
                settings.backupFile = made.id
                settings.backupName = made.name
                // Only now that the new one is complete. Not if Android had no contacts and only hidden ones are in it:
                // that is more likely a mistake too.
                for (old in if (written.hidden == written.done) emptyList() else tooOld(list(tree), made)) {
                    DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, old.id))
                }
            }
            settings.backupTime = System.currentTimeMillis()
            settings.backupMissing = written.failed.toLong()
            return if (written.failed > 0) BackupResult.PARTLY else BackupResult.DONE
        } finally {
            whole.delete()
        }
    }

    private fun copy(from: File, to: Uri) {
        var complete = false
        try {
            val out: OutputStream = resolver.openOutputStream(to, "w") ?: throw IOException("Can't write")
            val written = out.use { from.inputStream().use { input -> input.copyTo(it) } }
            if (written != from.length()) throw IOException("Only $written bytes")
            complete = true
        } finally {
            // Half a file would count as one of the ten
            if (!complete) {
                try {
                    DocumentsContract.deleteDocument(resolver, to)
                } catch (e: Exception) {
                    Log.w("Contacts", "Half a backup is left", e)
                }
            }
        }
    }

    private fun list(tree: Uri): List<Stored> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = ArrayList<Stored>()
        resolver.rows(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)) {
            found += Stored(it.getString(1).orEmpty(), it.getString(0))
        }
        return found
    }
}
