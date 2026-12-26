package contacts.app

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

// Runs the real app without a phone, and saves pictures of it in build/screenshots
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h740dp-xhdpi")
class ScreenTest {
    private lateinit var fake: FakeContacts

    // The app reads the contacts as soon as it starts, so they must be there before
    @get:Rule(order = 0)
    val phone = object : ExternalResource() {
        override fun before() {
            fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
            shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(READ_CONTACTS, WRITE_CONTACTS)
            // Robolectric has none at all, not even an empty list. A phone always has one.
            ShadowContentResolver.setSyncAdapterTypes(emptyArray())
            fake.add("Anna", "Virtanen", "040 123 4567", starred = true)
            fake.add("Matti", "Korhonen", "050 765 4321")
            for (i in 0 until 40) fake.add("${'B' + i % 20}ea $i", "Test", "09 $i")
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = rule.activity.application as ContactsApp

    // What the app does in the background comes back to the main thread, which is this one: it must get its turn
    private fun waitFor(condition: () -> Boolean) {
        rule.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        rule.waitForIdle()
    }

    private fun waitForText(text: String) = waitFor { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun ready(count: Int = 42) = waitFor { app.people.rows?.size == count }
    private fun press(label: String) = rule.onNodeWithContentDescription(label).performClick()
    private fun field(label: String) = rule.onNode(hasContentDescription(label) and hasSetTextAction())

    private fun picture(name: String): Bitmap {
        rule.waitForIdle()
        val file = File(System.getProperty("screenshots")!!, "$name.png").apply { parentFile!!.mkdirs() }
        return rule.runOnUiThread<Bitmap> {
            // The window in front, for example a menu
            val view = WindowInspector.getGlobalWindowViews().last { it.width > 0 && it.height > 0 }
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image
        }
    }

    @Test
    fun listSearchAndOne() {
        ready()
        picture("list")
        rule.onNode(hasText("Favorites") and hasClickAction()).performClick()
        rule.onNodeWithText("Matti Korhonen").assertDoesNotExist()
        rule.onNode(hasText("All") and hasClickAction()).performClick()
        press("Search")
        field("Search").performTextInput("korh")
        rule.waitForIdle()
        picture("search")
        rule.onNodeWithText("Matti Korhonen").performClick()
        waitForText("050 765 4321")
        picture("one")
        rule.onNodeWithText("050 765 4321").performClick()
        val opened = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, opened.action)
        press("Back")
        rule.onNodeWithText("Matti Korhonen").assertExists()
    }

    // What was found is bright and the rest of the name quiet. A name that has nothing to do with it stays as it is.
    @Test
    fun foundTextIsBright() {
        ready()
        press("Search")
        fun texts() = rule.onNodeWithText("Matti Korhonen").fetchSemanticsNode().config[SemanticsProperties.Text]
        field("Search").performTextInput("korh")
        rule.waitForIdle()
        val (around, found) = texts().first().spanStyles
        assertEquals("Matti Korhonen".length, around.end)
        assertEquals("Korh", "Matti Korhonen".substring(found.start, found.end))
        assertEquals(Color(0xFF8C8C8C), around.item.color)
        assertEquals(Color(0xFFE6E6E6), found.item.color)
        // No gray behind it
        assertEquals(Color.Unspecified, found.item.background)
        press("Close search")
        press("Search")
        field("Search").performTextInput("050 765")
        rule.waitForIdle()
        assertTrue(texts().first().spanStyles.isEmpty())
        picture("search-number")
    }

    // Material draws icons in black if the theme doesn't say otherwise
    @Test
    fun iconsCanBeSeenOnTheDarkBar() {
        ready()
        val area = rule.onNodeWithContentDescription("Menu").fetchSemanticsNode().boundsInRoot
        val image = picture("icons-dark")
        val isBright = (area.left.toInt() until area.right.toInt()).any { x ->
            (area.top.toInt() until area.bottom.toInt()).any { y -> android.graphics.Color.red(image.getPixel(x, y)) > 200 }
        }
        assertTrue(isBright)
    }

    @Test
    fun newContact() {
        ready()
        press("New contact")
        waitForText("First name")
        field("First name").performTextInput("Aada")
        field("Phone").performTextInput("044 1")
        picture("edit")
        press("Save")
        waitFor { fake.count("contacts", "display_name = 'Aada'") == 1 }
        // Only the page of a contact has this
        waitForText("Kept in")
        rule.onNodeWithText("044 1").assertExists()
    }

    @Test
    fun leavingAsksFirst() {
        ready()
        press("New contact")
        waitForText("First name")
        field("First name").performTextInput("Aada")
        press("Back")
        rule.onNodeWithText("Leave without saving?").assertExists()
        picture("leave")
        rule.onNode(hasText("Cancel") and hasClickAction()).performClick()
        rule.onNodeWithText("Aada").assertExists()
    }

    private fun deleteAnna() {
        ready()
        rule.onNodeWithText("Anna Virtanen").performTouchInput { longClick() }
        rule.waitForIdle()
        picture("select")
        press("Delete")
        rule.waitForIdle()
        rule.onNodeWithText("Anna Virtanen").assertDoesNotExist()
        // Only hidden so far
        assertEquals(1, fake.count("contacts", "display_name = 'Anna Virtanen'"))
    }

    @Test
    fun deleteAndUndo() {
        deleteAnna()
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Anna Virtanen").assertExists()
        assertEquals(1, fake.count("contacts", "display_name = 'Anna Virtanen'"))
    }

    @Test
    fun deleteForGood() {
        deleteAnna()
        rule.mainClock.advanceTimeBy(20_000)
        waitFor { fake.count("contacts", "display_name = 'Anna Virtanen'") == 0 }
        ready(41)
    }

    @Test
    fun importTwice() {
        ready()
        val text = "BEGIN:VCARD\r\nVERSION:3.0\r\nN:Uusi;Ulla;;;\r\nFN:Ulla Uusi\r\nTEL;TYPE=CELL:045 1\r\nCATEGORIES:Choir\r\nEND:VCARD\r\n"
        val file = Uri.parse("content://files/new.vcf")
        val resolver = shadowOf(app.contentResolver)
        resolver.registerInputStreamSupplier(file) { ByteArrayInputStream(text.toByteArray()) }
        rule.runOnUiThread { app.files.look(file) }
        waitForText("Import 1 contact?")
        picture("import")
        rule.onNode(hasText("Import") and hasClickAction()).performClick()
        ready(43)
        assertEquals(1, fake.count("groups", "title = 'Choir'"))
        rule.runOnUiThread { app.files.look(file) }
        waitForText("All contacts of this file are here already")
        assertEquals(43, fake.count("contacts"))
    }

    @Test
    fun exportHasEverybody() {
        ready()
        val file = Uri.parse("content://files/out.vcf")
        val out = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(file, out)
        rule.runOnUiThread { app.files.export(file, null) }
        waitForText("42 contacts exported")
        assertEquals(42, Regex("BEGIN:VCARD").findAll(out.toString("UTF-8")).count())
    }

    // What happens in the background waits until "Undo" is over
    @Test
    fun undoIsNotTakenAwayByNews() {
        deleteAnna()
        rule.runOnUiThread { app.files.news.trySend("News") }
        rule.waitForIdle()
        rule.onNodeWithText("Undo").performClick()
        waitForText("News")
        rule.onNodeWithText("Anna Virtanen").assertExists()
    }

    private fun openDuplicates() {
        // Joins by the number, although it is written differently
        fake.add("Anna", "V", "+358 40 123 4567")
        rule.runOnUiThread { app.people.refresh() }
        ready(43)
        press("Menu")
        rule.onNodeWithText("Duplicates").performClick()
        waitForText("Same number")
    }

    @Test
    fun joinAndUndo() {
        openDuplicates()
        picture("duplicates")
        // A screen reader tells which pair a button belongs to
        rule.onNode(hasContentDescription("Join Anna V", substring = true) and hasClickAction()).assertExists()
        rule.onNode(hasContentDescription("are not the same", substring = true) and hasClickAction()).assertExists()
        rule.onNode(hasText("Join") and hasClickAction()).performClick()
        ready(42)
        waitForText("No duplicates found")
        rule.onNodeWithText("Undo").performClick()
        ready(43)
        // They can be joined after all
        waitForText("Same number")
        assertEquals(0, fake.count("aggregation_exceptions"))
    }

    @Test
    fun notTheSame() {
        openDuplicates()
        rule.onNode(hasText("Not the same") and hasClickAction()).performClick()
        waitForText("No duplicates found")
        assertEquals(43, fake.count("contacts"))
        assertEquals(1, fake.count("aggregation_exceptions", "type = 2"))
    }

    @Test
    fun separateOnThePageOfTheContact() {
        openDuplicates()
        rule.onNode(hasText("Join") and hasClickAction()).performClick()
        ready(42)
        press("Back")
        rule.onNode(hasText("Anna", substring = true) and hasClickAction()).performClick()
        waitForText("Kept in")
        press("Menu")
        rule.onNodeWithText("Separate").performClick()
        waitForText("Separate this contact?")
        picture("separate")
        rule.onNode(hasText("Separate") and hasClickAction()).performClick()
        ready(43)
        waitForText("Separated into 2 contacts")
        assertEquals(0, fake.count("aggregation_exceptions"))
        rule.onNodeWithText("Undo").performClick()
        ready(42)
        assertEquals(1, fake.count("aggregation_exceptions", "type = 1"))
    }

    // What Android put together by itself would be together again at once
    @Test
    fun nothingToSeparateWithoutAJoin() {
        fake.add("Anna", "Virtanen", "040 123 4567", account = "cloud", with = 1)
        rule.runOnUiThread { app.people.refresh() }
        ready()
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("Kept in")
        press("Menu")
        rule.onNodeWithText("Delete").assertExists()
        rule.onNodeWithText("Separate").assertDoesNotExist()
    }

    @Test
    fun showsACode() {
        ready()
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("Kept in")
        press("Menu")
        rule.onNodeWithText("QR code").performClick()
        waitFor { rule.onAllNodes(hasContentDescription("QR code of Anna Virtanen")).fetchSemanticsNodes().isNotEmpty() }
        picture("code")
    }

    @Test
    @Config(fontScale = 2f)
    fun largeText() {
        ready()
        picture("list-large")
        press("New contact")
        waitForText("First name")
        picture("edit-large")
    }

    // Only the browser goes online, not this app
    @Test
    fun aboutOpensTheBrowser() {
        ready()
        press("Menu")
        rule.onNodeWithText("Settings").performClick()
        rule.waitForIdle()
        val pages = mapOf(
            "Source code on GitHub" to "https://github.com/t0ma5/Contacts",
            "Check for updates" to "https://github.com/t0ma5/Contacts/releases/latest",
        )
        for ((row, address) in pages) {
            rule.onNodeWithText(row).performScrollTo().performClick()
            val opened = shadowOf(rule.activity).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, opened.action)
            assertEquals(address, opened.dataString)
        }
        picture("about")
    }

    @Test
    fun lightSettings() {
        ready()
        press("Menu")
        rule.onNodeWithText("Settings").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Light theme").performClick()
        rule.waitForIdle()
        assertTrue(app.settings.light)
        picture("settings-light")
        press("Back")
        rule.waitForIdle()
        picture("list-light")
    }
}
