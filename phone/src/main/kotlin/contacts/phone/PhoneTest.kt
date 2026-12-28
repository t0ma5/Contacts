package contacts.phone

import android.content.ContentProviderOperation
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

private const val APP = "contacts.app"
private const val PIN = "1234"
private const val WAIT = 20_000L

// The whole way, with the app as it is published: a tap in the app, and then a look at the contacts of a real Android.
// Only for an empty emulator: every contact on it is deleted.
@RunWith(AndroidJUnit4::class)
class PhoneTest {
    private val phone = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val resolver = InstrumentationRegistry.getInstrumentation().context.contentResolver
    private var hasPin = false

    // Pictures of what went wrong. The workflow fetches them.
    @get:Rule
    val pictures = object : TestWatcher() {
        override fun failed(e: Throwable, description: Description) {
            phone.executeShellCommand("mkdir -p /data/local/tmp/pictures")
            phone.executeShellCommand("screencap -p /data/local/tmp/pictures/${description.methodName}.png")
        }

        // Not in @After: that comes before the picture
        override fun finished(description: Description) {
            if (hasPin) shell("locksettings clear --old $PIN")
            shell("am force-stop $APP")
        }
    }

    @Before
    fun start() {
        // Never on a real phone
        check(shell("getprop ro.kernel.qemu").trim() == "1" || shell("getprop ro.boot.qemu").trim() == "1") { "Only for an emulator" }
        for (permission in listOf("READ_CONTACTS", "WRITE_CONTACTS")) shell("pm grant contacts.phone android.permission.$permission")
        shell("pm clear $APP")
        for (permission in listOf("READ_CONTACTS", "WRITE_CONTACTS")) shell("pm grant $APP android.permission.$permission")
        empty()
    }

    private fun shell(command: String): String = phone.executeShellCommand(command)

    // As a synchronisation does it: gone at once, not only marked
    private fun Uri.forGood() = buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()

    private fun empty() {
        resolver.delete(RawContacts.CONTENT_URI.forGood(), "1", null)
        resolver.delete(Groups.CONTENT_URI.forGood(), "${Groups.SYSTEM_ID} IS NULL", null)
    }

