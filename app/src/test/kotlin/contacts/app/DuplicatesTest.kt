package contacts.app

import android.app.Application
import android.content.ContentValues
import android.content.SyncAdapterType
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.common.DecoderResult
import com.google.zxing.qrcode.decoder.Decoder
import contacts.app.data.Kind
import contacts.app.data.Person
import contacts.app.data.QrCode
import contacts.app.data.Why
import contacts.app.data.cardBytes
import contacts.app.data.contactWith
import contacts.app.data.findDuplicates
import contacts.app.data.fromVCard
import contacts.app.data.join
import contacts.app.data.keepApart
import contacts.app.data.partsOf
import contacts.app.data.qrCode
import contacts.app.data.readCards
import contacts.app.data.readLinks
import contacts.app.data.readPeople
import contacts.app.data.separate
import contacts.app.data.takeBack
import contacts.app.data.toVCard
import contacts.app.data.undoJoin
import ezvcard.io.text.VCardReader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class DuplicatesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val resolver = context.contentResolver
    private lateinit var fake: FakeContacts

    @Before
    fun start() {
        fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
        ShadowContentResolver.setSyncAdapterTypes(arrayOf(SyncAdapterType(ContactsContract.AUTHORITY, "test.chat", true, false)))
    }

    @After
    fun end() = ShadowContentResolver.setSyncAdapterTypes(emptyArray())

    private fun person(id: Long, name: String, vararg numbers: String, emails: List<String> = emptyList()) =
        Person(id, "", name, name, false, null, numbers.toList(), emails, listOf(id), emails)

    private fun found(vararg people: Person) = findDuplicates(people.toList(), emptySet()).map { Triple(it.one.id, it.two.id, it.why) }

    @Test
    fun whatCountsAsTheSame() {
        assertEquals(listOf(Triple(1L, 2L, setOf(Why.NAME))), found(person(1, "Anna Virtanen"), person(2, "VIRTANEN, Änna"), person(3, "Anna Korhonen")))
        assertEquals(listOf(Triple(1L, 2L, setOf(Why.NUMBER))), found(person(1, "Anna", "040 123 4567"), person(2, "Mum", "+358401234567")))
        // Two countries, and two different ends
        assertTrue(found(person(1, "Anna", "+358 40 123 4567"), person(2, "Mum", "+46 40 123 4567"), person(3, "Ben", "040 123 4568")).isEmpty())
        assertEquals(
            listOf(Triple(1L, 2L, setOf(Why.EMAIL))),
            found(person(1, "Anna", emails = listOf("anna@example.com")), person(2, "Mum", emails = listOf("Anna@Example.com "))),
        )
    }

    @Test
    fun whatIsMissingIsNotTheSame() {
        assertTrue(found(person(1, ""), person(2, ""), person(3, "+"), person(4, "+")).isEmpty())
        // Without a name Android shows the number: that is one thing in common, not two
        assertEquals(listOf(Triple(1L, 2L, setOf(Why.NUMBER))), found(person(1, "112", "112"), person(2, "112", "112")))
    }

    @Test
    fun mostInCommonComesFirst() {
        val all = found(person(1, "Anna", "040 1"), person(2, "Ben", "040 1"), person(3, "Cleo", "040 2"), person(4, "Cleo", "040 2"))
        assertEquals(listOf(Triple(3L, 4L, setOf(Why.NAME, Why.NUMBER)), Triple(1L, 2L, setOf(Why.NUMBER))), all)
    }

    @Test
    fun theNumberOfACompanyIsNoPerson() {
        val staff = (1L..9L).map { person(it, "Name ${'a' + it.toInt()}", "09 555 0100") }
        assertTrue(found(*staff.toTypedArray()).isEmpty())
        // And very many with one name don't make thousands of pairs
        assertEquals(99, found(*(1L..100L).map { person(it, "Anna") }.toTypedArray()).size)
    }

    // A company is no reason: colleagues are not the same person
    @Test
    fun colleaguesAreNotOffered() {
        for (name in listOf("Anna", "Ben")) {
            val entry = fake.add(name, "Test")
            fake.row(entry, Organization.CONTENT_ITEM_TYPE, "data1" to "North Harbor Books")
            fake.row(entry, Email.CONTENT_ITEM_TYPE, "data1" to "$name@example.com")
        }
        val people = readPeople(resolver)
        assertEquals(listOf(listOf("Anna@example.com"), listOf("Ben@example.com")), people.map { it.emails })
        assertTrue(findDuplicates(people, emptySet()).isEmpty())
    }

    @Test
    fun joinedAndBack() {
        val one = fake.add("Anna", "Virtanen", "040 1")
        val two = fake.add("Anna", "Virtanen", "040 2")
        val change = join(resolver, listOf(one), listOf(two))!!
        val card = readCards(context).single()
        assertEquals(setOf("040 1", "040 2"), card.of(Kind.PHONE).map { it.value }.toSet())
        assertEquals(2, card.entries.size)
        assertTrue(undoJoin(resolver, change))
        assertEquals(setOf("040 1", "040 2"), readCards(context).map { it.of(Kind.PHONE).single().value }.toSet())
        // Android gives a new number to the one that leaves a contact
        assertNotEquals(one, contactWith(resolver, listOf(one)))
        // As before, so they are offered again
        assertEquals(0, fake.count("aggregation_exceptions"))
    }

    // Without a link Android would join them again at once, by the name
    @Test
    fun sameNameInTwoAccountsStaysApartAfterUndo() {
        val one = fake.add("Anna", "Virtanen", "040 1")
        val two = fake.add("Anna", "Virtanen", "040 2", account = "cloud")
        val change = join(resolver, listOf(one), listOf(two))!!
        assertEquals(1, readCards(context).size)
        assertTrue(undoJoin(resolver, change))
        assertNotEquals(contactWith(resolver, listOf(one)), contactWith(resolver, listOf(two)))
        assertEquals(setOf(one to two), readLinks(resolver).apart)
    }

    @Test
    fun goneMeanwhile() {
        val one = fake.add("Anna", "Virtanen")
        assertNull(join(resolver, listOf(one), listOf(99L)))
        assertNull(keepApart(resolver, listOf(99L), listOf(one)))
        assertEquals(0, fake.count("aggregation_exceptions"))
    }

    // A link that Android didn't carry out would join them some day later, without anybody asking
    @Test
    fun aJoinThatAndroidRefusesLeavesNoLink() {
        val one = fake.add("Anna", "Virtanen", "040 1")
        val two = fake.add("Anna", "V", "040 1")
        fake.mostTogether = 1
        assertNull(join(resolver, listOf(one), listOf(two)))
        assertEquals(0, fake.count("aggregation_exceptions"))
        // And what was said before is said again
        keepApart(resolver, listOf(one), listOf(two))
        assertNull(join(resolver, listOf(one), listOf(two)))
        assertEquals(setOf(one to two), readLinks(resolver).apart)
        assertTrue(readLinks(resolver).together.isEmpty())
        assertEquals(2, readCards(context).size)
    }

    // The row on the page was read before the first two were joined
    @Test
    fun joinTakesTheContactsAsTheyAreNow() {
        val one = fake.add("Anna", "Virtanen", "040 1")
        val two = fake.add("Anna", "V", "040 1")
        val three = fake.add("A", "Virtanen", "040 1")
        assertNotNull(join(resolver, listOf(one), listOf(two)))
        val change = join(resolver, listOf(one), listOf(three))!!
        assertEquals(setOf(one to two, one to three, two to three), readLinks(resolver).together)
        assertEquals(3, readCards(context).single().entries.size)
        // A second press on a row that is still shown: they are one already
        assertNull(join(resolver, listOf(two), listOf(three)))
        assertNull(keepApart(resolver, listOf(two), listOf(three)))
        assertTrue(undoJoin(resolver, change))
        // Only what this join wrote is taken back
        assertEquals(setOf(one to two), readLinks(resolver).together)
        assertTrue(readLinks(resolver).apart.isEmpty())
        assertEquals(contactWith(resolver, listOf(one)), contactWith(resolver, listOf(two)))
        assertNotEquals(contactWith(resolver, listOf(one)), contactWith(resolver, listOf(three)))
    }

    @Test
    fun notTheSameIsRemembered() {
        val one = fake.add("Anna", "Virtanen")
        val two = fake.add("Anna", "Virtanen")
        fun offered() = findDuplicates(readPeople(resolver), readLinks(resolver).apart).size
        assertEquals(1, offered())
        val change = keepApart(resolver, listOf(two), listOf(one))!!
        assertEquals(0, offered())
        takeBack(resolver, change)
        assertEquals(1, offered())
        assertEquals(0, fake.count("aggregation_exceptions"))
    }

    // The entry of a chat app that Android had put to one of them goes with that one
    @Test
    fun separatingKeepsWhatAndroidPutTogether() {
        val anna = fake.add("Anna", "Virtanen", "040 1")
        fake.add("Anna", "Virtanen", "040 1", account = "chat", with = anna)
        val chat = anna + 1
        val other = fake.add("Anna", "V", "040 2")
        assertNotNull(join(resolver, listOf(anna, chat), listOf(other)))
        val entries = readCards(context).single().entries.map { it.id }
        val parts = partsOf(entries, readLinks(resolver).together)
        assertEquals(setOf(setOf(anna, chat), setOf(other)), parts.map { it.toSet() }.toSet())
        val change = separate(resolver, parts)!!
        assertEquals(2, change.contacts)
        assertEquals(contactWith(resolver, listOf(anna)), contactWith(resolver, listOf(chat)))
        assertNotEquals(contactWith(resolver, listOf(anna)), contactWith(resolver, listOf(other)))
        // No link stays, so they can be offered as duplicates again
        assertEquals(0, fake.count("aggregation_exceptions"))
        // "Undo": exactly the links that were there
        takeBack(resolver, change)
        assertEquals(3, readCards(context).single().entries.size)
        assertEquals(setOf(anna to other, chat to other), readLinks(resolver).together)
    }

    @Test
    fun onlyWhatWasJoinedByHandIsSeparated() {
        // Android put them together by itself, and would do so again at once
        assertTrue(partsOf(listOf(1, 2, 3), emptySet()).isEmpty())
        assertTrue(partsOf(listOf(1), emptySet()).isEmpty())
        // A link to an entry of another contact is not one of this contact
        assertTrue(partsOf(listOf(1, 2), setOf(2L to 9L)).isEmpty())
        // Three that were joined one after the other by this app: each has a link to each
        assertEquals(3, partsOf(listOf(1, 2, 3), setOf(1L to 2L, 1L to 3L, 2L to 3L)).size)
        // Another app joined with one link only: the entry without one is in no part and goes where Android puts it
        assertEquals(listOf(listOf(1L), listOf(3L)), partsOf(listOf(1, 2, 3), setOf(1L to 3L)))
        // Links in a row: the two ends have none between them
        assertEquals(listOf(listOf(1L, 3L), listOf(2L)), partsOf(listOf(1, 2, 3), setOf(1L to 2L, 2L to 3L)))
    }

    private fun tie(one: Long, two: Long) {
        val values = ContentValues()
        values.put(AggregationExceptions.TYPE, AggregationExceptions.TYPE_KEEP_TOGETHER)
        values.put(AggregationExceptions.RAW_CONTACT_ID1, one)
        values.put(AggregationExceptions.RAW_CONTACT_ID2, two)
        resolver.update(AggregationExceptions.CONTENT_URI, values, null, null)
    }

    // Another app joined three with two links. They fall into three contacts, not into the two parts.
    @Test
    fun separatingLinksInARow() {
        val one = fake.add("Anna", "Virtanen", "040 1")
        val two = fake.add("Anna", "V", "040 2")
        val three = fake.add("A", "Virtanen", "040 3")
        tie(one, two)
        tie(two, three)
        val entries = readCards(context).single().entries.map { it.id }
        val parts = partsOf(entries, readLinks(resolver).together)
        assertEquals(listOf(listOf(one, three), listOf(two)), parts)
        val change = separate(resolver, parts)!!
        assertEquals(3, change.contacts)
        assertEquals(3, readCards(context).size)
        takeBack(resolver, change)
        assertEquals(3, readCards(context).single().entries.size)
        assertEquals(setOf(one to two, two to three), readLinks(resolver).together)
    }

    // Reads it as a phone does, after taking the empty border away
    private fun textIn(code: QrCode): String {
        val (left, top, width) = code.squares.enclosingRectangle
        val inner = com.google.zxing.common.BitMatrix(width)
        for (x in 0 until width) for (y in 0 until width) if (code.squares.get(left + x, top + y)) inner.set(x, y)
        val result: DecoderResult = Decoder().decode(inner)
        return result.text
    }

    @Test
    fun codeCanBeRead() {
        val id = fake.add("Änna", "Virtanen", "040 123 4567")
        fake.row(id, Email.CONTENT_ITEM_TYPE, "data1" to "anna@example.com", "data2" to "1")
        fake.row(id, Note.CONTENT_ITEM_TYPE, "data1" to "Secret")
        val code = qrCode(context, readCards(context).single())!!
        assertEquals(0, code.leftOut)
        val text = textIn(code)
        assertFalse("Secret" in text)
        val back = fromVCard(VCardReader(text).readNext())
        assertEquals(listOf("", "Änna", "", "Virtanen", ""), back.fields.first { it.kind == Kind.NAME }.values)
        assertEquals("040 123 4567", back.fields.first { it.kind == Kind.PHONE }.value)
        assertEquals("anna@example.com", back.fields.first { it.kind == Kind.EMAIL }.value)
    }

    // The camera of a phone doesn't read a line that begins with "item1.": the number would be lost
    @Test
    fun codeOfANumberWithAnOwnName() {
        val id = fake.add("Anna", "Virtanen")
        fake.row(id, Phone.CONTENT_ITEM_TYPE, "data1" to "040 123 4567", "data2" to "0", "data3" to "Boat")
        val card = readCards(context).single()
        val lines = textIn(qrCode(context, card)!!).lines()
        assertTrue("$lines", lines.any { it.startsWith("TEL") && it.endsWith("040 123 4567") })
        assertFalse("$lines", lines.any { it.startsWith("item") || "Boat" in it })
        // A file keeps the name
        val file = cardBytes(toVCard(context, card, null)).toString(Charsets.UTF_8)
        assertTrue(file, "item1.TEL" in file && "Boat" in file)
    }

    @Test
    fun codeOfAVeryLongContact() {
        fake.add("Anna", "Virtanen", *(100..199).map { "040 555 0$it" }.toTypedArray())
        val code = qrCode(context, readCards(context).single())!!
        assertTrue(code.leftOut > 0)
        val back = fromVCard(VCardReader(textIn(code)).readNext())
        // The name counts too
        assertEquals(101 - code.leftOut, back.fields.size)
    }

    @Test
    fun codeOfWhatIsChosen() {
        val id = fake.add("Anna", "Virtanen", "040 1", "040 2")
        val card = readCards(context).single()
        val second = card.of(Kind.PHONE).single { it.value == "040 2" }
        val text = textIn(qrCode(context, card, setOf(second.id))!!)
        assertTrue(text, "040 1" in text)
        assertFalse(text, "040 2" in text)
        // Without a name of its own a contact is called by its number. That must not be how it gets in.
        fake.db.execSQL("DELETE FROM rows WHERE mimetype = '${StructuredName.CONTENT_ITEM_TYPE}'")
        fake.row(id, Email.CONTENT_ITEM_TYPE, "data1" to "anna@example.com", "data2" to "1")
        val nameless = readCards(context).single()
        assertEquals("040 1", nameless.name)
        val email = textIn(qrCode(context, nameless, nameless.of(Kind.PHONE).map { it.id }.toSet())!!)
        assertTrue(email, "anna@example.com" in email)
        assertFalse(email, "040" in email)
        assertNull(qrCode(context, nameless, nameless.fields.map { it.id }.toSet()))
    }

    @Test
    fun codeOfNothing() {
        val id = fake.add("", "")
        fake.row(id, Note.CONTENT_ITEM_TYPE, "data1" to "Only a note")
        assertNull(qrCode(context, readCards(context).single()))
    }
}
