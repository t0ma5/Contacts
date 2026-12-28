// Contacts as icons on the home screen. An icon belongs to the home screen: this app can change it and switch it off, but
// not take it away. So when a contact is hidden or deleted, its icon loses the name and the photo.
package contacts.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.net.Uri
import android.provider.ContactsContract.Contacts
import android.util.Log
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import contacts.app.MainActivity
import contacts.app.OutsideActivity
import contacts.app.R
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val GONE = "gone"
private const val DAY = 24 * 60 * 60 * 1000L

private const val BACK = 0xFF111111.toInt()
private const val FRONT = 0xFFE6E6E6.toInt()
private const val STRIP = 0xE6111111.toInt()

class Home(private val context: Context) {
    private val manager = context.getSystemService(ShortcutManager::class.java)

    // Which contact each icon belongs to. Not in the icon: the app of the home screen can read what is in there.
    private val store = context.getSharedPreferences("home", Context.MODE_PRIVATE)
    private val one = Mutex()

    // number: the phone app opens with it, null = the page of the contact opens. shown: what the icon looks like now.
    private class Pin(val entries: List<Long>, val lookup: String, val number: String?, val shown: String)

    private fun read(id: String): Pin? {
        val (entries, lookup, number, shown) = store.getString(id, null)?.split('\n')?.takeIf { it.size == 4 } ?: return null
        return Pin(entries.split(',').mapNotNull { it.toLongOrNull() }, lookup, number.ifEmpty { null }, shown)
    }

    private fun write(id: String, pin: Pin) = store.edit {
        putString(id, listOf(pin.entries.joinToString(","), pin.lookup, pin.number?.let(::oneLine).orEmpty(), pin.shown).joinToString("\n"))
    }

    // Some home screens don't take icons
    fun isPossible(): Boolean = try {
        manager.isRequestPinShortcutSupported
    } catch (e: RuntimeException) {
        Log.w("Contacts", "No answer about icons", e)
        false
    }

    // Android asks the user where it goes. false: it can't be done.
    suspend fun pin(person: Person, number: String?): Boolean = one.withLock {
        withContext(Dispatchers.IO) {
            // Each has a number of its own: one that was switched off can't be asked for again
            val id = System.currentTimeMillis().toString()
            try {
                write(id, Pin(person.entries, person.lookup, number, ""))
                manager.requestPinShortcut(info(id, person, number), null)
            } catch (e: RuntimeException) {
                Log.w("Contacts", "No icon", e)
                false
            }
        }
    }

    // people: all that are here. Each icon gets the name, photo and number that its contact has now.
    suspend fun refresh(people: List<Person>) = one.withLock {
        withContext(Dispatchers.IO) {
            try {
                refreshNow(people)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w("Contacts", "Icons not changed", e)
            }
        }
    }

    private fun refreshNow(people: List<Person>) {
        if (store.all.isEmpty()) return
        val pinned = manager.pinnedShortcuts
        val ids = pinned.map { it.id }.toSet()
        // Taken away by the user. A new one may still wait for their answer.
        val old = store.all.keys.filter { it !in ids && System.currentTimeMillis() - (it.toLongOrNull() ?: 0) > DAY }
        if (old.isNotEmpty()) store.edit { for (id in old) remove(id) }
        for (icon in pinned) {
            val pin = read(icon.id) ?: continue
            val person = people.find { person -> person.entries.any { it in pin.entries } } ?: cameBack(pin, people)
            val number = pin.number?.let { before -> person?.numbers?.let { all -> all.find { it == before } ?: all.find { isSame(it, before) } } }
            if (person == null || (pin.number != null && number == null)) {
                switchOff(icon, pin)
                continue
            }
            val shown = listOf(person.name, person.lookup, person.entries, number, small(person)?.contentHashCode()).hashCode().toString()
            if (icon.isEnabled && shown == pin.shown) continue
            if (!icon.isEnabled || pin.shown == GONE) manager.enableShortcuts(listOf(icon.id))
            // false: Android has had enough for now. Then the next reading does it.
            if (manager.updateShortcuts(listOf(info(icon.id, person, number)))) write(icon.id, Pin(person.entries, person.lookup, number, shown))
        }
    }

