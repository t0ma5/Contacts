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
import contacts.app.data.HIDDEN_MARK
import contacts.app.data.Incoming
import contacts.app.data.Kind
import contacts.app.data.Known
import contacts.app.data.cardBytes
import contacts.app.data.fromVCard
import contacts.app.data.toVCard
import ezvcard.io.text.VCardReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun text(card: Card, photo: ByteArray? = null) = cardBytes(toVCard(context, card, photo)).toString(Charsets.UTF_8)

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

    // A quotation mark there once stopped every export and backup
    @Test
    fun anySignInAName() {
        for (name in listOf("My \"work\" chat", "a^b", "a;b:c,d", "\uD83D\uDE00")) {
            val field = Field(Kind.MESSENGER, listOf("anna"), -1, name)
            assertEquals(listOf(field), read(text(card(field, name = ""))).fields)
        }
        // A line break becomes a space
        assertEquals("a b", read(text(card(Field(Kind.MESSENGER, listOf("anna"), -1, "a\nb"), name = ""))).fields.single().label)
        val phone = Field(Kind.PHONE, listOf("1"), Phone.TYPE_CUSTOM, "The \"red\" one")
        assertEquals(listOf(phone), read(text(card(phone, name = ""))).fields)
    }

    // What has the same value but means something else must be in the file too
    @Test
    fun sameValueOtherMeaning() {
        val fields = listOf(
            Field(Kind.PHONE, listOf("+358401234567"), Phone.TYPE_MOBILE),
            Field(Kind.PHONE, listOf("+358401234567"), Phone.TYPE_WORK),
            Field(Kind.PHONE, listOf("+46401234567"), Phone.TYPE_MOBILE),
            Field(Kind.DATE, listOf("2001-05-06"), Event.TYPE_BIRTHDAY),
            Field(Kind.DATE, listOf("2001-05-06"), Event.TYPE_ANNIVERSARY),
            Field(Kind.MESSENGER, listOf("anna"), -1, "Signal"),
            Field(Kind.MESSENGER, listOf("anna"), -1, "Telegram"),
            Field(Kind.RELATION, listOf("Liisa"), Relation.TYPE_MOTHER),
            Field(Kind.RELATION, listOf("Liisa"), Relation.TYPE_CUSTOM, "Boss"),
        )
        assertEquals(fields.toSet(), read(text(card(*fields.toTypedArray(), name = ""))).fields.toSet())
        // Written in two ways it is still the same
        val twice = card(Field(Kind.PHONE, listOf("040 1")), Field(Kind.PHONE, listOf("0401")), name = "")
        assertEquals(1, read(text(twice)).fields.size)
    }

    // Once with and once without the country: the one that says more stays, whatever the order
    @Test
    fun sameNumberTwice() {
        val short = Field(Kind.PHONE, listOf("040 123 4567"), Phone.TYPE_MOBILE, first = true)
        val long = Field(Kind.PHONE, listOf("+358 40 123 4567"), Phone.TYPE_MOBILE)
        for (both in listOf(listOf(short, long), listOf(long, short))) {
            val phone = read(text(card(*both.toTypedArray(), name = ""))).fields.single()
            assertEquals("+358 40 123 4567", phone.value)
            assertTrue(phone.first)
        }
        // Another type means something else
        assertEquals(2, read(text(card(short, long.copy(type = Phone.TYPE_WORK), name = ""))).fields.size)
    }

    @Test
    fun severalJobs() {
        val jobs = listOf(listOf("One", "", ""), listOf("Two", "Sales", "Boss"), listOf("", "", "Painter")).map { Field(Kind.WORK, it) }
        assertEquals(jobs.toSet(), read(text(card(*jobs.toTypedArray(), name = ""))).fields.filter { it.kind == Kind.WORK }.toSet())
        // The usual file, where only one of them is in a group
        assertEquals(listOf("One", "", "Boss"), file("FN:A", "item1.ORG:One", "TITLE:Boss").fields.single { it.kind == Kind.WORK }.values)
    }

    // One odd line once made the whole file unreadable
    @Test
    fun oddTypes() {
        assertEquals(Phone.TYPE_OTHER, file("FN:A", "TEL;TYPE=INTERNET:1").fields.single { it.kind == Kind.PHONE }.type)
        assertEquals(3, file("FN:A", "EMAIL;TYPE=VOICE:a@example.com").fields.single { it.kind == Kind.EMAIL }.type)
        assertFalse(file("FN:A", "TEL;PREF=yes:1").fields.single { it.kind == Kind.PHONE }.first)
        assertTrue(file("FN:A", "TEL;PREF=1:1").fields.single { it.kind == Kind.PHONE }.first)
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

    // Android calls a contact without a name by its number, and an export has that as the name
    @Test
    fun numberIsNoName() {
        val phone = Field(Kind.PHONE, listOf("040 123 4567"))
        assertEquals(listOf(phone), read(text(card(phone, name = "040 123 4567"))).fields)
        assertFalse(file("FN:+358401234567", "TEL:040 123 4567").fields.any { it.kind == Kind.NAME })
        assertFalse(file("FN:a@example.com", "EMAIL:a@example.com").fields.any { it.kind == Kind.NAME })
        // This app's own files say that there is no name
        val nickname = Field(Kind.NICKNAME, listOf("Ann"))
        assertEquals(listOf(nickname), read(text(card(nickname, name = "Ann"))).fields)
        // Others have no better name
        assertEquals("Ann", file("FN:Ann", "NICKNAME:Ann", "TEL:1").fields.first { it.kind == Kind.NAME }.values[GIVEN])
        assertEquals("Anna", file("FN:Anna", "TEL:040 123 4567").fields.first().values[GIVEN])
    }

    @Test
    fun hiddenMark() {
        val marked = toVCard(context, card(Field(Kind.PHONE, listOf("1"))), null).apply { addExtendedProperty(HIDDEN_MARK, "1") }
        val back = read(cardBytes(marked).toString(Charsets.UTF_8))
        assertTrue(back.isHidden)
        assertEquals(0, back.leftOut)
        assertFalse(read(text(card(Field(Kind.PHONE, listOf("1"))))).isHidden)
    }

    // The page before an import tells why somebody who seems to be here is new
    @Test
    fun whatIsMissing() {
        val name = Field(Kind.NAME, listOf("", "Anna", "", "Virtanen", ""))
        val known = Known(context, listOf(card(name), card(name, Field(Kind.PHONE, listOf("040 1")))))
        val missing = known.missing(file("N:Virtanen;Anna;;;", "TEL:040 1", "NOTE:New"))!!
        assertEquals(listOf("New"), missing.fields.map { it.value })
        assertFalse(missing.photo)
        assertNull(known.missing(file("N:Korhonen;Anna;;;", "TEL:040 1")))
        assertNull(known.missing(file("N:;;;;", "TEL:040 1")))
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
        val known = Known(context, listOf(card(Field(Kind.NAME, listOf("", "Anna", "", "Virtanen", "")), Field(Kind.PHONE, listOf("+358401234567")))))
        assertTrue(known.has(file("N:Virtanen;Anna;;;", "TEL:040 123 4567")))
        assertFalse(known.has(file("N:Virtanen;Anna;;;", "TEL:040 123 4567", "NOTE:New")))
        assertFalse(known.has(file("N:Virtanen;Antti;;;", "TEL:040 123 4567")))
        // The same end, but another country
        assertFalse(known.has(file("N:Virtanen;Anna;;;", "TEL:+46 40 123 4567")))
    }

    // A backup that is imported on the same phone must not make anybody twice, whatever old types are in there
    @Test
    fun ownFileIsKnown() {
        val fields = listOf(
            Field(Kind.MESSENGER, listOf("123"), 6),
            Field(Kind.MESSENGER, listOf("anna"), 5),
            Field(Kind.MESSENGER, listOf("anna"), -1),
            Field(Kind.MESSENGER, listOf("anna"), -1, " My\nchat "),
            Field(Kind.DATE, listOf("2001-05-06"), Event.TYPE_CUSTOM),
            Field(Kind.RELATION, listOf("Liisa"), Relation.TYPE_CUSTOM),
            Field(Kind.RELATION, listOf("Matti"), Relation.TYPE_CUSTOM, "Friend"),
        )
        for (field in fields) {
            val card = card(field, name = "")
            assertTrue(field.toString(), Known(context, listOf(card)).has(read(text(card))))
        }
    }

    @Test
    fun anniversaryIsNoBirthday() {
        val known = Known(context, listOf(card(Field(Kind.DATE, listOf("2001-05-06"), Event.TYPE_ANNIVERSARY), name = "")))
        assertFalse(known.has(file("ORG:", "BDAY:2001-05-06")))
    }
}
