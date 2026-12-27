// Contacts that only this app has: those in the bin and the hidden ones. Android has no place for either, so they are files
// in the folder of the app, which no other app can read. One .vcf for each, and its photo beside it.
// Everything here takes time: not on the main thread, unless it says otherwise.
package contacts.app.data

import android.accounts.Account
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.mangstadt.vinnie.io.VObjectPropertyValues
import ezvcard.io.text.VCardReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// In the place of Android's key, for contacts that Android doesn't have. A real key has no "/" in it.
const val HIDDEN = "/hidden"
const val BIN = "/bin"

const val BIN_DAYS = 30
private const val DAY = 24 * 60 * 60 * 1000L

// These contacts have only one entry, and it can be changed
private const val ENTRY = 1L

// id: the time when it was put there. account: where it was before. wasHidden: a hidden one that was deleted.
class Kept(val id: Long, val card: Card, val account: Account?, val wasHidden: Boolean, val photo: File?)

// How long it is still in the bin
fun daysLeft(id: Long, now: Long = System.currentTimeMillis()): Int = (BIN_DAYS - (now - id) / DAY).toInt().coerceIn(0, BIN_DAYS)

// What a contact without a name is called, as Android does it
fun shownName(fields: List<Field>): String {
    fun first(kind: Kind) = fields.filter { it.kind == kind }.firstNotNullOfOrNull { field -> field.values.firstOrNull { it.isNotBlank() } }
    val name = fields.find { it.kind == Kind.NAME }?.values?.filter { it.isNotBlank() }?.joinToString(" ") { it.trim() }
    return name?.ifEmpty { null } ?: first(Kind.NICKNAME) ?: first(Kind.WORK) ?: first(Kind.PHONE) ?: first(Kind.EMAIL) ?: ""
}

private fun lastFirst(card: Card): String {
    val name = card.of(Kind.NAME).firstOrNull()?.values ?: return card.name
    val rest = listOf(name[GIVEN], name[MIDDLE]).filter { it.isNotBlank() }.joinToString(" ")
    return listOf(name[FAMILY], rest).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { card.name }
}

fun Kept.toPerson(lookup: String): Person {
    fun all(kind: Kind) = card.of(kind).map { it.value }
    return Person(
        id, lookup, card.name, lastFirst(card), card.starred, photo?.let { Uri.fromFile(it).toString() },
        all(Kind.PHONE), all(Kind.EMAIL) + all(Kind.WORK).filter { it.isNotBlank() } + all(Kind.NICKNAME), emails = all(Kind.EMAIL),
    )
}

class Shelf(private val context: Context, private val folder: File) {
    private fun textOf(id: Long) = File(folder, "$id.vcf")
    private fun photoOf(id: Long) = File(folder, "$id.photo")
    private fun ids() = folder.list().orEmpty().filter { it.endsWith(".vcf") }.mapNotNull { it.removeSuffix(".vcf").toLongOrNull() }.sorted()

    // One that can't be read is left out, not thrown away
    @Synchronized
    fun all(): List<Kept> = ids().mapNotNull {
        try {
            load(it)
        } catch (e: Exception) {
            Log.w("Contacts", "Can't read a kept contact", e)
            null
        }
    }

    // null: it isn't here any more
    @Synchronized
    fun get(id: Long): Kept? = if (textOf(id).exists()) load(id) else null

    private fun load(id: Long): Kept? {
        val file = VCardReader(textOf(id).inputStream().buffered()).use { it.readNext() } ?: return null
        val incoming = fromVCard(file)
        fun own(name: String) = file.getExtendedProperty(name)?.value?.let { VObjectPropertyValues.unescape(it) }?.ifEmpty { null }
        val name = own(KEPT_NAME)
        val type = own(KEPT_TYPE)
        val fields = incoming.fields.mapIndexed { i, field -> field.copy(id = i + 1L, entry = ENTRY) }
        val photo = photoOf(id).takeIf { it.exists() }
        val card = Card(id, "", shownName(fields), incoming.starred, photo != null, listOf(Entry(ENTRY, 0, null, true)), fields, incoming.groups)
        return Kept(id, card, if (name == null || type == null) null else Account(name, type), incoming.isHidden, photo)
    }