    // Also "22 12 34 56" and "+47 22 12 34 56": too short for sameNumber, but here both are of one person
    private fun isSame(a: String, b: String): Boolean {
        val one = plainNumber(a)
        val two = plainNumber(b)
        if (sameNumber(one, two)) return true
        if (one.startsWith("+") == two.startsWith("+")) return false
        val (whole, local) = if (one.startsWith("+")) one to two else two to one
        val end = digitsOf(local).trimStart('0')
        return end.length >= 5 && digitsOf(whole).endsWith(end)
    }

    // Restored from the bin, shown again or synchronised anew: it has other numbers, but Android may know its key
    private fun cameBack(pin: Pin, people: List<Person>): Person? {
        if (pin.lookup.isEmpty()) return null
        context.contentResolver.rows(Uri.withAppendedPath(Contacts.CONTENT_LOOKUP_URI, pin.lookup), arrayOf(Contacts._ID)) { row ->
            val id = row.getLong(0)
            return people.find { it.id == id }
        }
        return null
    }

    private fun switchOff(icon: ShortcutInfo, pin: Pin) {
        if (pin.shown == GONE && !icon.isEnabled) return
        if (pin.shown != GONE) {
            val name = context.getString(R.string.contact)
            val empty = ShortcutInfo.Builder(context, icon.id)
                .setShortLabel(name)
                .setLongLabel(name)
                .setIcon(Icon.createWithAdaptiveBitmap(picture("", null, false)))
                .setIntent(Intent(Intent.ACTION_MAIN, null, context, MainActivity::class.java))
                .build()
            if (manager.updateShortcuts(listOf(empty))) write(icon.id, Pin(pin.entries, pin.lookup, pin.number, GONE))
        }
        manager.disableShortcuts(listOf(icon.id), context.getString(R.string.contact_gone))
    }

    private fun info(id: String, person: Person, number: String?): ShortcutInfo {
        val name = person.name.ifBlank { context.getString(R.string.no_name) }
        val contact = if (person.lookup.isEmpty()) contactUri(person.id) else Contacts.getLookupUri(person.id, person.lookup)
        val photo = readPhoto(context.contentResolver, person.id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        return ShortcutInfo.Builder(context, id)
            .setShortLabel(name)
            // For screen readers: two icons of one person must not sound the same
            .setLongLabel(if (number == null) name else context.getString(R.string.call_name, name))
            .setIcon(Icon.createWithAdaptiveBitmap(picture(name, photo, number != null)))
            .setIntent(
                if (number == null) Intent(Intent.ACTION_VIEW, contact, context, OutsideActivity::class.java)
                else Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)),
            )
            .build()
    }

    // To see whether the photo is another one: its address stays the same
    private fun small(person: Person): ByteArray? = try {
        person.photo?.let { context.contentResolver.openInputStream(it.toUri())?.use { stream -> stream.readBytes() } }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    // 108 dp wide, of which home screens show the 72 in the middle, in a shape of their own
    fun picture(name: String, photo: Bitmap?, isNumber: Boolean): Bitmap {
        val point = context.resources.displayMetrics.density
        val side = (108 * point).roundToInt()
        val image = createBitmap(side, side)
        val canvas = Canvas(image)
        canvas.drawColor(BACK)
        canvas.scale(point, point)
        if (photo != null) {
            val square = minOf(photo.width, photo.height)
            val left = (photo.width - square) / 2
            val top = (photo.height - square) / 2
            canvas.drawBitmap(photo, Rect(left, top, left + square, top + square), RectF(18f, 18f, 90f, 90f), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = FRONT
                textSize = 32f
                textAlign = Paint.Align.CENTER
                typeface = context.resources.getFont(R.font.montserrat_medium)
            }
            canvas.drawText(firstLetter(name), 54f, (if (isNumber) 46f else 54f) - (paint.ascent() + paint.descent()) / 2, paint)
        }
        if (isNumber) {
            canvas.drawRect(0f, 67f, 108f, 108f, Paint().apply { color = STRIP })
            context.getDrawable(R.drawable.ic_phone)?.mutate()?.apply {
                setTint(FRONT)
                setBounds(46, 69, 62, 85)
                draw(canvas)
            }
        }
        return image
    }
}

// Not half of an emoji
fun firstLetter(name: String): String {
    val at = name.indexOfFirst { it.isLetterOrDigit() || it.isSurrogate() }
    return if (at < 0) "" else String(Character.toChars(name.codePointAt(at))).uppercase()
}
