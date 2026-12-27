// Reading from Android's contacts. Everything here takes time: not on the main thread.
package contacts.app.data

import android.accounts.Account
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.DisplayNameSources
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import java.io.IOException

// One row of the list. name: "Anna Virtanen", nameLast: "Virtanen, Anna".
class Person(
    val id: Long,
    val lookup: String,
    val name: String,
    val nameLast: String,
    val starred: Boolean,
    val photo: String?,
    val numbers: List<String>,
    // E-mails, company and nickname, for the search
    val other: List<String>,
    // The entries it is made of, see Entry
    val entries: List<Long> = emptyList(),
    val emails: List<String> = emptyList(),
    // false: Android shows a number or an e-mail in the place of the name. A company counts as a name.
    val isNamed: Boolean = true,
)

class CantReadException : IOException("Android's contacts don't answer")

inline fun ContentResolver.rows(uri: Uri, columns: Array<String>, where: String? = null, args: Array<String>? = null, order: String? = null, each: (Cursor) -> Unit) {
    val cursor = query(uri, columns, where, args, order) ?: throw CantReadException()
    cursor.use { while (it.moveToNext()) each(it) }
}

fun readPeople(resolver: ContentResolver): List<Person> {
    val numbers = HashMap<Long, MutableList<String>>()
    val other = HashMap<Long, MutableList<String>>()
    val emails = HashMap<Long, MutableList<String>>()
    resolver.rows(
        Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, Data.MIMETYPE, Data.DATA1),
        "${Data.MIMETYPE} IN (?,?,?,?)", arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Organization.CONTENT_ITEM_TYPE, Nickname.CONTENT_ITEM_TYPE),
        Data._ID,
    ) {
        val value = it.getString(2)
        if (!value.isNullOrBlank()) {
            val list = (if (it.getString(1) == Phone.CONTENT_ITEM_TYPE) numbers else other).getOrPut(it.getLong(0)) { ArrayList(2) }
            if (value !in list) list += value
            if (it.getString(1) == Email.CONTENT_ITEM_TYPE) emails.getOrPut(it.getLong(0)) { ArrayList(1) } += value
        }
    }
    val entries = HashMap<Long, MutableList<Long>>()
    resolver.rows(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID), "${RawContacts.DELETED}=0") {
        entries.getOrPut(it.getLong(1)) { ArrayList(1) } += it.getLong(0)
    }
    val people = ArrayList<Person>()
    resolver.rows(
        Contacts.CONTENT_URI,
        arrayOf(Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY, Contacts.DISPLAY_NAME_ALTERNATIVE, Contacts.STARRED, Contacts.PHOTO_THUMBNAIL_URI, Contacts.DISPLAY_NAME_SOURCE),
    ) {
        val id = it.getLong(0)
        val name = it.getString(2).orEmpty()
        people += Person(
            id, it.getString(1).orEmpty(), name, it.getString(3) ?: name, it.getInt(4) != 0, it.getString(5),
            numbers[id].orEmpty(), other[id].orEmpty(), entries[id].orEmpty(), emails[id].orEmpty(), it.getInt(6) >= DisplayNameSources.ORGANIZATION,
        )
    }
    return people
}

private val CardColumns = arrayOf(
    Data._ID, Data.CONTACT_ID, Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.IS_SUPER_PRIMARY,
    Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4, Data.DATA5, Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10,
)

// Up to this many are asked for by number, more than that by reading everything
private const val FEW = 200

