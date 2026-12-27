package contacts.app.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import contacts.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// A contact that is deleted only disappears from the lists at first. When "Undo" is gone or the app is left, it goes from
// Android's contacts to the bin of this app. If the app is stopped before that, nothing is lost.
class Deleting(private val context: Context, private val scope: CoroutineScope, private val people: People, private val files: Files, private val keeping: Keeping) {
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
            val failed = batch.contacts.eachSafely { (_, entries) -> keeping.throwAway(entries) }
            keeping.read()
            people.read()
            hidden = hidden - batch.contacts.map { it.first }.toSet()
            if (failed > 0) files.news.trySend(context.getString(R.string.not_deleted))
        }
    }

    fun finishAll() = waiting.forEach(::finish)
}
