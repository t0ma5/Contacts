// Contacts that only this app has: the hidden ones and the bin
package contacts.app.ui

import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import contacts.app.R
import contacts.app.data.BIN
import contacts.app.data.HIDDEN
import contacts.app.data.Kept
import contacts.app.data.Row as PersonLine
import contacts.app.data.Sharing
import contacts.app.data.daysLeft
import contacts.app.data.toPerson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HiddenPage(hands: Hands, open: (Page) -> Unit, onClose: () -> Unit) {
    val keeping = hands.app.keeping
    SelectPage(
        hands, stringResource(R.string.hidden_contacts), keeping.hiddenRows, stringResource(R.string.no_hidden), onClose,
        { open(Page(Kinds.KEPT, it.person.id, HIDDEN)) },
        choices = { picked ->
            val ids = picked.map { it.id }
            listOf(Choice(R.string.show_again) { hands.showAgain(ids) }, Choice(R.string.delete) { hands.deleteHidden(ids) })
        },
        icons = { IconAction(R.drawable.ic_add, stringResource(R.string.new_hidden), { open(Page(Kinds.EDIT, lookup = HIDDEN)) }) },
        version = keeping.changes,
    )
}

@Composable
fun BinPage(hands: Hands, open: (Page) -> Unit, onClose: () -> Unit) {
    val keeping = hands.app.keeping
    // What is deleted for good after a yes
    var toDelete by remember { mutableStateOf<List<Long>>(emptyList()) }
    // The newest first, so without letters
    val isLocked = hands.app.lock.isLocked
    val lines = remember(keeping.inBin, isLocked) { keeping.inBin?.filterNot { isLocked && it.wasHidden }?.map { PersonLine(it.toPerson(BIN), "") } }
    // Hidden ones that were deleted are behind the same lock
    val locked = if (isLocked) keeping.inBin.orEmpty().count { it.wasHidden } else 0
    if (keeping.inBin.orEmpty().any { it.wasHidden }) NotInRecents(hands)
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { keeping.tidy() }
        keeping.read()
    }
    SelectPage(
        hands, stringResource(R.string.bin), lines, stringResource(if (locked > 0) R.string.nothing_else_in_bin else R.string.bin_empty), onClose, { open(Page(Kinds.KEPT, it.person.id, BIN)) },
        choices = { picked ->
            val ids = picked.map { it.id }
            listOf(Choice(R.string.restore) { hands.restore(ids) }, Choice(R.string.delete_for_good) { toDelete = ids })
        },
        icons = {
            if (!lines.isNullOrEmpty()) MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                listOf(Choice(R.string.empty_bin) { toDelete = lines.map { it.person.id } })
            }
        },
        version = keeping.changes,
        note = { person -> daysLeft(person.id).let { hands.app.resources.getQuantityString(R.plurals.days_left, it, it) } },
        top = { if (locked > 0) Notice(pluralStringResource(R.plurals.locked_in_bin, locked, locked), Action(stringResource(R.string.unlock)) { hands.unlocked() }) },
    )
    // A question that was left open must not outlive the lock: only what can be seen
    val sure = toDelete.filter { id -> lines.orEmpty().any { it.person.id == id } }
    if (sure.isNotEmpty()) DeleteForGood(hands, sure) { toDelete = emptyList() }
}

@Composable
private fun DeleteForGood(hands: Hands, ids: List<Long>, onClose: () -> Unit) = Question(
    pluralStringResource(R.plurals.delete_title, ids.size, ids.size), stringResource(R.string.delete_for_good_text), stringResource(R.string.delete), onClose,
    {
        onClose()
        hands.deleteForGood(ids)
    },
    danger = true,
)

// One of them. page.lookup tells which of the two.
@Composable
fun KeptPage(hands: Hands, page: Page, open: (Page) -> Unit, onClose: () -> Unit) {
    val keeping = hands.app.keeping
    val isHidden = page.lookup == HIDDEN
    var found by remember { mutableStateOf<Pair<Kept, ImageBitmap?>?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    LaunchedEffect(keeping.changes) {
        val now = withContext(Dispatchers.IO) {
            try {
                keeping.shelf(page.lookup).get(page.id)?.let { it to it.photo?.let { file -> BitmapFactory.decodeFile(file.path) }?.asImageBitmap() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Contacts", "Can't read a kept contact", e)
                null
            }
        }
        if (now == null) onClose() else found = now
    }
    val kept = found?.first
    if (!isHidden && kept?.wasHidden == true) {
        // A deleted hidden one. The hidden ones themselves are locked before this page is reached.
        if (hands.app.lock.isLocked) {
            LockedPage(hands, onClose = onClose)
            return
        }
        NotInRecents(hands)
    }
    ToolScreen(stringResource(R.string.contact), onClose, {
        if (kept != null) {
            if (isHidden) IconAction(R.drawable.ic_edit, stringResource(R.string.edit), { open(Page(Kinds.EDIT, kept.id, HIDDEN)) })
            MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                if (isHidden) {
                    listOf(
                        Choice(R.string.share) { hands.share(Sharing(kept.card.name, listOf(kept.card)) { kept.photo?.readBytes() }) },
                        Choice(R.string.code) { open(Page(Kinds.CODE, kept.id, HIDDEN)) },
                        Choice(R.string.show_again) { hands.showAgain(listOf(kept.id)) },
                        Choice(R.string.delete) { hands.deleteHidden(listOf(kept.id)) },
                    )
                } else {
                    listOf(Choice(R.string.restore) { hands.restore(listOf(kept.id)) }, Choice(R.string.delete_for_good) { askDelete = true })
                }
            }
        }
    }) {
        found?.let { (one, photo) ->
            if (!isHidden) {
                val days = daysLeft(one.id)
                Notice(pluralStringResource(R.plurals.days_left, days, days), Action(stringResource(R.string.restore)) { hands.restore(listOf(one.id)) })
            }
            WholeCard(hands, one.card, photo, stringResource(if (isHidden) R.string.only_here else R.string.bin))
        }
    }
    if (askDelete && kept != null) DeleteForGood(hands, listOf(kept.id)) { askDelete = false }
}
