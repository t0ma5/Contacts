package contacts.app

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.app.Activity
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Intents
import android.provider.ContactsContract.Intents.Insert
import android.provider.ContactsContract.RawContacts
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import contacts.app.data.Field
import contacts.app.data.Found
import contacts.app.data.Kind
import contacts.app.data.NewContact
import contacts.app.data.Request
import contacts.app.data.contactAt
import contacts.app.data.contactFor
import contacts.app.data.requestOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

// What other apps ask for and what they get
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h740dp-xhdpi")
class OutsideTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>() as ContactsApp
    private lateinit var fake: FakeContacts
    private var anna = 0L

    @Before
    fun start() {
        fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
        shadowOf(app as Application).grantPermissions(READ_CONTACTS, WRITE_CONTACTS)
        ShadowContentResolver.setSyncAdapterTypes(emptyArray())
        anna = fake.add("Anna", "Virtanen", "040 1", "040 2")
        fake.add("Matti", "Korhonen", "050 3")
        fake.add("Nora", "Numberless")
    }

    private fun waitFor(condition: () -> Boolean) {
        rule.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun waitForText(text: String) = waitFor { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun press(label: String) = rule.onNodeWithContentDescription(label).performClick()

    // Returns what the other app gets
    private fun ask(intent: Intent, act: () -> Unit): Pair<Int, Intent?> =
        ActivityScenario.launchActivityForResult<OutsideActivity>(intent.setClass(app, OutsideActivity::class.java)).use { opened ->
            act()
            waitFor {
                var isOver = false
                opened.onActivity { isOver = it.isFinishing }
                isOver
            }
            opened.result.resultCode to opened.result.resultData
        }

    // The manifest must know the same types as the code
    @Test
    fun androidFindsTheApp() {
        val asked = listOf(
            Intent(Intent.ACTION_PICK).setType(Contacts.CONTENT_TYPE),
            Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE),
            Intent(Intent.ACTION_PICK).setType(Email.CONTENT_TYPE),
            Intent(Intent.ACTION_PICK).setType(StructuredPostal.CONTENT_TYPE),
            Intent(Intent.ACTION_INSERT).setType(Contacts.CONTENT_TYPE),
            Intent(Intent.ACTION_INSERT).setType(RawContacts.CONTENT_TYPE),
            Intent(Intent.ACTION_INSERT_OR_EDIT).setType(Contacts.CONTENT_ITEM_TYPE),
            Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(anna), Contacts.CONTENT_ITEM_TYPE),
            Intent(Intent.ACTION_EDIT).setDataAndType(uriOf(anna), Contacts.CONTENT_ITEM_TYPE),
            Intent(ContactsContract.QuickContact.ACTION_QUICK_CONTACT).setDataAndType(uriOf(anna), Contacts.CONTENT_ITEM_TYPE),
            Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", "050 3", null)),
            Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("mailto", "matti@example.com", null)),
        )
        for (intent in asked) {
            val names = app.packageManager.queryIntentActivities(intent, 0).filter { it.activityInfo.packageName == app.packageName }.map { it.activityInfo.name }
            assertEquals("$intent", listOf(OutsideActivity::class.java.name), names)
            assertTrue("$intent", requestOf(app, intent) != null)
        }
    }

    private fun uriOf(id: Long): Uri = ContentUris.withAppendedId(Contacts.CONTENT_URI, id)

    // Many apps ask with the place of the contacts and no type. Android then asks the contacts what is kept there.
    @Test
    fun askedWithAPlaceAndNoType() {
        assertNull((requestOf(app, Intent(Intent.ACTION_PICK, Contacts.CONTENT_URI)) as Request.Choose).kind)
        assertEquals(Kind.PHONE, (requestOf(app, Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) as Request.Choose).kind)
        assertEquals(Kind.EMAIL, (requestOf(app, Intent(Intent.ACTION_PICK, Email.CONTENT_URI)) as Request.Choose).kind)
        assertEquals(Kind.ADDRESS, (requestOf(app, Intent(Intent.ACTION_PICK, StructuredPostal.CONTENT_URI)) as Request.Choose).kind)
        assertTrue(requestOf(app, Intent(Intent.ACTION_INSERT, Contacts.CONTENT_URI)) is Request.Add)
        // Nothing that can be chosen here
        assertNull(requestOf(app, Intent(Intent.ACTION_PICK, ContactsContract.Groups.CONTENT_URI)))
        assertNull(requestOf(app, Intent(Intent.ACTION_PICK, uriOf(anna))))
    }

    @Test
    fun chooseANumberWithAPlaceAndNoType() {
        val (code, data) = ask(Intent(Intent.ACTION_PICK, Phone.CONTENT_URI)) {
            waitForText("Matti Korhonen")
            rule.onNodeWithText("Nora Numberless").assertDoesNotExist()
            rule.onNodeWithText("Matti Korhonen").performClick()
        }
        assertEquals(Activity.RESULT_OK, code)
        assertEquals(1, fake.count("rows", "_id = ${ContentUris.parseId(data!!.data!!)} AND data1 = '050 3'"))
    }

    @Test
    fun newContactWithAPlaceAndNoType() {
        val (code) = ask(Intent(Intent.ACTION_INSERT, Contacts.CONTENT_URI).putExtra(Insert.PHONE, "044 9")) {
            waitForText("044 9")
            press("Save")
        }
        assertEquals(Activity.RESULT_OK, code)
        assertEquals(1, fake.count("rows", "data1 = '044 9'"))
    }

    // Each kind has its own words when there is nothing to choose
    @Test
    fun nobodyHasAnEmail() {
        val (code) = ask(Intent(Intent.ACTION_PICK).setType(Email.CONTENT_TYPE)) {
            waitForText("No contact has an e-mail")
            press("Back")
        }
        assertEquals(Activity.RESULT_CANCELED, code)
    }

    @Test
    fun aContactWithoutAnAddress() {
        val (code) = ask(Intent(Intent.ACTION_PICK).setType(StructuredPostal.CONTENT_TYPE)) {
            waitForText("Anna Virtanen")
            rule.onNodeWithText("Anna Virtanen").performClick()
            waitForText("This contact has no address")
            press("Back")
        }
        assertEquals(Activity.RESULT_CANCELED, code)
    }

    // A file that waits for a yes belongs to the app itself, not to the page that another app opened
    @Test
    fun theImportQuestionWaitsForTheApp() {
        app.files.found = Found(Uri.parse("content://files/contacts.vcf"), 0, 0, "This phone", List(3) { NewContact(it, "New $it", "") })
        val (code) = ask(Intent(Intent.ACTION_PICK).setType(Contacts.CONTENT_TYPE)) {
            waitForText("Anna Virtanen")
            rule.onNodeWithText("Import 3 contacts?").assertDoesNotExist()
            press("Back")
        }
        assertEquals(Activity.RESULT_CANCELED, code)
        ActivityScenario.launch(MainActivity::class.java).use { waitForText("Import 3 contacts?") }
    }

    @Test
    fun whoHasThisNumber() {
        val show = Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", "050 3", null)).setClass(app, OutsideActivity::class.java)
        ActivityScenario.launch<OutsideActivity>(show).use {
            waitForText("Kept in")
            rule.onNodeWithText("Matti Korhonen").assertExists()
        }
    }

    @Test
    fun nobodyHasThisNumber() {
        val show = Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", "044 9", null)).putExtra(Insert.NAME, "Aada Uusi").setClass(app, OutsideActivity::class.java)
        ActivityScenario.launch<OutsideActivity>(show).use {
            waitForText("044 9")
            // Nothing is saved by itself
            assertEquals(3, fake.count("contacts"))
            press("Save")
            // No answer is waited for: the new contact is shown
            waitForText("Kept in")
            assertEquals(1, fake.count("contacts", "display_name = 'Aada Uusi'"))
        }
    }

    @Test
    fun numbersAndEmailsAreLookedUp() {
        val resolver = app.contentResolver
        fake.row(2, Email.CONTENT_ITEM_TYPE, "data1" to "matti@example.com")
        // A link to write an e-mail, as a browser has it
        val byEmail = requestOf(app, Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.parse("mailto:Matti@Example.com?subject=Hello")))!!
        assertEquals(listOf(Field(Kind.EMAIL, listOf("Matti@Example.com"))), byEmail.fields)
        assertEquals(2L, contactFor(resolver, byEmail)?.first)
        assertEquals(anna, contactFor(resolver, requestOf(app, Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", "0402", null)))!!)?.first)
        assertNull(contactFor(resolver, requestOf(app, Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", "044 9", null)))!!))
        assertNull(requestOf(app, Intent(Intents.SHOW_OR_CREATE_CONTACT, Uri.parse("https://example.com"))))
        assertNull(requestOf(app, Intent(Intents.SHOW_OR_CREATE_CONTACT)))
    }

    // A contact has one note. The one that is there is not replaced, and the user is told.
    @Test
    fun addANoteToSomebodyWhoHasOne() {
        fake.row(2, Note.CONTENT_ITEM_TYPE, "data1" to "Old note")
        val add = Intent(Intent.ACTION_INSERT_OR_EDIT).setType(Contacts.CONTENT_ITEM_TYPE)
            .putExtra(Insert.PHONE, "044 9").putExtra(Insert.NOTES, "New note").putExtra(Insert.COMPANY, "North Harbor Books")
        val (code) = ask(add) {
            waitForText("Matti Korhonen")
            rule.onNodeWithText("Matti Korhonen").performClick()
            waitForText("044 9")
            rule.onNodeWithText("Not added, because the contact has one already: Note").assertExists()
            // He has no work yet, so that is added
            rule.onNodeWithText("North Harbor Books").assertExists()
            rule.onNodeWithText("Old note").assertExists()
            press("Save")
        }
        assertEquals(Activity.RESULT_OK, code)
        assertEquals(1, fake.count("rows", "data1 = 'Old note'"))
        assertEquals(0, fake.count("rows", "data1 = 'New note'"))
        assertEquals(1, fake.count("data", "contact_id = 2 AND data1 = 'North Harbor Books'"))
    }

    // Another app can send a whole book
    @Test
    fun longTextsAreCut() {
        val intent = Intent(Intent.ACTION_INSERT).setType(Contacts.CONTENT_TYPE)
            .putExtra(Insert.NAME, "A".repeat(20_000))
            .putExtra(Insert.PHONE, "1".repeat(20_000)).putExtra(Insert.PHONE_TYPE, "L".repeat(20_000))
            .putExtra(Insert.NOTES, "n".repeat(20_000))
        val fields = (requestOf(app, intent) as Request.Add).fields
        assertEquals(listOf(Kind.NAME, Kind.PHONE, Kind.NOTE), fields.map { it.kind })
        assertEquals(listOf(500, 500, 5_000), fields.map { field -> field.values.maxOf { it.length } })
        assertEquals(100, fields[1].label.length)
    }

    @Test
    fun chooseAContact() {
        val (code, data) = ask(Intent(Intent.ACTION_PICK).setType(Contacts.CONTENT_TYPE)) {
            waitForText("Nora Numberless")
            rule.onNodeWithText("Matti Korhonen").performClick()
        }
        assertEquals(Activity.RESULT_OK, code)
        assertEquals("content://com.android.contacts/contacts/lookup/key2/2", data?.dataString)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, data!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test
    fun chooseOneOfSeveralNumbers() {
        val (code, data) = ask(Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)) {
            waitForText("Anna Virtanen")
            // Nothing to choose there
            rule.onNodeWithText("Nora Numberless").assertDoesNotExist()
            rule.onNodeWithText("Anna Virtanen").performClick()
            waitForText("040 2")
            rule.onNodeWithText("040 2").performClick()
        }
        assertEquals(Activity.RESULT_OK, code)
        val row = ContentUris.parseId(data!!.data!!)
        assertEquals(1, fake.count("rows", "_id = $row AND data1 = '040 2'"))
    }

    @Test
    fun leavingGivesNothing() {
        val (code, data) = ask(Intent(Intent.ACTION_PICK).setType(Contacts.CONTENT_TYPE)) {
            waitForText("Anna Virtanen")
            press("Back")
        }
        assertEquals(Activity.RESULT_CANCELED, code)
        assertNull(data)
    }

    @Test
    fun newContactFromThePhoneApp() {
        val (code, data) = ask(Intent(Intent.ACTION_INSERT).setType(Contacts.CONTENT_TYPE).putExtra(Insert.PHONE, "044 9").putExtra(Insert.NAME, "Aada Uusi")) {
            waitForText("044 9")
            // Nothing is saved by itself
            assertEquals(3, fake.count("contacts"))
            press("Save")
        }
        assertEquals(Activity.RESULT_OK, code)
        assertEquals(1, fake.count("contacts", "display_name = 'Aada Uusi'"))
        assertTrue(data!!.dataString!!.startsWith("content://com.android.contacts/contacts/lookup/"))
    }

    // The user typed nothing, so there is nothing to lose
    @Test
    fun leavingWhatWasGivenDoesNotAsk() {
        val (code) = ask(Intent(Intent.ACTION_INSERT).setType(Contacts.CONTENT_TYPE).putExtra(Insert.PHONE, "044 9")) {
            waitForText("044 9")
            press("Back")
        }
        assertEquals(Activity.RESULT_CANCELED, code)
        assertEquals(3, fake.count("contacts"))
    }

    @Test
    fun addANumberToSomebody() {
        val (code) = ask(Intent(Intent.ACTION_INSERT_OR_EDIT).setType(Contacts.CONTENT_ITEM_TYPE).putExtra(Insert.PHONE, "044 9").putExtra(Insert.NAME, "Other Name")) {
            waitForText("Matti Korhonen")
            rule.onNode(hasText("New contact") and hasClickAction()).assertExists()
            rule.onNodeWithText("Matti Korhonen").performClick()
            waitForText("044 9")
            rule.onNodeWithText("050 3").assertExists()
            press("Save")
        }
        assertEquals(Activity.RESULT_OK, code)
        assertEquals(1, fake.count("data", "contact_id = 2 AND data1 = '044 9'"))
        // The name that is there stays
        assertEquals(1, fake.count("contacts", "display_name = 'Matti Korhonen'"))
        assertEquals(3, fake.count("contacts"))
    }

    // Deleting must leave time for "Undo", so the app doesn't close with the page
    @Test
    fun deleteAfterShowing() {
        val show = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(anna), Contacts.CONTENT_ITEM_TYPE).setClass(app, OutsideActivity::class.java)
        ActivityScenario.launch<OutsideActivity>(show).use {
            waitForText("Kept in")
            press("Menu")
            rule.onNodeWithText("Delete").performClick()
            waitForText("Undo")
            rule.onNodeWithText("Undo").performClick()
            waitForText("Anna Virtanen")
            assertEquals(3, fake.count("contacts"))
        }
    }

    @Test
    fun aContactThatIsGone() {
        val (code) = ask(Intent(Intent.ACTION_EDIT).setDataAndType(uriOf(99), Contacts.CONTENT_ITEM_TYPE)) {
            waitForText("This contact is not here any more.")
            rule.onNode(hasText("Close") and hasClickAction()).performClick()
        }
        assertEquals(Activity.RESULT_CANCELED, code)
    }

    @Test
    fun onlyContactsAreLookedUp() {
        val resolver = app.contentResolver
        assertEquals(anna, contactAt(resolver, uriOf(anna))?.first)
        assertEquals(anna, contactAt(resolver, ContentUris.withAppendedId(RawContacts.CONTENT_URI, anna))?.first)
        assertEquals(anna, contactAt(resolver, Uri.parse("content://com.android.contacts/contacts/lookup/key$anna/$anna"))?.first)
        // The number in there is not the one of a contact, and the last one is of another app
        assertNull(contactAt(resolver, Uri.parse("content://com.android.contacts/contacts/$anna/data")))
        assertNull(contactAt(resolver, Uri.parse("content://com.android.contacts/groups/$anna")))
        assertNull(contactAt(resolver, Uri.parse("content://other.app/contacts/$anna")))
    }

    @Test
    fun whatIsGivenIsUnderstood() {
        val rows = arrayListOf(
            ContentValues().apply {
                put("mimetype", Email.CONTENT_ITEM_TYPE)
                put("data1", "anna@example.com")
                put("data2", Email.TYPE_WORK)
            },
            ContentValues().apply { put("mimetype", "something/else") },
            ContentValues(),
        )
        val intent = Intent(Intent.ACTION_INSERT).setType(Contacts.CONTENT_TYPE)
            .putExtra(Insert.NAME, "Anna Maria Virtanen")
            .putExtra(Insert.COMPANY, "North Harbor Books")
            .putExtra(Insert.PHONE, "040 123 4567").putExtra(Insert.PHONE_TYPE, Phone.TYPE_WORK)
            .putExtra(Insert.SECONDARY_PHONE, "040 2").putExtra(Insert.SECONDARY_PHONE_TYPE, "Boat")
            // The first one again
            .putExtra(Insert.TERTIARY_PHONE, "+358 40 123 4567")
            // Which messenger is not told
            .putExtra(Insert.IM_HANDLE, "anna.v")
            .putParcelableArrayListExtra(Insert.DATA, rows)
        assertEquals(
            listOf(
                Field(Kind.NAME, listOf("", "Anna Maria", "", "Virtanen", "")),
                Field(Kind.WORK, listOf("North Harbor Books", "", "")),
                Field(Kind.PHONE, listOf("040 123 4567"), Phone.TYPE_WORK),
                Field(Kind.PHONE, listOf("040 2"), Phone.TYPE_CUSTOM, "Boat"),
                Field(Kind.MESSENGER, listOf("anna.v"), Kind.MESSENGER.custom),
                Field(Kind.EMAIL, listOf("anna@example.com"), Email.TYPE_WORK),
            ),
            (requestOf(app, intent) as Request.Add).fields,
        )
        assertNull(requestOf(app, Intent(Intent.ACTION_PICK).setType("image/png")))
        assertNull(requestOf(app, Intent(Intent.ACTION_VIEW)))
    }
}