    // Complete or not at all: half a contact would look like a whole one
    private fun write(file: File, bytes: ByteArray) {
        val new = File(folder, file.name + ".new")
        try {
            FileOutputStream(new).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (!new.renameTo(file)) throw IOException("Can't rename ${file.name}")
        } finally {
            new.delete()
        }
    }

    // id: of the one that is replaced, null = a new one. Returns the number it has here.
    @Synchronized
    fun put(card: Card, photo: ByteArray?, account: Account?, isHidden: Boolean, id: Long? = null): Long {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No folder")
        val at = id ?: generateSequence(System.currentTimeMillis()) { it + 1 }.first { !textOf(it).exists() }
        val text = toVCard(context, card, null).apply {
            if (isHidden) addExtendedProperty(HIDDEN_MARK, "1")
            if (account != null) {
                addExtendedProperty(KEPT_NAME, VObjectPropertyValues.escape(account.name))
                addExtendedProperty(KEPT_TYPE, VObjectPropertyValues.escape(account.type))
            }
        }
        val bytes = cardBytes(text)
        if (photo != null) write(photoOf(at), photo)
        write(textOf(at), bytes)
        // Only now that the new text is there
        if (photo == null) photoOf(at).delete()
        return at
    }

    @Synchronized
    fun remove(id: Long) {
        textOf(id).delete()
        photoOf(id).delete()
    }

    @Synchronized
    fun removeBefore(time: Long) = ids().filter { it < time }.forEach(::remove)
}

// Which of these entries Android still has, and the contact of each
private fun entriesThere(resolver: ContentResolver, entries: List<Long>): Map<Long, Long> {
    val there = LinkedHashMap<Long, Long>()
    resolver.rows(
        RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID),
        "${RawContacts._ID} IN (${entries.joinToString(",")}) AND ${RawContacts.DELETED}=0", order = RawContacts._ID,
    ) { there[it.getLong(0)] = it.getLong(1) }
    return there
}

class Keeping(private val context: Context, private val settings: Settings) {
    private val resolver = context.contentResolver
    val bin = Shelf(context, File(context.filesDir, "bin"))
    val hidden = Shelf(context, File(context.filesDir, "hidden"))

    // For the screens. null: not read yet.
    var inBin by mutableStateOf<List<Kept>?>(null)
        private set
    var hiddenRows by mutableStateOf<List<Row>?>(null)
        private set
    var changes by mutableIntStateOf(0)
        private set
    private val one = Mutex()

    fun shelf(name: String) = if (name == BIN) bin else hidden

    // From the main thread. By those who changed something.
    suspend fun read() = one.withLock {
        val last = settings.sortByLast
        val (deleted, rows) = withContext(Dispatchers.IO) { bin.all().asReversed() to arrange(hidden.all().map { it.toPerson(HIDDEN) }, last) }
        inBin = deleted
        hiddenRows = rows
        changes++
    }

    // At the start of the app and whenever the bin is opened
    fun tidy(now: Long = System.currentTimeMillis()) = bin.removeBefore(now - BIN_DAYS * DAY)

    // Out of Android's contacts and into one of the two. By its entries, like removeContact: nobody else goes instead.
    // Returns false if it is still in Android's contacts.
    @Synchronized
    private fun move(entries: List<Long>, to: Shelf, isHidden: Boolean): Boolean {
        if (entries.isEmpty()) return false
        val before = entriesThere(resolver, entries)
        // Another app deleted it already
        if (before.isEmpty()) return true
        // Usually one. Another app can have separated it meanwhile, or joined something to it that must stay.
        val cards = readCards(context, before.values.toSet())
        val parts = cards.flatMap { it.entries }.filter { it.id in before }
        // Nothing goes that was not read
        if (parts.size != before.size) throw CantReadException()
        val card = Card(
            cards[0].id, cards[0].lookup, cards[0].name, cards.any { it.starred }, cards.any { it.hasPhoto },
            parts, cards.flatMap { it.fields }.filter { it.entry in before }, cards.flatMap { it.groups }.distinct(),
        )
        val photo = cards.find { it.hasPhoto }?.let { readPhoto(resolver, it.id) }
        val kept = to.put(card, photo, card.home?.account, isHidden)
        try {
            removeContact(resolver, before.keys.toList())
        } catch (e: Exception) {
            Log.w("Contacts", "Not removed", e)
        }
        val after = try {
            entriesThere(resolver, entries)
        } catch (e: Exception) {
            // Nobody knows. Twice is better than gone.
            Log.w("Contacts", "Can't see whether it is removed", e)
            return true
        }
        if (after.keys.containsAll(before.keys)) to.remove(kept)
        return after.isEmpty()
    }

