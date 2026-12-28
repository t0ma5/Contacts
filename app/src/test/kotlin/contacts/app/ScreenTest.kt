package contacts.app

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowSystemClock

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
    private fun clickable(text: String) = rule.onNode(hasText(text) and hasClickAction())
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
        // Not quite: it is in the bin
        waitFor { app.keeping.inBin?.size == 1 }
        press("Menu")
        clickable("Bin").performClick()
        waitForText("Deleted for good in 30 days")
        picture("bin")
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("040 123 4567")
        picture("bin-one")
        clickable("Restore").performClick()
        ready(42)
        waitForText("The bin is empty")
        assertEquals(1, fake.count("contacts", "display_name = 'Anna Virtanen' AND starred = 1"))
    }

    @Test
    fun emptyTheBin() {
        deleteAnna()
        rule.mainClock.advanceTimeBy(20_000)
        waitFor { app.keeping.inBin?.size == 1 }
        press("Menu")
        clickable("Bin").performClick()
        waitForText("Deleted for good in 30 days")
        press("Menu")
        clickable("Empty bin").performClick()
        waitForText("Delete 1 contact?")
        // Nothing happens before the yes
        assertEquals(1, app.keeping.bin.all().size)
        clickable("Delete").performClick()
        waitForText("The bin is empty")
        assertEquals(0, app.keeping.bin.all().size)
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

    private fun open(text: String) {
        val file = Uri.parse("content://files/some.vcf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(file) { ByteArrayInputStream(text.toByteArray()) }
        rule.runOnUiThread { app.files.look(file) }
    }

    private fun card(name: String, vararg lines: String) =
        (listOf("BEGIN:VCARD", "VERSION:3.0", "N:${name.substringAfter(' ')};${name.substringBefore(' ')};;;", "FN:$name") + lines + "END:VCARD").joinToString("\r\n", postfix = "\r\n")

    @Test
    fun importSome() {
        ready()
        open(card("Matti Korhonen", "TEL:050 765 4321") + card("Anna Virtanen", "TEL:040 123 4567", "NOTE:Sings") + card("Ulla Uusi", "TEL:045 1") + card("Olli Uusi", "TEL:045 2"))
        waitForText("Import 3 contacts?")
        // Why Anna counts as new
        rule.onNodeWithText("Is here, but without: Sings").assertExists()
        rule.onNodeWithText("Matti Korhonen").assertDoesNotExist()
        picture("import-some")
        rule.onNodeWithText("Anna Virtanen").performClick()
        rule.onNodeWithText("Olli Uusi").performClick()
        waitForText("Import 1 contact?")
        clickable("Import").performClick()
        ready(43)
        waitForText("1 contact imported")
        assertEquals(1, fake.count("contacts", "display_name = 'Ulla Uusi'"))
        assertEquals(0, fake.count("contacts", "display_name = 'Olli Uusi'"))
        assertEquals(1, fake.count("contacts", "display_name = 'Anna Virtanen'"))
    }

    @Test
    fun importNothing() {
        ready()
        open(card("Ulla Uusi", "TEL:045 1") + card("Olli Uusi", "TEL:045 2"))
        waitForText("Import 2 contacts?")
        // The first row is for all of them
        rule.onNode(hasText("All") and hasClickAction()).performClick()
        waitForText("Import 0 contacts?")
        clickable("Import").assertIsNotEnabled()
        clickable("Cancel").performClick()
        waitForText("Anna Virtanen")
        assertEquals(42, fake.count("contacts"))
    }

    private fun openAnna() {
        ready()
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("Kept in")
    }

    @Test
    fun hideEditAndShow() {
        openAnna()
        press("Menu")
        clickable("Hide").performClick()
        waitForText("Hide 1 contact?")
        picture("hide")
        clickable("Hide").performClick()
        // The page closes by itself
        ready(41)
        waitForText("1 contact is hidden. You find it in the menu of the list.")
        assertEquals(0, fake.count("contacts", "display_name = 'Anna Virtanen'"))
        press("Menu")
        clickable("Hidden contacts").performClick()
        waitForText("Anna Virtanen")
        picture("hidden")
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("Only in this app")
        press("Edit")
        waitForText("First name")
        rule.onNodeWithText("040 123 4567").performTextInput("9")
        press("Save")
        waitForText("Only in this app")
        // Nothing of it goes to Android
        assertEquals(41, fake.count("contacts"))
        assertTrue(app.keeping.hidden.all().single().card.of(contacts.app.data.Kind.PHONE).single().value.contains("9"))
        press("Menu")
        clickable("Show again").performClick()
        ready(42)
        waitForText("No hidden contacts")
        assertEquals(1, fake.count("contacts", "display_name = 'Anna Virtanen' AND starred = 1"))
    }

    // As on a phone with a PIN
    private fun withScreenLock() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        rule.runOnUiThread { app.lock.back() }
    }

    private fun hideAnna() {
        openAnna()
        press("Menu")
        clickable("Hide").performClick()
        waitForText("Hide 1 contact?")
        clickable("Hide").performClick()
        ready(41)
    }

    private fun unlock() {
        waitFor { ShadowBiometricPrompt.getCurrentPrompt() != null }
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
    }

    @Test
    fun hiddenOnesAreLocked() {
        withScreenLock()
        hideAnna()
        press("Menu")
        clickable("Hidden contacts").performClick()
        waitForText("Your hidden contacts are locked.")
        rule.onNodeWithText("Anna Virtanen").assertDoesNotExist()
        picture("locked")
        // Closed by the user: it stays locked, and the button asks again
        waitFor { ShadowBiometricPrompt.getCurrentPrompt() != null }
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "")
        rule.waitForIdle()
        rule.onNodeWithText("Anna Virtanen").assertDoesNotExist()
        clickable("Unlock").performClick()
        unlock()
        waitForText("Anna Virtanen")
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("Only in this app")
        // A short call, then back
        rule.runOnUiThread { app.lock.left() }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        rule.runOnUiThread { app.lock.back() }
        waitForText("Only in this app")
        // Left for longer
        rule.runOnUiThread { app.lock.left() }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        rule.runOnUiThread { app.lock.back() }
        waitForText("Your hidden contacts are locked.")
        rule.onNodeWithText("040 123 4567").assertDoesNotExist()
        unlock()
        // The same page as before
        waitForText("040 123 4567")
    }

    // "What to share?" was open when the app was left. It must not come up over the list later.
    @Test
    fun noBoxOutlivesTheLock() {
        fake.row(1, Email.CONTENT_ITEM_TYPE, "data1" to "anna@example.com", "data2" to "1")
        withScreenLock()
        hideAnna()
        press("Menu")
        clickable("Hidden contacts").performClick()
        unlock()
        waitForText("Anna Virtanen")
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("Only in this app")
        press("Menu")
        clickable("Share").performClick()
        waitForText("What to share?")
        rule.runOnUiThread { app.lock.left() }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        rule.runOnUiThread { app.lock.back() }
        waitForText("Your hidden contacts are locked.")
        rule.onNodeWithText("What to share?").assertDoesNotExist()
        press("Back")
        press("Back")
        // The first one in the list now
        waitForText("Bea 0 Test")
        rule.onNodeWithText("What to share?").assertDoesNotExist()
        rule.onNodeWithText("anna@example.com").assertDoesNotExist()
    }

    // The bin, the settings and a file with everybody must not be a way around it
    @Test
    fun noWayAroundTheLock() {
        withScreenLock()
        hideAnna()
        // Only this thread may ask the rule for it
        val app = app
        rule.runOnUiThread {
            app.scope.launch {
                withContext(Dispatchers.IO) { app.keeping.throwAwayHidden(app.keeping.hidden.all().single().id) }
                app.keeping.read()
            }
        }
        waitFor { app.keeping.inBin?.size == 1 }
        press("Menu")
        clickable("Bin").performClick()
        waitForText("1 hidden contact is in the bin too")
        rule.onNodeWithText("Anna Virtanen").assertDoesNotExist()
        picture("bin-locked")
        clickable("Unlock").performClick()
        unlock()
        waitForText("Anna Virtanen")
        rule.onNodeWithText("Anna Virtanen").performClick()
        waitForText("040 123 4567")
        clickable("Restore").performClick()
        waitFor { app.keeping.hiddenRows?.size == 1 }
        rule.runOnUiThread { app.lock.left() }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        rule.runOnUiThread { app.lock.back() }
        waitForText("The bin is empty")
        press("Back")

        press("Menu")
        clickable("Export").performClick()
        waitFor { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertNull(shadowOf(rule.activity).nextStartedActivity)
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "")
        rule.waitForIdle()
        assertNull(shadowOf(rule.activity).nextStartedActivity)

        press("Menu")
        clickable("Settings").performClick()
        rule.onNodeWithText("Lock hidden contacts").performScrollTo().performClick()
        waitFor { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertTrue(app.settings.lockHidden)
        unlock()
        waitFor { !app.settings.lockHidden }
    }

    @Test
    fun iconOnTheHomeScreen() {
        openAnna()
        press("Menu")
        clickable("Add to home screen").performClick()
        waitForText("What does the icon open?")
        picture("to-home")
        clickable("This contact").performClick()
        val manager = app.getSystemService(ShortcutManager::class.java)
        waitFor { manager.pinnedShortcuts.size == 1 }
        assertEquals("Anna Virtanen", manager.pinnedShortcuts.single().shortLabel)
        // Hidden: the name goes from the home screen too
        press("Menu")
        clickable("Hide").performClick()
        waitForText("Hide 1 contact?")
        clickable("Hide").performClick()
        ready(41)
        waitFor { manager.pinnedShortcuts.single().shortLabel == "Contact" }
    }

    @Test
    fun numbersWithoutACountry() {
        ready()
        press("Menu")
        clickable("Clean up").performClick()
        waitForText("No duplicates found")
        clickable("No country code").performScrollTo().performClick()
        clickable("Country").performClick()
        waitForText("Afghanistan")
        field("Search").performTextInput("finl")
        rule.waitForIdle()
        clickable("Finland").performClick()
        waitForText("Change 2 numbers?")
        picture("country")
        rule.onNodeWithText("Matti Korhonen").performClick()
        waitForText("Change 1 number?")
        clickable("Change").performClick()
        waitForText("1 number changed")
        waitFor { fake.count("rows", "replace(data1, ' ', '') = '+358401234567'") == 1 }
        assertEquals(1, fake.count("rows", "data1 = '050 765 4321'"))
        rule.onNodeWithText("Undo").performClick()
        waitFor { fake.count("rows", "data1 = '040 123 4567'") == 1 }
        waitForText("Anna Virtanen")
    }

    // It must not become a contact for all apps, not even on a new phone
    @Test
    fun hiddenOnesSurviveInAFile() {
        openAnna()
        // Only this thread may ask the rule for it
        val app = app
        rule.runOnUiThread {
            app.scope.launch {
                withContext(Dispatchers.IO) { app.keeping.hide(listOf(1)) }
                app.keeping.read()
                app.people.read()
            }
        }
        ready(41)
        val file = Uri.parse("content://files/out.vcf")
        val out = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(file, out)
        rule.runOnUiThread { app.files.export(file, null) }
        waitForText("42 contacts exported")
        val text = out.toString("UTF-8")
        // Here already, although hidden
        open(text)
        waitForText("All contacts of this file are here already")
        app.keeping.hidden.remove(app.keeping.hidden.all().single().id)
        open(text)
        waitForText("Import 1 contact?")
        rule.onNodeWithText("Hidden · 040 123 4567").assertExists()
        clickable("Import").performClick()
        waitFor { app.keeping.hiddenRows?.size == 1 }
        assertEquals(41, fake.count("contacts"))
        // The user can leave them out
        app.settings.hiddenInFiles = false
        val second = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(file, second)
        rule.runOnUiThread { app.files.export(file, null) }
        waitForText("41 contacts exported")
        assertFalse("Anna" in second.toString("UTF-8"))
    }

    @Test
    fun groups() {
        ready()
        clickable("Groups").performClick()
        waitForText("No groups yet")
        press("New group")
        waitForText("Name of the group")
        clickable("Create").performClick()
        waitForText("Type a name")
        field("Name of the group").performTextInput("Choir")
        clickable("Create").performClick()
        // It is opened at once
        waitForText("Nobody in this group")
        clickable("Add contacts").performClick()
        waitForText("0 selected")
        rule.onNodeWithText("Anna Virtanen").performClick()
        press("Search")
        field("Search").performTextInput("matti")
        rule.waitForIdle()
        rule.onNodeWithText("Matti Korhonen").performClick()
        press("Close search")
        // Also the one that the search didn't show
        waitForText("2 selected")
        picture("members")
        press("Add to Choir")
        waitFor { app.people.groups.single().members.size == 2 }
        waitForText("Matti Korhonen")
        picture("group")
        rule.onNodeWithText("Matti Korhonen").performTouchInput { longClick() }
        rule.waitForIdle()
        press("Menu")
        clickable("Remove from group").performClick()
        waitFor { app.people.groups.single().members == setOf(1L) }
        waitForText("Removed from Choir")
        rule.onNodeWithText("Undo").performClick()
        waitFor { app.people.groups.single().members.size == 2 }
        press("Menu")
        clickable("Rename").performClick()
        waitForText("Rename group")
        rule.onNode(hasText("Choir") and hasSetTextAction()).performTextReplacement("Old choir")
        clickable("Rename").performClick()
        waitForText("Old choir")
        press("Back")
        waitForText("2 contacts")
        picture("groups")
        rule.onNodeWithText("Old choir").performClick()
        waitForText("Matti Korhonen")
        press("Menu")
        clickable("Delete group").performClick()
        waitForText("No groups yet")
        // Nobody is gone
        assertEquals(42, fake.count("contacts"))
        rule.onNodeWithText("Undo").performClick()
        waitForText("2 contacts")
    }

    @Test
    fun groupsOfAContact() {
        fake.db.execSQL("INSERT INTO groups (_id, title) VALUES (1, 'Choir'), (2, 'Family')")
        fake.row(1, GroupMembership.CONTENT_ITEM_TYPE, "data1" to "1")
        rule.runOnUiThread { app.people.refresh() }
        waitFor { app.people.groups.size == 2 }
        openAnna()
        rule.onNodeWithText("Choir").assertExists()
        press("Menu")
        clickable("Groups").performClick()
        waitForText("New group")
        picture("groups-box")
        clickable("Choir").performClick()
        clickable("Family").performClick()
        clickable("Done").performClick()
        waitFor { app.people.groups.map { it.members.size } == listOf(0, 1) }
        waitForText("Family")
        rule.onNodeWithText("Choir").assertDoesNotExist()
    }

    @Test
    fun shareOnlyTheNumber() {
        fake.row(1, Email.CONTENT_ITEM_TYPE, "data1" to "anna@example.com", "data2" to "1")
        fake.db.execSQL("INSERT INTO groups (_id, title) VALUES (1, 'Difficult people')")
        fake.row(1, GroupMembership.CONTENT_ITEM_TYPE, "data1" to "1")
        openAnna()
        press("Menu")
        clickable("Share").performClick()
        waitForText("What to share?")
        picture("share")
        rule.onNode(hasText("anna@example.com") and isToggleable()).performClick()
        clickable("Share").performClick()
        waitFor { File(app.cacheDir, "share").walk().any { it.extension == "vcf" } }
        waitFor { shadowOf(rule.activity).peekNextStartedActivity() != null }
        assertEquals(Intent.ACTION_CHOOSER, shadowOf(rule.activity).nextStartedActivity.action)
        val text = File(app.cacheDir, "share").walk().single { it.extension == "vcf" }.readText()
        assertTrue(text, "040 123 4567" in text && "Virtanen" in text)
        // Neither what was left out nor what the user thinks of her
        assertFalse(text, "anna@example.com" in text || "Difficult" in text || "STARRED" in text)
    }

    @Test
    fun cleanUpLists() {
        fake.add("Nora", "Numberless")
        val nameless = fake.add("", "", "044 9")
        fake.db.execSQL("DELETE FROM rows WHERE raw_contact_id = $nameless AND mimetype = '${StructuredName.CONTENT_ITEM_TYPE}'")
        rule.runOnUiThread { app.people.refresh() }
        ready(44)
        press("Menu")
        clickable("Clean up").performClick()
        waitForText("No duplicates found")
        clickable("No number").performClick()
        waitForText("Nora Numberless")
        rule.onNodeWithText("Anna Virtanen").assertDoesNotExist()
        rule.onNodeWithText("044 9").assertDoesNotExist()
        picture("clean")
        clickable("No name").performClick()
        waitForText("044 9")
        rule.onNodeWithText("Nora Numberless").assertDoesNotExist()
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
        rule.onNodeWithText("Clean up").performClick()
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
        clickable("Choose what is in it").performClick()
        waitForText("What is in the code?")
        rule.onNode(hasText("040 123 4567") and isToggleable()).performClick()
        clickable("Done").performClick()
        // Only the name is left, and it can be changed again
        waitFor { rule.onAllNodes(hasText("What is in the code?")).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithContentDescription("QR code of Anna Virtanen").assertExists()
        clickable("Choose what is in it").assertExists()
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
