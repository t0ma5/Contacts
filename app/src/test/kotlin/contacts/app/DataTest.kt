package contacts.app

import android.app.Application
import android.content.SyncAdapterType
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.test.core.app.ApplicationProvider
import contacts.app.data.Card
import contacts.app.data.ChangedMeanwhileException
import contacts.app.data.Day
import contacts.app.data.FAMILY
import contacts.app.data.Field
import contacts.app.data.GIVEN
import contacts.app.data.KEEP_BACKUPS
import contacts.app.data.Kind
import contacts.app.data.PhotoChange
import contacts.app.data.Place
import contacts.app.data.Stored
import contacts.app.data.addContact
import contacts.app.data.arrange
import contacts.app.data.contactWith
import contacts.app.data.editable
import contacts.app.data.readCards
import contacts.app.data.readPeople
import contacts.app.data.readPhoto
import contacts.app.data.removeContact
import contacts.app.data.saveContact
import contacts.app.data.search
import contacts.app.data.star
import contacts.app.data.tooOld
import contacts.app.data.visible
import contacts.app.ui.Draft
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class DataTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val resolver = context.contentResolver
    private lateinit var fake: FakeContacts
    private val language = Locale.getDefault()

    @Before
    fun start() {
        fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
        // An app like WhatsApp: its contacts can't be changed
        ShadowContentResolver.setSyncAdapterTypes(arrayOf(SyncAdapterType(ContactsContract.AUTHORITY, "test.chat", true, false)))
    }

    @After
    fun end() {
        Locale.setDefault(language)
        ShadowContentResolver.setSyncAdapterTypes(emptyArray())
    }

    private fun read(id: Long): Card = readCards(context, listOf(id)).single()

    private fun save(card: Card?, photo: PhotoChange = PhotoChange.Keep, force: Boolean = false, change: (List<Field>) -> List<Field>): Long {
        val before = card?.editable().orEmpty()
        return saveContact(context, card, before, change(before), photo, force)
    }

    private fun name(first: String, last: String) = Field(Kind.NAME, listOf("", first, "", last, ""))

    @Test
    fun newContact() {
        val jpeg = byteArrayOf(1, 2, 3)
        val id = save(null, PhotoChange.New(jpeg)) { listOf(name("Anna", "Virtanen"), Field(Kind.PHONE, listOf("040 1")), Field.empty(Kind.EMAIL)) }
        val card = read(id)
        assertEquals("Anna Virtanen", card.name)
        assertEquals("040 1", card.of(Kind.PHONE).single().value)
        assertTrue(card.of(Kind.EMAIL).isEmpty())
        assertArrayEquals(jpeg, readPhoto(resolver, id))
    }

    // The app once asked for a column that Android has but doesn't tell. The tests didn't notice, the phone did.
    @Test
    fun pretendContactsAreAsStrictAsAndroid() {
        val refused = arrayOf(ContactsContract.RawContacts.RAW_CONTACT_IS_READ_ONLY)
        assertThrows(IllegalArgumentException::class.java) { resolver.query(ContactsContract.RawContacts.CONTENT_URI, refused, null, null, null) }
    }

    @Test
    fun onlyWhatChangedIsWritten() {
        val id = fake.add("Anna", "Virtanen", "1", "2")
        // Something this app doesn't know
        val foreign = fake.row(id, "vnd.android.cursor.item/other.app", "data1" to "keep")
        val before = read(id)
        save(before) { fields -> fields.map { if (it.value == "1") it.copy(values = listOf("100")) else it } }
        val after = read(id)
        assertEquals(setOf("100", "2"), after.of(Kind.PHONE).map { it.value }.toSet())
        assertEquals(before.fields.map { it.id }, after.fields.map { it.id })
        assertEquals(1, fake.count("rows", "_id = $foreign AND data1 = 'keep'"))
        // Nothing to do: nothing is touched
        val version = after.entries.single().version
        save(after) { it }
        assertEquals(version, read(id).entries.single().version)
    }

    @Test
    fun removingAndAdding() {
        val id = fake.add("Anna", "Virtanen", "1", "2")
        save(read(id)) { fields -> fields.filter { it.value != "1" } + Field(Kind.EMAIL, listOf("a@example.com"), Email.TYPE_WORK) }
        val card = read(id)
        assertEquals(listOf("2"), card.of(Kind.PHONE).map { it.value })
        assertEquals(Email.TYPE_WORK, card.of(Kind.EMAIL).single().type)
    }

    // The same number in two accounts is shown once and changed in both
    @Test
    fun twins() {
        val id = fake.add("Anna", "Virtanen", "1", account = "one")
        fake.add("Anna", "Virtanen", "1", account = "two", with = id)
        val card = read(id)
        assertEquals(1, card.visible().count { it.kind == Kind.PHONE })
        assertEquals(1, card.editable().count { it.kind == Kind.PHONE })
        save(card) { fields -> fields.map { if (it.kind == Kind.PHONE) it.copy(values = listOf("9")) else it } }
        assertEquals(2, fake.count("rows", "mimetype = '${Phone.CONTENT_ITEM_TYPE}' AND data1 = '9'"))
    }

    @Test
    fun changedByAnotherApp() {
        val id = fake.add("Anna", "Virtanen", "1")
        val card = read(id)
        fake.update(ContactsContract.Data.CONTENT_URI, android.content.ContentValues().apply { put("data3", "Korhonen") }, "data2 = ?", arrayOf("Anna"))
        val change: (List<Field>) -> List<Field> = { fields -> fields.map { if (it.value == "1") it.copy(values = listOf("5")) else it } }
        assertThrows(ChangedMeanwhileException::class.java) { save(card, change = change) }
        assertEquals("1", read(id).of(Kind.PHONE).single().value)
        save(card, force = true, change = change)
        assertEquals("5", read(id).of(Kind.PHONE).single().value)
        assertEquals("Korhonen", read(id).of(Kind.NAME).single().values[FAMILY])
    }

    // It was deleted while it was edited: what was typed becomes a new contact
    @Test
    fun goneMeanwhile() {
        val id = fake.add("Anna", "Virtanen", "1")
        val card = read(id)
        assertTrue(removeContact(resolver, listOf(id)))
        val new = save(card, force = true) { it }
        assertEquals("Anna Virtanen", read(new).name)
        assertEquals("1", read(new).of(Kind.PHONE).single().value)
    }

    @Test
    fun contactsOfOtherAppsStayAsTheyAre() {
        val id = fake.add("Anna", "Chat", "1", account = "chat")
        val card = read(id)
        assertFalse(card.entries.single().canEdit)
        assertEquals(listOf(Kind.NAME), card.editable().map { it.kind })
        save(card) { it + Field(Kind.NOTE, listOf("Mine")) }
        val after = read(id)
        assertEquals(2, after.entries.size)
        assertEquals("Mine", after.of(Kind.NOTE).single().value)
        assertEquals(1, fake.count("rows", "raw_contact_id = $id AND data1 = '1'"))
    }

    @Test
    fun phoneIsRefused() {
        fake.refusesPhone = true
        assertThrows(IllegalArgumentException::class.java) { addContact(context, Place(null, false), listOf(name("A", "B")), null) }
        assertEquals(0, fake.count("raw_contacts"))
    }

    @Test
    fun starAndDelete() {
        val id = fake.add("Anna", "Virtanen", "1")
        assertTrue(star(resolver, id, true))
        assertTrue(readPeople(resolver).single().starred)
        assertEquals(listOf(id), readPeople(resolver).single().entries)
        assertTrue(removeContact(resolver, listOf(id)))
        assertTrue(readPeople(resolver).isEmpty())
        // Already gone is fine too
        assertTrue(removeContact(resolver, listOf(id)))
        // Without knowing what it is made of nothing is deleted
        assertFalse(removeContact(resolver, emptyList()))
    }

    // Two people with the same name. The first one goes away before "Undo" is over: the second one must stay.
    @Test
    fun namesakeStays() {
        val first = fake.add("Anna", "Virtanen", "1")
        val second = fake.add("Anna", "Virtanen", "2")
        assertTrue(removeContact(resolver, listOf(first)))
        assertTrue(removeContact(resolver, listOf(first)))
        assertEquals(listOf(second), readPeople(resolver).map { it.id })
        assertNull(contactWith(resolver, listOf(first)))
    }

    // What another app joined to it meanwhile is not deleted with it
    @Test
    fun joinedMeanwhile() {
        val first = fake.add("Anna", "Virtanen", "1", account = "one")
        fake.add("Anna", "Virtanen", "2", account = "two", with = first)
        assertTrue(removeContact(resolver, listOf(first)))
        assertEquals(listOf("2"), readPeople(resolver).single().numbers)
    }

    // Another app deleted a field that the user didn't touch: it stays deleted
    @Test
    fun deletedFieldStaysAway() {
        val id = fake.add("Anna", "Virtanen", "1", "2")
        val card = read(id)
        fake.db.execSQL("DELETE FROM rows WHERE data1 = '1'")
        save(card, force = true) { fields -> fields.map { if (it.value == "2") it.copy(values = listOf("20")) else it } }
        assertEquals(listOf("20"), read(id).of(Kind.PHONE).map { it.value })
    }

    @Test
    fun orderAndLetters() {
        Locale.setDefault(Locale.forLanguageTag("fi-FI"))
        for ((first, last) in listOf("Örjan" to "A", "Zoe" to "B", "anna" to "C", "Émile" to "D")) fake.add(first, last)
        fake.add("123", "Taxi")
        val rows = arrange(readPeople(resolver), byLast = false)
        assertEquals(listOf("anna C", "Émile D", "Zoe B", "Örjan A", "123 Taxi"), rows.map { it.person.name })
        assertEquals(listOf("A", "E", "Z", "Ö", "#"), rows.map { it.letter })
        assertEquals("Örjan A", arrange(readPeople(resolver), byLast = true).first().person.name)
    }

    @Test
    fun searching() {
        val id = fake.add("Émile", "Zola", "+358 40 123 4567")
        fake.row(id, Email.CONTENT_ITEM_TYPE, "data1" to "writer@example.com")
        fake.add("Anna", "Virtanen", "09 555")
        val rows = arrange(readPeople(resolver), false)
        for (words in listOf("emile", "zola em", "0401234", "040 123", "WRITER")) assertEquals(words, listOf(id), search(rows, words).map { it.person.id })
        assertTrue(search(rows, "emile virtanen").isEmpty())
        assertEquals(2, search(rows, " ").size)
    }

    @Test
    fun manyAreFast() {
        fake.db.beginTransaction()
        repeat(5_000) { fake.add("First$it", "Last${it % 700}", "040$it") }
        fake.db.setTransactionSuccessful()
        fake.db.endTransaction()
        val begin = System.nanoTime()
        val rows = arrange(readPeople(resolver), false)
        assertEquals(5_000, rows.size)
        assertEquals(1, search(rows, "first4999").size)
        // Far more than it needs. It fails only if something is read once for each contact.
        assertTrue(System.nanoTime() - begin < 20_000_000_000)
    }

    @Test
    fun dates() {
        assertEquals("1980-11-21", Day.parse("19801121").toString())
        assertEquals("--02-29", Day.parse("--02-29").toString())
        assertEquals("1980-11-21", Day.parse("1980-11-21T10:00:00Z").toString())
        assertNull(Day.parse("2001-02-29"))
        assertNull(Day.parse("spring"))
        assertEquals("21 November", Day.parse("--11-21")!!.inWords())
    }

    @Test
    fun draftKnowsWhatChanged() {
        val id = fake.add("Anna", "Virtanen", "1")
        fake.row(id, ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE, "data1" to "1980-11-21", "data2" to "3")
        val draft = Draft.of(read(id))
        assertFalse(draft.isChanged)
        val date = draft.lines.single { it.isDate }
        draft.change(date.copy(parts = listOf("31", "2", "")))
        assertTrue(draft.lines.any { it.isWrong })
        draft.change(date.copy(parts = listOf("22", "11", "")))
        assertTrue(draft.isChanged)
        assertEquals("--11-22", draft.fields.single { it.kind == Kind.DATE }.value)
        assertFalse(Draft.of(null).isChanged)
        assertEquals("Anna", draft.fields.first().values[GIVEN])
    }

    @Test
    fun oldBackups() {
        val ours = (10..21).map { "contacts-backup-2026-01-$it-120000.vcf" } + "contacts-backup-2026-01-22-120000 (1).vcf"
        val others = listOf("contacts-2026-01-01.vcf", "contacts-backup-2026-01-01-120000.vcf.txt", "photo.jpg")
        val all = (ours + others).shuffled().map { Stored(it, "id $it") }
        assertEquals(ours.take(13 - KEEP_BACKUPS).toSet(), tooOld(all, Stored("contacts-backup-2026-01-22-120000.vcf", "new id")).map { it.name }.toSet())
        // The clock was set back: the newest file has the oldest name and stays
        assertEquals(ours.subList(1, 13 - KEEP_BACKUPS).toSet(), tooOld(all, Stored("other name", "id " + ours.first())).map { it.name }.toSet())
    }
}
