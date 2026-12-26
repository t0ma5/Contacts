package contacts.app.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import contacts.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Android has no bin for contacts. So one that is deleted is only hidden at first, and deleted for good when "Undo" is
// gone or the app is left. If the app is stopped before that, nothing is lost.
class Deleting(private val context: Context, private val scope: CoroutineScope, private val people: People, private val files: Files) {
    // The number of each contact and its entries
    class Batch(val contacts: List<Pair<Long, List<Long>>>)

    private var waiting = listOf<Batch>()

    // The lists leave these out
    var hidden by mutableStateOf<Set<Long>>(emptySet())
        private set

    fun begin(contacts: List<Pair<Long, List<Long>>>): Batch {
        val batch = Batch(contacts)
        waiting = waiting + batch
        hidden = hidden + contacts.map { it.first }
        return batch
    }

    // false: too late
    fun undo(batch: Batch): Boolean {
        if (batch !in waiting) return false
        waiting = waiting - batch
        hidden = hidden - batch.contacts.map { it.first }.toSet()
        return true
    }

    fun finish(batch: Batch) {
        if (batch !in waiting) return
        waiting = waiting - batch
        scope.launch {
            val failed = withContext(Dispatchers.IO) {
                batch.contacts.count { (_, entries) ->
                    try {
                        !removeContact(context.contentResolver, entries)
                    } catch (e: Exception) {
                        Log.w("Contacts", "Not deleted", e)
                        true
                    }
                }
            }
            people.read()
            hidden = hidden - batch.contacts.map { it.first }.toSet()
            if (failed > 0) files.news.trySend(context.getString(R.string.not_deleted))
        }
    }

    fun finishAll() = waiting.forEach(::finish)
}
