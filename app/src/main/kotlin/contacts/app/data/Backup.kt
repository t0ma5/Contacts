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

// Only files with exactly such a name are ever removed
private val BackupName = Regex("""contacts-backup-\d{4}-\d{2}-\d{2}-\d{6}\.vcf""")

// Which of the files in the folder are too old
fun tooOld(names: List<String>): List<String> = names.filter { BackupName.matches(it) }.sortedDescending().drop(KEEP_BACKUPS)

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
        settings.backupTime = 0
        settings.backupFailed = false
        plan()
    }

    fun turnOff() {
        if (isOn) giveBack(settings.backupFolder.toUri())
        settings.backupFolder = ""
        settings.backupFailed = false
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

    // Returns false if it failed. always: also if nothing changed.
    suspend fun run(always: Boolean = false): Boolean = one.withLock {
        val folder = settings.backupFolder
        if (folder.isEmpty()) return true
        try {
            withContext(Dispatchers.IO) { save(folder.toUri(), always) }
            settings.backupFailed = false
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The folder is gone, the card was taken out, access to contacts was taken away
            Log.w("Contacts", "No backup", e)
            // Another folder may have been chosen meanwhile
            if (settings.backupFolder == folder) settings.backupFailed = true
            false
        }
    }

    private suspend fun save(tree: Uri, always: Boolean) {
        val whole = File.createTempFile("backup", ".vcf", context.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val count = DigestOutputStream(whole.outputStream().buffered(), digest).use { files.write(it, null) }
            // An empty list is more likely a mistake than a wish. It must not push out the good files.
            if (count == 0) return
            val hash = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val before = list(tree)
            val isThere = before.keys.any { BackupName.matches(it) }
            if (always || hash != settings.backupHash || !isThere) {
                val name = "contacts-backup-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)) + ".vcf"
                val file = DocumentsContract.createDocument(resolver, folder, "text/x-vcard", name) ?: throw IOException("No new file")
                copy(whole, file)
                settings.backupHash = hash
                // Only now that the new one is complete
                val after = list(tree)
                for (old in tooOld(after.keys.toList())) {
                    DocumentsContract.deleteDocument(resolver, after.getValue(old))
                }
            }
            settings.backupTime = System.currentTimeMillis()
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

    private fun list(tree: Uri): Map<String, Uri> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val found = HashMap<String, Uri>()
        resolver.rows(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)) {
            found[it.getString(1).orEmpty()] = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
        }
        return found
    }
}
