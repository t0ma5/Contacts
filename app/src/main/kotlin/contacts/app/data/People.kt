// The list of all contacts, always as Android has it
package contacts.app.data

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.ContentObserver
import android.icu.text.AlphabeticIndex
import android.icu.text.Collator
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// letter: the heading it is under
class Row(val person: Person, val letter: String) {
    // For the search, without accents and capitals
    val words = (listOf(person.name, person.nameLast) + person.other).joinToString("\n") { fold(it) }
    val digits = person.numbers.map(::digitsOf)
}

const val OTHER_LETTER = "#"

class People(private val context: Context, scope: CoroutineScope, private val settings: Settings) {
    // null: not read yet
    var rows by mutableStateOf<List<Row>?>(null)
        private set
    var groups by mutableStateOf<List<ContactGroup>>(emptyList())
        private set
    var failed by mutableStateOf(false)
        private set
    var canRead by mutableStateOf(allowed())
        private set

    // Goes up each time something may have changed, so an open contact is read again
    var changes by mutableIntStateOf(0)
        private set

    // Told after each reading that worked
    var onRead: (List<Row>) -> Unit = {}

    // Several changes in a row need only one more reading
    private val wishes = Channel<Unit>(Channel.CONFLATED)
    private var watching = false

    // One after the other, or an older list could replace a newer one
    private val one = Mutex()
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    init {
        scope.launch {
            for (wish in wishes) {
                read()
                // An import or another app writes many times a second
                withContext(Dispatchers.Default) { delay(300) }
            }
        }
    }

    private fun allowed() = listOf(READ_CONTACTS, WRITE_CONTACTS).all { context.checkSelfPermission(it) == PERMISSION_GRANTED }

    fun refresh() {
        canRead = allowed()
        if (!canRead) return
        if (!watching) {
            context.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
            watching = true
        }
        wishes.trySend(Unit)
    }

    // Also called by those who changed something and want it to be seen before they go on
    suspend fun read() {
        one.withLock { readNow() }
    }

    private suspend fun readNow() {
        val last = settings.sortByLast
        val found = withContext(Dispatchers.IO) {
            try {
                arrange(readPeople(context.contentResolver), last) to readGroups(context)
            } catch (e: Exception) {
                // Access can be taken away at any time, and the contacts of some phones fail in their own ways
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w("Contacts", "Can't read the list", e)
                null
            }
        }
        // What was there before stays on the screen
        if (found != null) {
            rows = found.first
            groups = found.second
            onRead(found.first)
        }
        failed = found == null
        changes++
    }
}

// Sorted as people expect it in the language of the phone, those without a letter at the end
fun arrange(people: List<Person>, byLast: Boolean): List<Row> {
    val locale = Locale.getDefault()
    val index = AlphabeticIndex<Unit>(locale).buildImmutableIndex()
    val collator = Collator.getInstance(locale)
    return people
        .map { person ->
            val name = if (byLast) person.nameLast else person.name
            val bucket = if (name.isBlank()) null else index.getBucket(index.getBucketIndex(name))
            val letter = if (bucket == null || bucket.labelType != AlphabeticIndex.Bucket.LabelType.NORMAL) OTHER_LETTER else bucket.label
            Row(person, letter) to collator.getCollationKey(name)
        }
        .sortedWith(compareBy<Pair<Row, android.icu.text.CollationKey>> { it.first.letter == OTHER_LETTER }.thenBy { it.second }.thenBy { it.first.person.id })
        .map { it.first }
}

private val Marks = Regex("""\p{M}+""")

fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Marks, "").lowercase(Locale.ROOT)

fun digitsOf(text: String) = text.filter { it.isDigit() }

// Each word must be somewhere: in the name, an e-mail, the company or the number
fun search(rows: List<Row>, text: String): List<Row> {
    val words = fold(text).split(' ', '\n').filter { it.isNotBlank() }
    if (words.isEmpty()) return rows
    // "040 123 45": a number is typed with spaces too
    val digits = digitsOf(text).takeIf { it.length >= 2 && text.none(Char::isLetter) }
        // "+358 40..." and "040..." are the same number, so without the zero in front
        ?.trimStart('0')?.takeIf { it.isNotEmpty() }
    return rows.filter { row ->
        words.all { it in row.words } || (digits != null && row.digits.any { digits in it })
    }
}
