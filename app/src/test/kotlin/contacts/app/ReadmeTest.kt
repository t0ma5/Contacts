package contacts.app

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.WRITE_CONTACTS
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import java.io.File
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

// The pictures of the README: the real app with people who don't exist. They are saved in build/screenshots.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h740dp-xhdpi")
class ReadmeTest {
    @get:Rule(order = 0)
    val phone = object : ExternalResource() {
        override fun before() {
            val fake = Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY).get()
            shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(READ_CONTACTS, WRITE_CONTACTS)
            ShadowContentResolver.setSyncAdapterTypes(emptyArray())
            NAMES.forEachIndexed { i, name ->
                val id = fake.add(name.substringBefore(' '), name.substringAfter(' '), "(212) 555-01%02d".format(i), starred = i % 7 == 0)
                fake.row(id, Email.CONTENT_ITEM_TYPE, "data1" to name.lowercase().replace(' ', '.') + "@example.com", "data2" to "1")
            }
            val id = fake.add("Emma", "Lindqvist", "(212) 555-0142", "(646) 555-0117", starred = true)
            fake.db.execSQL("UPDATE rows SET data2 = '3' WHERE data1 = '(646) 555-0117'")
            fake.row(id, Email.CONTENT_ITEM_TYPE, "data1" to "emma@example.com", "data2" to "1")
            fake.row(id, StructuredPostal.CONTENT_ITEM_TYPE, "data4" to "12 Harbor Street", "data9" to "10012", "data7" to "New York", "data2" to "1")
            fake.row(id, Organization.CONTENT_ITEM_TYPE, "data1" to "North Harbor Books", "data4" to "Editor")
            fake.row(id, Event.CONTENT_ITEM_TYPE, "data1" to "1991-06-14", "data2" to "3")
            fake.row(id, Note.CONTENT_ITEM_TYPE, "data1" to "Allergic to nuts")
            fake.db.execSQL("INSERT INTO groups (_id, title) VALUES (1, 'Book club')")
            fake.row(id, GroupMembership.CONTENT_ITEM_TYPE, "data1" to "1")
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = rule.activity.application as ContactsApp

    private fun waitFor(condition: () -> Boolean) {
        rule.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
        rule.waitForIdle()
    }

    private fun waitForText(text: String) = waitFor { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    private fun ready() = waitFor { app.people.rows?.size == NAMES.size + 1 }
    private fun press(label: String) = rule.onNodeWithContentDescription(label).performClick()

    private fun picture(name: String) {
        rule.waitForIdle()
        val file = File(System.getProperty("screenshots")!!, "readme-$name.png").apply { parentFile!!.mkdirs() }
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun search(words: String) {
        press("Search")
        rule.onNode(hasContentDescription("Search") and hasSetTextAction()).performTextInput(words)
        rule.waitForIdle()
    }

    @Test
    fun listAndContact() {
        ready()
        picture("list")
        search("emma l")
        rule.onNodeWithText("Emma Lindqvist").performClick()
        waitForText("Allergic to nuts")
        picture("contact")
        press("Edit")
        waitForText("First name")
        picture("edit")
    }

    @Test
    fun lightSearch() {
        ready()
        rule.runOnUiThread { app.settings.light = true }
        search("ber")
        picture("search-light")
    }

    private companion object {
        val NAMES = listOf(
            "Ada Berg", "Aino Lehto", "Alex Moreau", "Anna Virtanen", "Ben Carter", "Bertha Holm", "Carla Rossi", "Clara Weber", "Daniel Novak",
            "David Okafor", "Elias Koskinen", "Ella Bernard", "Felix Braun", "Grace Miller", "Hanna Laine", "Hugo Lambert", "Ida Nyberg", "Ines Silva",
            "Jonas Falk", "Julia Roberge", "Kaisa Niemi", "Leo Fischer", "Lily Chen", "Maria Costa", "Matti Korhonen", "Nora Jensen", "Oscar Dahl",
            "Paula Vega", "Robert Hill", "Sofia Marin", "Thomas Reed", "Uma Patel", "Viktor Lund", "Yuki Tanaka", "Zoe Alberts",
        )
    }
}
