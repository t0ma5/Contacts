package contacts.app

import android.accounts.Account
import android.app.Application
import android.content.SyncAdapterType
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import androidx.test.core.app.ApplicationProvider
import contacts.app.data.BIN_DAYS
import contacts.app.data.Card
import contacts.app.data.ContactGroup
import contacts.app.data.Field
import contacts.app.data.Keeping
import contacts.app.data.Kind
import contacts.app.data.PhotoChange
import contacts.app.data.Place
import contacts.app.data.Settings
import contacts.app.data.addContact
import contacts.app.data.addGroup
import contacts.app.data.addToGroup
import contacts.app.data.contactWith
import contacts.app.data.daysLeft
import contacts.app.data.editable
import contacts.app.data.readCards
import contacts.app.data.readGroups
import contacts.app.data.readPeople
import contacts.app.data.readPhoto
import contacts.app.data.removeGroup
import contacts.app.data.renameGroup
import contacts.app.data.star
import contacts.app.data.takeOut
import contacts.app.data.undoRemove
import java.io.File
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

private const val DAY = 24 * 60 * 60 * 1000L

// The bin, hidden contacts and groups
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class KeepingTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val resolver = context.contentResolver
    private lateinit var fake: FakeContacts
    private lateinit var keeping: Keeping

    @Before
    fun start() {
        fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
        ShadowContentResolver.setSyncAdapterTypes(
            arrayOf(
                // Like Google, and like WhatsApp
                SyncAdapterType(ContactsContract.AUTHORITY, "test.cloud", true, true),
                SyncAdapterType(ContactsContract.AUTHORITY, "test.chat", true, false),
            ),
        )
        keeping = Keeping(context, Settings(context))
    }

    @After
    fun end() = ShadowContentResolver.setSyncAdapterTypes(emptyArray())

    private fun all(): List<Card> = readCards(context)

    // What is in it, no matter where it is saved
    private fun Card.content() = fields.map { it.copy(id = 0, entry = 0) }.toSet()

    @Test
    fun binKeepsEverything() {
        val group = fake.db.compileStatement("INSERT INTO groups (title) VALUES ('Choir')").executeInsert()
        val fields = listOf(
            Field(Kind.NAME, listOf("Dr.", "Anna", "Maria", "Virtanen", "")),
            Field(Kind.PHONE, listOf("040 1"), Phone.TYPE_WORK),
            Field(Kind.PHONE, listOf("040 2"), Phone.TYPE_CUSTOM, "Boat", first = true),
            Field(Kind.EMAIL, listOf("anna@example.com"), 1),
            Field(Kind.NOTE, listOf("Line one\nLine two; with, signs \\")),
        )
        val photo = byteArrayOf(-1, -40, 1, 2, 3)
        val entry = addContact(context, Place(null, false), fields, photo, starred = true, groups = listOf(group))
        assertTrue(keeping.throwAway(listOf(entry)))
        assertEquals(0, fake.count("raw_contacts"))
        val kept = keeping.bin.all().single()
        assertEquals("Dr. Anna Maria Virtanen", kept.card.name)
        assertEquals(BIN_DAYS, daysLeft(kept.id))

        assertTrue(keeping.restore(kept.id))
        val back = all().single()
        assertEquals(fields.toSet(), back.content())
        assertEquals(listOf("Choir"), back.groups)
        assertTrue(back.starred)
        assertArrayEquals(photo, readPhoto(resolver, back.id))
        assertTrue(keeping.bin.all().isEmpty())
        // A second press on the same row
        assertFalse(keeping.restore(kept.id))
        assertEquals(1, all().size)
        // Neither the contact nor its photo is left behind
        assertTrue(File(context.filesDir, "bin").list().orEmpty().isEmpty())
    }

    @Test
    fun aContactWithoutANameStaysWithoutOne() {
        for (row in listOf(Phone.CONTENT_ITEM_TYPE to "040 123 4567", Email.CONTENT_ITEM_TYPE to "a@example.com", Note.CONTENT_ITEM_TYPE to "Only a note")) {
            val id = fake.add("", "")
            fake.db.execSQL("DELETE FROM rows WHERE mimetype = '${StructuredName.CONTENT_ITEM_TYPE}'")
            fake.row(id, row.first, "data1" to row.second, "data2" to "1")
            assertTrue(keeping.throwAway(listOf(id)))
            assertTrue(keeping.restore(keeping.bin.all().single().id))
            val back = all().single()
            assertTrue("$row", back.of(Kind.NAME).isEmpty())
            assertEquals(row.second, back.fields.single().value)
            fake.db.execSQL("DELETE FROM rows")
            fake.db.execSQL("DELETE FROM raw_contacts")
        }
    }

    private fun accounts() = readCards(context).associate { it.name to it.home?.account }

    @Test
    fun backToTheAccountItCameFrom() {
        fake.add("Anna", "Cloud", "1", account = "cloud")
        val gone = fake.add("Ben", "Cloud", "2", account = "cloud")
        assertTrue(keeping.throwAway(listOf(gone)))
        assertTrue(keeping.restore(keeping.bin.all().single().id))
        val cloud = Account("cloud", "test.cloud")
        assertEquals(mapOf("Anna Cloud" to cloud, "Ben Cloud" to cloud), accounts())
        // Android removes what is in an account that isn't on the phone. So then it goes where new contacts go.
        for (card in all()) assertTrue(keeping.throwAway(card.entries.map { it.id }))
        assertTrue(keeping.restore(keeping.bin.all().first { it.card.name == "Ben Cloud" }.id))
        assertEquals(mapOf("Ben Cloud" to null), accounts())
    }

    @Test
    fun thirtyDays() {
        val anna = fake.add("Anna", "Virtanen", "1")
        assertTrue(keeping.throwAway(listOf(anna)))
        val id = keeping.bin.all().single().id
        assertEquals(1, daysLeft(id, id + 29 * DAY))
        keeping.tidy(id + 29 * DAY)
        assertEquals(1, keeping.bin.all().size)
        keeping.tidy(id + 30 * DAY + 1)
        assertTrue(keeping.bin.all().isEmpty())
        assertEquals(0, daysLeft(id, id + 40 * DAY))
    }

    // If Android refuses, the contact must not be in both places
    @Test
    fun whatIsNotRemovedIsNotInTheBin() {
        val anna = fake.add("Anna", "Virtanen", "1")
        fake.refusesDelete = true
        assertFalse(keeping.throwAway(listOf(anna)))
        assertFalse(keeping.hide(listOf(anna)))
        assertEquals(1, all().size)
        assertTrue(keeping.bin.all().isEmpty() && keeping.hidden.all().isEmpty())
        fake.refusesDelete = false
        // Gone already is fine too, and nothing is made of it
        assertTrue(keeping.throwAway(listOf(99)))
        assertTrue(keeping.bin.all().isEmpty())
    }

    // What another app joined to it meanwhile stays, and what it separated goes with it
    @Test
    fun changedByAnotherAppMeanwhile() {
        val anna = fake.add("Anna", "Virtanen", "1", account = "one")
        fake.add("Anna", "Virtanen", "2", account = "two", with = anna)
        assertTrue(keeping.throwAway(listOf(anna)))
        assertEquals(listOf("2"), readPeople(resolver).single().numbers)
        assertEquals(listOf("1"), keeping.bin.all().single().card.of(Kind.PHONE).map { it.value })

        val ben = fake.add("Ben", "Berg", "3")
        val alsoBen = fake.add("Ben", "Berg", "4")
        assertTrue(keeping.throwAway(listOf(ben, alsoBen)))
        assertEquals(setOf("3", "4"), keeping.bin.all().last().card.of(Kind.PHONE).map { it.value }.toSet())
    }

    @Test
    fun aBrokenFileDoesNotStopTheOthers() {
        assertTrue(keeping.throwAway(listOf(fake.add("Anna", "Virtanen", "1"))))
        File(File(context.filesDir, "bin"), "5.vcf").writeText("nothing of use")
        assertEquals(listOf("Anna Virtanen"), keeping.bin.all().map { it.card.name })
    }

    @Test
    fun hiddenAndShown() {
        val anna = fake.add("Anna", "Virtanen", "040 1")
        assertTrue(star(resolver, anna, true))
        assertTrue(keeping.hide(listOf(anna)))
        assertTrue(all().isEmpty())
        val id = keeping.hidden.all().single().id

        val card = keeping.hidden.get(id)!!.card
        val changed = card.fields.map { if (it.kind == Kind.PHONE) it.copy(values = listOf("040 9")) else it }
        assertEquals(id, keeping.save(id, changed, PhotoChange.New(byteArrayOf(1, 2))))
        // Nothing said about the photo: it stays
        keeping.save(id, changed, PhotoChange.Keep)
        val now = keeping.hidden.get(id)!!
        assertEquals("040 9", now.card.of(Kind.PHONE).single().value)
        assertTrue(now.card.starred)
        assertArrayEquals(byteArrayOf(1, 2), now.photo!!.readBytes())
        keeping.save(id, changed, PhotoChange.Remove)
        assertNull(keeping.hidden.get(id)!!.photo)

        // A deleted one comes back as a hidden one, not for all apps
        val inBin = keeping.throwAwayHidden(id)!!
        assertTrue(keeping.hidden.all().isEmpty())
        assertTrue(keeping.restore(inBin))
        assertTrue(all().isEmpty())

        assertTrue(keeping.show(keeping.hidden.all().single().id))
        assertTrue(keeping.hidden.all().isEmpty())
        assertEquals("040 9", all().single().of(Kind.PHONE).single().value)
        assertTrue(all().single().starred)
    }

    // If it can't go back to Android, it must still be here
    @Test
    fun notLostIfAndroidRefusesIt() {
        assertTrue(keeping.hide(listOf(fake.add("Anna", "Virtanen", "040 1"))))
        fake.refusesPhone = true
        assertThrows(RuntimeException::class.java) { keeping.show(keeping.hidden.all().single().id) }
        assertEquals(1, keeping.hidden.all().size)
        assertTrue(all().isEmpty())
    }

    @Test
    fun severalAtTheSameMoment() {
        for (i in 1..20) assertTrue(keeping.throwAway(listOf(fake.add("Name$i", "Test", "$i"))))
        assertEquals(20, keeping.bin.all().map { it.id }.toSet().size)
    }

    @Test
    fun aSecondCompanyIsNotLost() {
        val anna = fake.add("Anna", "Virtanen", "1")
        for (company in listOf("One", "Two")) fake.row(anna, Organization.CONTENT_ITEM_TYPE, "data1" to company)
        assertTrue(keeping.hide(listOf(anna)))
        val id = keeping.hidden.all().single().id
        fun companies() = keeping.hidden.get(id)!!.card.of(Kind.WORK).map { it.value }.toSet()
        assertEquals(setOf("One", "Two"), companies())
        // The editor shows the first one only
        val shown = keeping.hidden.get(id)!!.card.editable()
        val first = shown.single { it.kind == Kind.WORK }.value
        keeping.save(id, shown.map { if (it.kind == Kind.WORK) it.copy(values = listOf("New", "", "")) else it }, PhotoChange.Keep)
        assertEquals(setOf("One", "Two") - first + "New", companies())
    }

    @Test
    fun pressedTwice() {
        assertTrue(keeping.throwAway(listOf(fake.add("Anna", "Virtanen", "1"))))
        val id = keeping.bin.all().single().id
        val threads = List(4) { Thread { keeping.restore(id) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, all().size)
    }

    // Android 16 while new contacts go to an online account
    @Test
    fun noNewGroupOnThePhone() {
        val anna = fake.add("Anna", "Phone", "1")
        val ben = fake.add("Ben", "Cloud", "2", account = "cloud")
        fake.refusesPhone = true
        val done = addToGroup(context, "Choir", listOf(listOf(anna), listOf(ben)))
        assertEquals(1, done.refused)
        assertEquals(listOf(ben), done.added.map { it.entry })
        assertEquals(setOf(ben), group("Choir").members)
    }

    private fun group(title: String): ContactGroup = readGroups(context).single { it.title == title }

    // Android has a group for each account. Here they are one.
    @Test
    fun oneGroupInSeveralAccounts() {
        val anna = fake.add("Anna", "Phone", "1")
        val ben = fake.add("Ben", "Cloud", "2", account = "cloud")
        val chat = fake.add("Carla", "Chat", "3", account = "chat")
        addGroup(context, " Choir ")
        assertEquals(1, fake.count("groups"))
        val done = addToGroup(context, "Choir", listOf(listOf(anna), listOf(ben), listOf(chat)))
        assertEquals(1, done.refused)
        assertEquals(2, fake.count("groups", "title = 'Choir'"))
        assertEquals(setOf(anna, ben), group("Choir").members)
        // Not twice
        assertEquals(0, addToGroup(context, "Choir", listOf(listOf(anna), listOf(ben))).added.size)
        assertEquals(2, fake.count("rows", "mimetype = '${GroupMembership.CONTENT_ITEM_TYPE}'"))

        renameGroup(context, group("Choir"), "Band")
        assertEquals(2, fake.count("groups", "title = 'Band'"))
        assertEquals(setOf(anna, ben), group("Band").members)

        assertEquals(1, takeOut(context, group("Band"), listOf(anna)).size)
        assertEquals(setOf(ben), group("Band").members)

        val removed = removeGroup(context, group("Band"))
        assertTrue(readGroups(context).isEmpty())
        assertEquals(3, all().size)
        undoRemove(context, removed)
        assertEquals(setOf(ben), group("Band").members)
        // Also the one that nobody was in
        assertEquals(2, group("Band").parts.size)
    }

    @Test
    fun groupsOfOthers() {
        fake.db.execSQL("INSERT INTO groups (title, system_id) VALUES ('My Contacts', 'Contacts')")
        fake.db.execSQL("INSERT INTO groups (title, group_is_read_only) VALUES ('Fixed', 1)")
        fake.db.execSQL("INSERT INTO groups (title, account_name, account_type) VALUES ('Chats', 'chat', 'test.chat')")
        assertEquals(listOf("Chats", "Fixed"), readGroups(context).map { it.title })
        assertTrue(readGroups(context).none { it.canEdit })
    }

    // Android refuses more than 500 changes at once
    @Test
    fun aVeryLargeGroup() {
        val people = (1..900).map { listOf(fake.add("Name$it", "Test")) }
        addGroup(context, "All")
        assertEquals(900, addToGroup(context, "All", people).added.size)
        assertEquals(900, group("All").members.size)
        assertEquals(900, takeOut(context, group("All"), people.flatten()).size)
        assertTrue(group("All").members.isEmpty())
        assertEquals(1L, contactWith(resolver, listOf(1)))
    }
}