    fun throwAway(entries: List<Long>) = move(entries, bin, isHidden = false)

    fun hide(entries: List<Long>) = move(entries, hidden, isHidden = true)

    // Back to where it was, if that account is still on the phone. It is a new contact for Android.
    private fun addBack(kept: Kept) {
        val photo = kept.photo?.readBytes()?.let(::fittingPhoto)
        fun add(place: Place) {
            val groups = GroupFinder(context, place.account)
            addContact(context, place, kept.card.fields, photo, kept.card.starred, kept.card.groups.mapNotNull(groups::findOrNull))
        }
        val account = kept.account?.takeIf(::isOnline)
        try {
            add(if (account != null) Place(account, true) else newPlace(context))
        } catch (e: RuntimeException) {
            if (account == null) throw e
            Log.w("Contacts", "Not in its old account", e)
            add(newPlace(context))
        }
    }

    // Only one that is synchronised, because Android removes contacts of an account that isn't on the phone.
    // For the others newPlace knows what is allowed.
    private fun isOnline(account: Account): Boolean {
        if (!Accounts(context).uploads(account)) return false
        val args = arrayOf(account.name, account.type)
        resolver.rows(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.ACCOUNT_NAME}=? AND ${RawContacts.ACCOUNT_TYPE}=?", args) { return true }
        resolver.rows(Groups.CONTENT_URI, arrayOf(Groups._ID), "${Groups.ACCOUNT_NAME}=? AND ${Groups.ACCOUNT_TYPE}=?", args) { return true }
        return false
    }

    // One at a time, here and below: a button that is pressed twice must not make two contacts.
    // Out of the bin. false: it isn't there any more.
    @Synchronized
    fun restore(id: Long): Boolean {
        val kept = bin.get(id) ?: return false
        if (kept.wasHidden) hidden.put(kept.card, kept.photo?.readBytes(), kept.account, isHidden = true) else addBack(kept)
        bin.remove(id)
        return true
    }

    // A hidden one is for all apps again. false: it isn't there any more.
    @Synchronized
    fun show(id: Long): Boolean {
        val kept = hidden.get(id) ?: return false
        addBack(kept)
        hidden.remove(id)
        return true
    }

    // A hidden one goes to the bin. Returns its number there, null = it isn't there any more.
    @Synchronized
    fun throwAwayHidden(id: Long): Long? {
        val kept = hidden.get(id) ?: return null
        val new = bin.put(kept.card, kept.photo?.readBytes(), kept.account, isHidden = true)
        hidden.remove(id)
        return new
    }

    // A new or changed one. id 0: new. Returns its number.
    @Synchronized
    fun save(id: Long, fields: List<Field>, photo: PhotoChange): Long {
        // If it was deleted meanwhile, it is a new one
        val before = if (id == 0L) null else hidden.get(id)
        val picture = when (photo) {
            PhotoChange.Keep -> before?.photo?.readBytes()
            PhotoChange.Remove -> null
            is PhotoChange.New -> photo.jpeg
        }
        // The editor shows one company and one nickname. A second one must not get lost.
        val shown = before?.card?.editable().orEmpty()
        val all = fields + before?.card?.fields.orEmpty().filter { field -> field.kind.single && shown.none { it.sameAs(field) } }
        val card = Card(0, "", shownName(all), before?.card?.starred == true, picture != null, emptyList(), all, before?.card?.groups.orEmpty())
        return hidden.put(card, picture, before?.account, isHidden = true, id = before?.id)
    }

    // From a file in which it was hidden too
    fun add(contact: Incoming) {
        val photo = contact.photo?.let(::fittingPhoto)
        hidden.put(Card(0, "", shownName(contact.fields), contact.starred, photo != null, emptyList(), contact.fields, contact.groups), photo, null, isHidden = true)
    }
}

// Does something with many, one after the other. Returns how many didn't work: one that fails doesn't stop the others.
suspend fun <T> List<T>.eachSafely(change: (T) -> Boolean): Int = withContext(Dispatchers.IO) {
    count {
        try {
            !change(it)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Contacts", "One of ${this@eachSafely.size} didn't work", e)
            true
        }
    }
}