// ids: null = all. In the order of their numbers.
fun readCards(context: Context, ids: Collection<Long>? = null): List<Card> {
    if (ids != null && ids.isEmpty()) return emptyList()
    val resolver = context.contentResolver
    val wanted = ids?.toSet()
    // Numbers only, so they can be a part of the question
    fun within(column: String) = wanted?.takeIf { it.size <= FEW }?.let { "$column IN (${it.joinToString(",")})" }

    val accounts = Accounts(context)
    val entries = HashMap<Long, MutableList<Entry>>()
    resolver.rows(
        RawContacts.CONTENT_URI,
        // Not RAW_CONTACT_IS_READ_ONLY: Android has it, but refuses to tell it
        arrayOf(RawContacts._ID, RawContacts.CONTACT_ID, RawContacts.VERSION, RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE),
        listOfNotNull("${RawContacts.DELETED}=0", within(RawContacts.CONTACT_ID)).joinToString(" AND "),
        order = RawContacts._ID,
    ) {
        val name = it.getString(3)
        val type = it.getString(4)
        val account = if (name.isNullOrEmpty() || type.isNullOrEmpty()) null else Account(name, type)
        entries.getOrPut(it.getLong(1)) { ArrayList(1) } += Entry(it.getLong(0), it.getLong(2), account, accounts.canEdit(account))
    }

    val groupNames = HashMap<Long, String>()
    // Those with a system id ("My Contacts") are made by Android or Google itself
    resolver.rows(Groups.CONTENT_URI, arrayOf(Groups._ID, Groups.TITLE), "${Groups.DELETED}=0 AND ${Groups.SYSTEM_ID} IS NULL") {
        it.getString(1)?.let { title -> groupNames[it.getLong(0)] = title }
    }

    val fields = HashMap<Long, MutableList<Field>>()
    val groups = HashMap<Long, MutableSet<String>>()
    resolver.rows(Data.CONTENT_URI, CardColumns, within(Data.CONTACT_ID), order = "${Data.IS_SUPER_PRIMARY} DESC, ${Data._ID}") {
        val contact = it.getLong(1)
        val mime = it.getString(3)
        if (mime == GroupMembership.CONTENT_ITEM_TYPE) {
            groupNames[it.getLong(5)]?.let { title -> groups.getOrPut(contact) { LinkedHashSet() } += title }
        }
        val kind = Kind.of(mime) ?: return@rows
        fun text(column: String) = it.getString(it.getColumnIndexOrThrow(column)).orEmpty()
        val field = Field(
            kind, kind.columns.map(::text),
            kind.typeColumn?.let { column -> text(column).toIntOrNull() } ?: kind.custom,
            kind.labelColumn?.let(::text).orEmpty(),
            it.getLong(0), it.getLong(2), it.getInt(4) != 0,
        )
            .let { found ->
                // Some apps save an address as one text only
                if (kind == Kind.ADDRESS && found.isEmpty) found.copy(values = listOf(text(Data.DATA1)) + found.values.drop(1)) else found
            }
        if (!field.isEmpty) fields.getOrPut(contact) { ArrayList() } += field
    }

    val cards = ArrayList<Card>()
    resolver.rows(
        Contacts.CONTENT_URI, arrayOf(Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY, Contacts.STARRED, Contacts.PHOTO_URI),
        within(Contacts._ID), order = Contacts._ID,
    ) {
        val id = it.getLong(0)
        if (wanted == null || id in wanted) {
            cards += Card(
                id, it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getInt(3) != 0, it.getString(4) != null,
                entries[id].orEmpty(), fields[id].orEmpty(), groups[id].orEmpty().toList(),
            )
        }
    }
    return cards
}

fun contactUri(id: Long): Uri = ContentUris.withAppendedId(Contacts.CONTENT_URI, id)

// The number of a contact changes when Android joins or separates entries. The key finds it again. null: it is gone.
// If it is gone, Android may give another contact with the same name: only for showing, never for changing or deleting.
fun findContact(resolver: ContentResolver, id: Long, lookup: String): Long? {
    val uri = if (lookup.isEmpty()) contactUri(id) else Contacts.getLookupUri(id, lookup)
    resolver.rows(uri, arrayOf(Contacts._ID)) { return it.getLong(0) }
    return null
}

// The contact that these entries belong to now. Unlike findContact it never takes another one with the same name.
fun contactWith(resolver: ContentResolver, entries: Collection<Long>): Long? {
    if (entries.isEmpty()) return null
    resolver.rows(RawContacts.CONTENT_URI, arrayOf(RawContacts.CONTACT_ID), "${RawContacts._ID} IN (${entries.joinToString(",")}) AND ${RawContacts.DELETED}=0") {
        if (!it.isNull(0)) return it.getLong(0)
    }
    return null
}

// The large photo, or the small one if there is no other
fun readPhoto(resolver: ContentResolver, id: Long): ByteArray? = try {
    Contacts.openContactPhotoInputStream(resolver, contactUri(id), true)?.use { it.readBytes() }
} catch (_: IOException) {
    null
}

// Which accounts take changes
class Accounts(context: Context) {
    // Only what Android says for sure. An account that isn't in here has no synchronisation: the phone itself, a SIM card.
    private val types = ContentResolver.getSyncAdapterTypes().filter { it.authority == ContactsContract.AUTHORITY }
    private val readOnly = types.filter { !it.supportsUploading() }.map { it.accountType }.toSet()
    private val uploading = types.filter { it.supportsUploading() }.map { it.accountType }.toSet()

    fun canEdit(account: Account?) = account == null || account.type !in readOnly

    // Synchronised, and it takes changes
    fun uploads(account: Account) = account.type in uploading && account.type !in readOnly
}