    // As another app adds one
    private fun add(first: String, last: String, vararg numbers: String, note: String? = null, starred: Boolean = false) {
        val all = arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_NAME, null).withValue(RawContacts.ACCOUNT_TYPE, null)
                .withValue(RawContacts.STARRED, if (starred) 1 else 0).build(),
        )
        fun row(mime: String, vararg values: Pair<String, Any>) {
            val row = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, 0).withValue(Data.MIMETYPE, mime)
            for ((column, value) in values) row.withValue(column, value)
            all += row.build()
        }
        row(StructuredName.CONTENT_ITEM_TYPE, StructuredName.GIVEN_NAME to first, StructuredName.FAMILY_NAME to last)
        for (number in numbers) row(Phone.CONTENT_ITEM_TYPE, Phone.NUMBER to number, Phone.TYPE to Phone.TYPE_MOBILE)
        if (note != null) row(Note.CONTENT_ITEM_TYPE, Note.NOTE to note)
        resolver.applyBatch(ContactsContract.AUTHORITY, all)
    }

    private fun texts(uri: Uri, column: String, where: String? = null, vararg args: String): List<String> =
        resolver.query(uri, arrayOf(column), where, args, column)!!.use { generateSequence { if (it.moveToNext()) it.getString(0).orEmpty() else null }.toList() }

    // What Android has
    private fun names() = texts(Contacts.CONTENT_URI, Contacts.DISPLAY_NAME_PRIMARY)
    private fun rows(mime: String) = texts(Data.CONTENT_URI, Data.DATA1, "${Data.MIMETYPE}=?", mime)
    private fun numbers() = rows(Phone.CONTENT_ITEM_TYPE).map { number -> number.filter { it.isDigit() || it == '+' } }.sorted()

    private fun <T> soon(expected: T, found: () -> T) {
        val end = System.currentTimeMillis() + WAIT
        while (found() != expected && System.currentTimeMillis() < end) Thread.sleep(200)
        assertEquals(expected, found())
    }

    // For the message when something isn't there
    private fun screen(): String = phone.findObjects(By.pkg(Pattern.compile(".*"))).mapNotNull {
        try {
            it.text ?: it.contentDescription
        } catch (_: StaleObjectException) {
            null
        }
    }.joinToString(" | ")

    private fun find(what: BySelector): UiObject2 = phone.wait(Until.findObject(what), WAIT) ?: throw AssertionError("Not on the screen: $what. There is: ${screen()}")
    private fun see(text: String) = find(By.text(text))

    // The page can be drawn anew between finding and pressing
    private fun press(what: BySelector) {
        repeat(4) {
            try {
                find(what).click()
                return
            } catch (_: StaleObjectException) {
                Thread.sleep(200)
            }
        }
        find(what).click()
    }

    private fun tap(text: String) = press(By.text(text))
    private fun icon(label: String) = press(By.desc(label))

    // The label is beside the field for Android, so the way is that of a finger: tap, then type where the cursor is
    private fun type(label: String, text: String) = type(By.desc(label), text)

    private fun type(what: BySelector, text: String) {
        press(what)
        find(By.clazz("android.widget.EditText").focused(true)).text = text
        find(By.clazz("android.widget.EditText").text(text))
    }

    private fun menu(entry: String) {
        icon("Menu")
        tap(entry)
    }

    private fun open() {
        shell("am start -W -n $APP/$APP.MainActivity")
        find(By.pkg(APP).text("Contacts"))
    }

    @Test
    fun addAndSearch() {
        open()
        icon("New contact")
        type("First name", "Anna")
        type("Last name", "Virtanen")
        type("Phone", "040 123 4567")
        icon("Save")
        see("Kept in")
        see("040 123 4567")
        soon(listOf("Anna Virtanen")) { names() }
        soon(listOf("0401234567")) { numbers() }
        icon("Back")
        icon("Search")
        type("Search", "virt")
        see("Anna Virtanen")
    }

    // Only what was changed may be written
    @Test
    fun edit() {
        add("Anna", "Virtanen", "040 1", "040 2", note = "Sings")
        open()
        tap("Anna Virtanen")
        icon("Edit")
        type(By.clazz("android.widget.EditText").text("040 2"), "040 9")
        icon("Save")
        see("040 9")
        soon(listOf("0401", "0409")) { numbers() }
        assertEquals(listOf("Sings"), rows(Note.CONTENT_ITEM_TYPE))
        assertEquals(listOf("Anna Virtanen"), names())
    }

    @Test
    fun deleteAndRestore() {
        add("Anna", "Virtanen", "040 1", note = "Sings", starred = true)
        add("Matti", "Korhonen", "050 1")
        open()
        tap("Anna Virtanen")
        menu("Delete")
        see("1 contact deleted")
        soon(listOf("Matti Korhonen")) { names() }
        menu("Bin")
        tap("Anna Virtanen")
        see("040 1")
        tap("Restore")
        soon(listOf("Anna Virtanen", "Matti Korhonen")) { names() }
        assertEquals(listOf("0401", "0501"), numbers())
        assertEquals(listOf("Sings"), rows(Note.CONTENT_ITEM_TYPE))
        assertEquals(listOf("Anna Virtanen"), texts(Contacts.CONTENT_URI, Contacts.DISPLAY_NAME_PRIMARY, "${Contacts.STARRED}=1"))
    }

    private fun hideAnna() {
        tap("Anna Virtanen")
        menu("Hide")
        see("Hide 1 contact?")
        tap("Hide")
        soon(listOf("Matti Korhonen")) { names() }
    }

    @Test
    fun hideAndShow() {
        add("Anna", "Virtanen", "040 1")
        add("Matti", "Korhonen", "050 1")
        open()
        hideAnna()
        menu("Hidden contacts")
        tap("Anna Virtanen")
        see("Only in this app")
        menu("Show again")
        soon(listOf("Anna Virtanen", "Matti Korhonen")) { names() }
        assertEquals(listOf("0401", "0501"), numbers())
    }

    // With the question of Android itself
    @Test
    fun lock() {
        add("Anna", "Virtanen", "040 1")
        add("Matti", "Korhonen", "050 1")
        shell("locksettings set-pin $PIN")
        hasPin = true
        open()
        hideAnna()
        menu("Hidden contacts")
        find(By.text("Unlock hidden contacts"))
        assertEquals(null, phone.findObject(By.text("Anna Virtanen")))
        find(By.clazz("android.widget.EditText"))
        shell("input text $PIN")
        shell("input keyevent ENTER")
        see("Anna Virtanen")
    }

    @Test
    fun groups() {
        add("Anna", "Virtanen", "040 1")
        add("Matti", "Korhonen", "050 1")
        open()
        tap("Groups")
        see("No groups yet")
        icon("New group")
        type("Name of the group", "Choir")
        tap("Create")
        see("Nobody in this group")
        tap("Add contacts")
        tap("Anna Virtanen")
        icon("Add to Choir")
        soon(1) { rows(GroupMembership.CONTENT_ITEM_TYPE).size }
        assertEquals(listOf("Choir"), texts(Groups.CONTENT_URI, Groups.TITLE, "${Groups.DELETED}=0 AND ${Groups.SYSTEM_ID} IS NULL"))
        see("Anna Virtanen")
        menu("Delete group")
        soon(0) { rows(GroupMembership.CONTENT_ITEM_TYPE).size }
        assertEquals(2, names().size)
    }

    @Test
    fun joinAndUndo() {
        add("Anna", "Virtanen", "040 1")
        add("Anna", "Virtanen", "040 2")
        soon(2) { names().size }
        open()
        menu("Clean up")
        icon("Join Anna Virtanen and Anna Virtanen")
        soon(1) { names().size }
        tap("Undo")
        soon(2) { names().size }
        assertEquals(listOf("0401", "0402"), numbers())
    }

    // The SIM card of the emulator is American
    @Test
    fun countryCode() {
        add("Anna", "Virtanen", "(650) 253-0000", "911")
        open()
        menu("Clean up")
        tap("No country code")
        see("Change 1 number?")
        tap("Change")
        soon(listOf("+16502530000", "911")) { numbers() }
        tap("Undo")
        soon(listOf("6502530000", "911")) { numbers() }
    }

    // Through Android's own file chooser, both ways
    @Test
    fun exportAndImport() {
        add("Anna", "Virtanen", "040 1", "040 2", note = "Line one\nLine two; with, signs")
        add("Örjan", "Åkesson", "050 1", starred = true)
        val before = Triple(names(), numbers(), rows(Note.CONTENT_ITEM_TYPE))
        open()
        see("Anna Virtanen")
        menu("Export")
        press(By.text(Pattern.compile("save", Pattern.CASE_INSENSITIVE)).clickable(true))
        see("2 contacts exported")
        empty()
        see("No contacts yet")
        menu("Import")
        press(By.text(Pattern.compile("contacts-.*vcf")))
        see("Import 2 contacts?")
        // The title of the page has the same word
        phone.findObjects(By.text("Import")).maxBy { it.visibleBounds.top }.click()
        soon(before) { Triple(names(), numbers(), rows(Note.CONTENT_ITEM_TYPE)) }
        assertEquals(1, texts(Contacts.CONTENT_URI, Contacts.DISPLAY_NAME_PRIMARY, "${Contacts.STARRED}=1").size)
    }

    // "Create new contact" in the phone app
    @Test
    fun addFromAnotherApp() {
        shell("am start -W -a android.intent.action.INSERT -t vnd.android.cursor.dir/contact -n $APP/$APP.OutsideActivity --es name Olli --es phone 0451")
        find(By.clazz("android.widget.EditText").text("Olli"))
        assertEquals(0, names().size)
        icon("Save")
        soon(listOf("Olli")) { names() }
        assertEquals(listOf("0451"), numbers())
    }
}
