package contacts.app

import android.app.Application
import android.content.Intent
import android.content.SyncAdapterType
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import androidx.test.core.app.ApplicationProvider
import contacts.app.data.Home
import contacts.app.data.NumberChange
import contacts.app.data.Request
import contacts.app.data.changeNumbers
import contacts.app.data.contactFor
import contacts.app.data.findLocal
import contacts.app.data.plainNumber
import contacts.app.data.readPeople
import contacts.app.data.requestOf
import contacts.app.data.withCountry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

// Icons on the home screen, and numbers without the code of a country
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "xhdpi")
class HomeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val resolver = context.contentResolver
    private val manager = context.getSystemService(ShortcutManager::class.java)
    private lateinit var fake: FakeContacts
    private lateinit var home: Home

    @Before
    fun start() {
        fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
        ShadowContentResolver.setSyncAdapterTypes(arrayOf(SyncAdapterType(ContactsContract.AUTHORITY, "test.chat", true, false)))
        home = Home(context)
    }

    @After
    fun end() = ShadowContentResolver.setSyncAdapterTypes(emptyArray())

    private fun icon(): ShortcutInfo = manager.pinnedShortcuts.single()
    private fun refresh() = runBlocking { home.refresh(readPeople(resolver)) }
    private fun pin(number: String?) = assertTrue(runBlocking { home.pin(readPeople(resolver).first(), number) })
    private fun name(first: String) = fake.db.execSQL("UPDATE rows SET data2 = '$first' WHERE mimetype = '${StructuredName.CONTENT_ITEM_TYPE}'")

    @Test
    fun opensTheContact() {
        val anna = fake.add("Anna", "Virtanen", "040 1")
        pin(null)
        assertEquals("Anna Virtanen", icon().shortLabel)
        val request = requestOf(context, icon().intent!!)
        assertTrue(request is Request.Show)
        assertEquals(anna, contactFor(resolver, request!!)!!.first)
    }

    @Test
    fun followsTheContact() {
        val anna = fake.add("Anna", "Virtanen", "040 123 4567")
        pin("040 123 4567")
        assertEquals(Intent.ACTION_DIAL, icon().intent!!.action)
        name("Hanna")
        fake.db.execSQL("UPDATE rows SET data1 = '+358 40 1234567' WHERE mimetype = '${Phone.CONTENT_ITEM_TYPE}'")
        refresh()
        assertEquals("Hanna Virtanen", icon().shortLabel)
        assertEquals("Call Hanna Virtanen", icon().longLabel)
        assertEquals("+358 40 1234567", icon().intent!!.data!!.schemeSpecificPart)

        // The number is gone: it must not be called any more
        fake.db.execSQL("DELETE FROM rows WHERE mimetype = '${Phone.CONTENT_ITEM_TYPE}'")
        fake.row(anna, Phone.CONTENT_ITEM_TYPE, "data1" to "050 765 4321", "data2" to "2")
        refresh()
        assertEquals("Contact", icon().shortLabel)
        assertEquals(Intent.ACTION_MAIN, icon().intent!!.action)
    }

    // Numbers of small countries are shorter
    @Test
    fun followsAShortNumber() {
        fake.add("Kari", "Nord", "22 12 34 56")
        pin("22 12 34 56")
        for (number in listOf("+47 22 12 34 56", "22 12 34 56")) {
            fake.db.execSQL("UPDATE rows SET data1 = '$number' WHERE mimetype = '${Phone.CONTENT_ITEM_TYPE}'")
            refresh()
            assertEquals("Kari Nord", icon().shortLabel)
            assertEquals(number, icon().intent!!.data!!.schemeSpecificPart)
        }
    }

    // Hidden or deleted: the home screen must not go on telling the name
    @Test
    fun losesTheNameWithTheContact() {
        fake.add("Anna", "Virtanen", "040 1")
        val people = readPeople(resolver)
        pin(null)
        refresh()
        fake.db.execSQL("DELETE FROM rows")
        fake.db.execSQL("DELETE FROM raw_contacts")
        refresh()
        assertEquals("Contact", icon().shortLabel)
        assertEquals("Contact", icon().longLabel)
        assertEquals(Intent.ACTION_MAIN, icon().intent!!.action)
        // It is back
        runBlocking { home.refresh(people) }
        assertEquals("Anna Virtanen", icon().shortLabel)
        assertEquals(Intent.ACTION_VIEW, icon().intent!!.action)
    }

    // The app of the home screen can read what is in an icon
    @Test
    fun tellsNothingMore() {
        fake.add("Anna", "Virtanen", "040 1")
        pin("040 1")
        assertNull(icon().extras)
    }

    @Test
    fun pictures() {
        val photo = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF557799.toInt()) }
        val all = listOf(home.picture("Anna", null, false), home.picture("Anna", null, true), home.picture("Anna", photo, true))
        val sheet = Bitmap.createBitmap(all.sumOf { it.width }, all[0].height, Bitmap.Config.ARGB_8888)
        all.forEachIndexed { i, one -> android.graphics.Canvas(sheet).drawBitmap(one, (i * one.width).toFloat(), 0f, null) }
        val file = File(System.getProperty("screenshots")!!, "icons-home.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // The letter, and nothing in the corner
        assertTrue((0 until all[0].width).any { x -> all[0].getPixel(x, all[0].height / 2) == 0xFFE6E6E6.toInt() })
        assertEquals(0xFF111111.toInt(), all[0].getPixel(2, 2))
    }

    @Test
    fun codeOfTheCountry() {
        assertEquals("+358401234567", plainNumber(withCountry("040 123 4567", "FI")!!))
        assertEquals("+12125550142", plainNumber(withCountry("(212) 555-0142", "US")!!))
        // It has one
        assertNull(withCountry("+358 40 123 4567", "FI"))
        assertNull(withCountry("00358 40 123 4567", "FI"))
        // Not for people, not whole, or for a machine
        for (number in listOf("112", "*100#", "040 1", "040 123 4567,,12", "", "Anna")) assertNull(number, withCountry(number, "FI"))
    }

    private fun numbers() = readPeople(resolver).associate { it.name to it.numbers }

    @Test
    fun changedAndBack() {
        fake.add("Anna", "Virtanen", "040 123 4567", "112")
        val ben = fake.add("Ben", "Berg", "050 765 4321")
        // Only that app may change it
        fake.add("Ben", "Berg", "050 765 4321", account = "chat", with = ben)
        val before = numbers()
        val found = findLocal(context, readPeople(resolver), "FI")
        assertEquals(listOf("Anna Virtanen", "Ben Berg"), found.map { it.person.name })
        assertEquals(1, found[1].changes.size)

        val done = changeNumbers(resolver, found.flatMap { it.changes })
        assertEquals(2, done.size)
        assertEquals(listOf("+358401234567", "112"), numbers().getValue("Anna Virtanen").map(::plainNumber))
        assertEquals(1, fake.count("rows", "data1 = '050 765 4321'"))
        assertTrue(findLocal(context, readPeople(resolver), "FI").isEmpty())

        assertEquals(2, changeNumbers(resolver, done.map { NumberChange(it.row, it.to, it.from) }).size)
        assertEquals(before, numbers())
    }

    // Another app was faster: its number stays
    @Test
    fun onlyWhatWasShown() {
        fake.add("Anna", "Virtanen", "040 123 4567")
        val found = findLocal(context, readPeople(resolver), "FI")
        fake.db.execSQL("UPDATE rows SET data1 = '050 1' WHERE mimetype = '${Phone.CONTENT_ITEM_TYPE}'")
        assertTrue(changeNumbers(resolver, found.flatMap { it.changes }).isEmpty())
        assertEquals(listOf("050 1"), numbers().values.single())
    }

    // Android refuses more than 500 changes at once
    @Test
    fun veryManyNumbers() {
        for (i in 1..900) fake.add("Name$i", "Test", "040 1234${100 + i % 900}")
        val found = findLocal(context, readPeople(resolver), "FI")
        assertEquals(900, found.size)
        assertEquals(900, changeNumbers(resolver, found.flatMap { it.changes }).size)
    }
}
