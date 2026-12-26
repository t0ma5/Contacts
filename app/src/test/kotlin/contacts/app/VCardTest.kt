package contacts.app

import android.app.Application
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Relation
import androidx.test.core.app.ApplicationProvider
import contacts.app.data.Card
import contacts.app.data.FAMILY
import contacts.app.data.Field
import contacts.app.data.GIVEN
import contacts.app.data.Incoming
import contacts.app.data.Kind
import contacts.app.data.Known
import contacts.app.data.fromVCard
import contacts.app.data.toVCard
import contacts.app.data.writeCards
import ezvcard.io.text.VCardReader
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VCardTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun card(vararg fields: Field, name: String = "Anna Virtanen", groups: List<String> = emptyList(), starred: Boolean = false) =
        Card(1, "key", name, starred, false, emptyList(), fields.toList(), groups)

    private fun text(card: Card, photo: ByteArray? = null) =
        ByteArrayOutputStream().also { writeCards(it, sequenceOf(toVCard(context, card, photo))) }.toString("UTF-8")

    private fun read(text: String): Incoming = fromVCard(VCardReader(text).readNext())

    private fun file(vararg lines: String) = read((listOf("BEGIN:VCARD", "VERSION:3.0") + lines + "END:VCARD").joinToString("\r\n", postfix = "\r\n"))

    @Test
    fun everythingSurvives() {
        val fields = listOf(
            Field(Kind.NAME, listOf("Dr.", "Anna", "Maria", "Virtanen; von Åbo", "PhD")),
            Field(Kind.NICKNAME, listOf("Ann, Annie")),
            Field(Kind.WORK, listOf("Company; Sons, Ltd", "Sales", "Manager")),
            Field(Kind.PHONE, listOf("+358 40 123 4567"), Phone.TYPE_MOBILE, first = true),
            Field(Kind.PHONE, listOf("09 123 456"), Phone.TYPE_FAX_WORK),
            Field(Kind.PHONE, listOf("09 777"), Phone.TYPE_OTHER),
            Field(Kind.PHONE, listOf("019 555"), Phone.TYPE_CUSTOM, "Summer house, lake"),
            Field(Kind.EMAIL, listOf("anna@example.com"), 1),
            Field(Kind.EMAIL, listOf("a.v@example.com"), 0, "Club"),
            Field(Kind.ADDRESS, listOf("Street 1\nDoor B", "PL 7", "Center", "00100", "Helsinki", "Uusimaa", "Finland"), 1),
            Field(Kind.DATE, listOf("1980-11-21"), Event.TYPE_BIRTHDAY),
            Field(Kind.DATE, listOf("--02-29"), Event.TYPE_ANNIVERSARY),
            Field(Kind.DATE, listOf("2001-05-06"), Event.TYPE_CUSTOM, "First met"),
            Field(Kind.MESSENGER, listOf("+358401234567"), -1, "My Signal"),
            Field(Kind.MESSENGER, listOf("anna@jabber.example"), 7),
            Field(Kind.WEBSITE, listOf("https://example.com/?a=1,2;3")),
            Field(Kind.RELATION, listOf("Matti"), Relation.TYPE_SPOUSE),
            Field(Kind.RELATION, listOf("Liisa"), Relation.TYPE_CUSTOM, "Godmother"),
            Field(Kind.NOTE, listOf("Line one\nLine two, with; signs \\ and emoji \uD83D\uDE00")),
        )
        val photo = ByteArray(5000) { (it * 7).toByte() }
        val back = read(text(card(*fields.toTypedArray(), groups = listOf("Family", "Choir, old"), starred = true), photo))
        assertEquals(fields.map { it.copy() }.toSet(), back.fields.toSet())
        assertEquals(listOf("Family", "Choir, old"), back.groups)
        assertArrayEquals(photo, back.photo)
        assertTrue(back.starred)
        assertEquals(0, back.leftOut)
    }

    @Test
    fun birthdayWithoutYear() {
        val birthday = Field(Kind.DATE, listOf("--11-21"), Event.TYPE_BIRTHDAY)
        assertEquals(listOf(birthday), read(text(card(birthday, name = ""))).fields)
        assertEquals("--11-21", file("FN:A", "BDAY:--1121").fields.single { it.kind == Kind.DATE }.value)
        // What Fossify Contacts wrote earlier
        assertEquals("--11-21", file("FN:A", "BDAY:1900-11-21").fields.single { it.kind == Kind.DATE }.value)
    }

    // Fossify Contacts, pull request 497
    @Test
    fun onlyTheWholeName() {
        val name = file("FN:Anna Maria Virtanen", "TEL:1").fields.first()
        assertEquals("Anna Maria", name.values[GIVEN])
        assertEquals("Virtanen", name.values[FAMILY])
    }

    @Test
    fun companyIsNoPerson() {
        val fields = file("FN:Bakery", "ORG:Bakery", "TEL;TYPE=WORK:1").fields
        assertFalse(fields.any { it.kind == Kind.NAME })
        assertEquals("Bakery", fields.single { it.kind == Kind.WORK }.value)
    }

    // Fossify Contacts, pull request 574
    @Test
    fun spacesAroundNames() = assertEquals("Virtanen", file("N: Virtanen ;Anna;;;", "FN:Anna").fields.first().values[FAMILY])

    @Test
    fun namesOfApple() {
        val contact = file("FN:A", "item1.TEL:123", "item1.X-ABLabel:Boat", "item2.X-ABDATE:2010-01-02", "item2.X-ABLabel:_\$!<Anniversary>!\$_")
        assertEquals("Boat", contact.fields.single { it.kind == Kind.PHONE }.label)
        assertEquals(Event.TYPE_ANNIVERSARY, contact.fields.single { it.kind == Kind.DATE }.type)
    }

    @Test
    fun whatIsLeftOutIsCounted() = assertEquals(2, file("FN:A", "GEO:1.0;2.0", "X-SOMETHING:x", "REV:20200101T000000Z").leftOut)

    @Test
    fun oldFilesWithQuotedPrintable() {
        val contact = read("BEGIN:VCARD\r\nVERSION:2.1\r\nN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=C3=85berg;P=C3=A4r;;;\r\nTEL;CELL;PREF:123\r\nEND:VCARD\r\n")
        assertEquals("Åberg", contact.fields.first().values[FAMILY])
        val phone = contact.fields.single { it.kind == Kind.PHONE }
        assertEquals(Phone.TYPE_MOBILE, phone.type)
        assertTrue(phone.first)
    }

    @Test
    fun knownOnlyIfNothingIsNew() {
        val known = Known(listOf(card(Field(Kind.NAME, listOf("", "Anna", "", "Virtanen", "")), Field(Kind.PHONE, listOf("+358401234567")))))
        assertTrue(known.has(file("N:Virtanen;Anna;;;", "TEL:040 123 4567")))
        assertFalse(known.has(file("N:Virtanen;Anna;;;", "TEL:040 123 4567", "NOTE:New")))
        assertFalse(known.has(file("N:Virtanen;Antti;;;", "TEL:040 123 4567")))
    }
}
