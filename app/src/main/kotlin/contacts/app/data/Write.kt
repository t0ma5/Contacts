// Writing to Android's contacts. Everything here takes time: not on the main thread.
package contacts.app.data

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.RawContacts.DefaultAccount
import android.provider.ContactsContract.RawContacts.DefaultAccount.DefaultAccountAndState
import android.util.Log
import contacts.app.R
import java.io.IOException

// Where new contacts go. online: an account that is not only on this phone.
class Place(val account: Account?, val online: Boolean)

// The phone itself, whenever Android allows it. From Android 16 on an app may not do that while the default
// for new contacts is an online account: Android would refuse the contact. Then it goes where Android wants it,
// and the screens say so.
fun newPlace(context: Context): Place {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        try {
            val default = DefaultAccount.getDefaultAccountForNewContacts(context.contentResolver)
            val account = default.account
            if (default.state == DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD && account != null) return Place(account, true)
        } catch (e: RuntimeException) {
            // No answer: the phone doesn't have this rule
            Log.w("Contacts", "No default account", e)
        }
    }
    return Place(phoneAccount(context), false)
}

// Some makers give the contacts of the phone an account of their own, for the others it is null
private fun phoneAccount(context: Context): Account? {
    val name = RawContacts.getLocalAccountName(context)
    val type = RawContacts.getLocalAccountType(context)
    return if (name.isNullOrEmpty() || type.isNullOrEmpty()) null else Account(name, type)
}

// "This phone", "Google, anna@example.com"
fun placeName(context: Context, account: Account?): String {
    if (account == null || account == phoneAccount(context)) return context.getString(R.string.this_phone)
    val app = AccountManager.get(context).authenticatorTypes.find { it.type == account.type }
        ?.let { context.packageManager.getText(it.packageName, it.labelId, null) }
        ?.toString()
    return if (app == null || app == account.name) account.name else context.getString(R.string.account_name, app, account.name)
}

// Another app changed the contact after it was read
class ChangedMeanwhileException : IOException()

sealed interface PhotoChange {
    object Keep : PhotoChange
    object Remove : PhotoChange
    class New(val jpeg: ByteArray) : PhotoChange
}

private fun Field.toValues() = ContentValues().apply {
    kind.columns.forEachIndexed { i, column -> put(column, values[i].trim().ifEmpty { null }) }
    kind.typeColumn?.let { put(it, type) }
    kind.labelColumn?.let { put(it, label.trim().takeIf { type == kind.custom && label.isNotBlank() }) }
}

private fun dataUri(id: Long) = ContentUris.withAppendedId(Data.CONTENT_URI, id)

private class Batch {
    val operations = ArrayList<ContentProviderOperation>()

    // Returns the place of the new entry in the results, for the rows that belong to it
    fun newEntry(account: Account?, starred: Boolean = false): Int {
        operations += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_NAME, account?.name)
            .withValue(RawContacts.ACCOUNT_TYPE, account?.type)
            .withValue(RawContacts.STARRED, if (starred) 1 else 0)
            .build()
        return operations.lastIndex
    }

    fun row(newEntry: Int?, entry: Long?, mime: String, values: ContentValues) {
        val insert = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.MIMETYPE, mime).withValues(values)
        if (newEntry != null) insert.withValueBackReference(Data.RAW_CONTACT_ID, newEntry) else insert.withValue(Data.RAW_CONTACT_ID, entry)
        operations += insert.build()
    }
}

// The contact of an entry that was just saved. 0 if Android doesn't tell: that is no reason to say it was not saved,
// because then the user would save it twice.
private fun contactOf(resolver: ContentResolver, entries: List<Long>): Long = try {
    contactWith(resolver, entries) ?: 0
} catch (e: Exception) {
    Log.w("Contacts", "Saved, but not found", e)
    0
}

private fun photoValues(jpeg: ByteArray) = ContentValues().apply {
    put(Photo.PHOTO, jpeg)
    put(Data.IS_PRIMARY, 1)
    put(Data.IS_SUPER_PRIMARY, 1)
}

// Returns the number of the new contact's entry
fun addContact(context: Context, place: Place, fields: List<Field>, photo: ByteArray?, starred: Boolean = false, groups: List<Long> = emptyList()): Long {
    val batch = Batch()
    val at = batch.newEntry(place.account, starred)
    for (field in fields) {
        if (field.isEmpty) continue
        val values = field.toValues()
        if (field.first) {
            values.put(Data.IS_PRIMARY, 1)
            values.put(Data.IS_SUPER_PRIMARY, 1)
        }
        batch.row(at, null, field.kind.mime, values)
    }
    for (group in groups) batch.row(at, null, GroupMembership.CONTENT_ITEM_TYPE, ContentValues().apply { put(GroupMembership.GROUP_ROW_ID, group) })
    if (photo != null) batch.row(at, null, Photo.CONTENT_ITEM_TYPE, photoValues(photo))
    val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, batch.operations)
    return ContentUris.parseId(results[at].uri ?: throw CantReadException())
}

// card: as it was read, null = a new contact. before: the fields that were shown, after: what they are now.
// Only what differs is written, all at once or not at all. Returns the number of the contact,
// 0 if it is saved but Android doesn't tell its number.
// force: it was changed by another app meanwhile, and the user wants this version.
fun saveContact(context: Context, card: Card?, before: List<Field>, after: List<Field>, photo: PhotoChange, force: Boolean = false): Long {
    val resolver = context.contentResolver
    val newPhoto = (photo as? PhotoChange.New)?.jpeg
    val now = if (force && card != null) contactWith(resolver, card.entries.map { it.id })?.let { readCards(context, listOf(it)).firstOrNull() } else card
    if (now == null) return contactOf(resolver, listOf(addContact(context, newPlace(context), after, newPhoto, card?.starred == true)))

    val there = now.fields.mapTo(HashSet()) { it.id }
    val editable = now.entries.filter { it.canEdit }.mapTo(HashSet()) { it.id }
    val batch = Batch()
    val touched = HashSet<Long>()
    val rows = ArrayList<ContentProviderOperation>()

    // The same number can be in two accounts and is shown once: both are changed
    fun twins(field: Field) = now.fields.filter { it.entry in editable && (it.id == field.id || it.sameAs(field)) }

    val kept = after.filter { it.id != 0L && !it.isEmpty }.associateBy { it.id }
    val fresh = after.filterTo(ArrayList()) { it.id == 0L && !it.isEmpty }
    for (old in before) {
        val new = kept[old.id]
        if (new != null && old.id !in there) {
            // Another app took it away. It comes back only if the user changed it.
            if (!new.sameAs(old)) fresh += new
            continue
        }
        if (new != null && new.sameAs(old)) continue
        for (twin in twins(old)) {
            touched += twin.entry
            rows += if (new == null) {
                ContentProviderOperation.newDelete(dataUri(twin.id)).build()
            } else {
                val values = new.toValues()
                // Of several names Android shows this one
                if (new.kind == Kind.NAME && now.entries.size > 1) values.put(Data.IS_SUPER_PRIMARY, 1)
                ContentProviderOperation.newUpdate(dataUri(twin.id)).withValues(values).build()
            }
        }
    }

    // Android can't change contacts of some apps. What is new goes to an entry beside theirs.
    val home = now.home
    var newEntry: Int? = null
    if (home == null && (fresh.isNotEmpty() || newPhoto != null)) {
        val at = batch.newEntry(newPlace(context).account, now.starred)
        newEntry = at
        for (other in now.entries) {
            batch.operations += ContentProviderOperation.newUpdate(AggregationExceptions.CONTENT_URI)
                .withValue(AggregationExceptions.TYPE, AggregationExceptions.TYPE_KEEP_TOGETHER)
                .withValueBackReference(AggregationExceptions.RAW_CONTACT_ID1, at)
                .withValue(AggregationExceptions.RAW_CONTACT_ID2, other.id)
                .build()
        }
    }
    batch.operations += rows
    for (field in fresh) {
        val values = field.toValues()
        if (field.kind == Kind.NAME && now.entries.isNotEmpty()) values.put(Data.IS_SUPER_PRIMARY, 1)
        batch.row(newEntry, home?.id, field.kind.mime, values)
    }
    if (photo != PhotoChange.Keep) {
        for (entry in editable) {
            batch.operations += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection("${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE}=?", arrayOf(entry.toString(), Photo.CONTENT_ITEM_TYPE))
                .build()
        }
        touched += editable
    }
    if (newPhoto != null) batch.row(newEntry, home?.id, Photo.CONTENT_ITEM_TYPE, photoValues(newPhoto))
    if (batch.operations.isEmpty()) return now.id
    if (home != null) touched += home.id

    // First of all, so nothing is written if it fails
    val checks = if (force) emptyList() else now.entries.filter { it.id in touched }.map {
        ContentProviderOperation.newAssertQuery(ContentUris.withAppendedId(RawContacts.CONTENT_URI, it.id))
            .withSelection("${RawContacts.VERSION}=?", arrayOf(it.version.toString()))
            .withExpectedCount(1)
            .build()
    }
    // The places that others refer to must not move, so with a new entry (then nothing else is touched) there are no checks
    val operations = if (newEntry == null) ArrayList(checks + batch.operations) else batch.operations
    try {
        resolver.applyBatch(ContactsContract.AUTHORITY, operations)
    } catch (e: OperationApplicationException) {
        Log.w("Contacts", "Changed meanwhile", e)
        throw ChangedMeanwhileException()
    }
    return contactOf(resolver, listOfNotNull(home?.id).ifEmpty { now.entries.map { it.id } })
}

fun star(resolver: ContentResolver, id: Long, on: Boolean) =
    resolver.update(contactUri(id), ContentValues().apply { put(Contacts.STARRED, if (on) 1 else 0) }, null, null) > 0

// For good. By its entries: if they are gone or belong to another contact by now, nobody else is deleted instead.
// Returns false if something of it is still there.
fun removeContact(resolver: ContentResolver, entries: List<Long>): Boolean {
    if (entries.isEmpty()) return false
    val operations = entries.mapTo(ArrayList()) { ContentProviderOperation.newDelete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, it)).build() }
    resolver.applyBatch(ContactsContract.AUTHORITY, operations)
    return contactWith(resolver, entries) == null
}

// The groups with these names in that account, new ones are made
class GroupFinder(private val context: Context, private val account: Account?) {
    private val known = HashMap<String, Long>()

    init {
        context.contentResolver.rows(
            Groups.CONTENT_URI, arrayOf(Groups._ID, Groups.TITLE, Groups.ACCOUNT_NAME, Groups.ACCOUNT_TYPE),
            "${Groups.DELETED}=0 AND ${Groups.SYSTEM_ID} IS NULL",
        ) {
            if (it.getString(2)?.ifEmpty { null } == account?.name && it.getString(3)?.ifEmpty { null } == account?.type) known.putIfAbsent(it.getString(1)?.trim().orEmpty(), it.getLong(0))
        }
    }

    // A contact without its group is better than none
    fun findOrNull(title: String): Long? = try {
        find(title)
    } catch (e: Exception) {
        Log.w("Contacts", "No group", e)
        null
    }

    fun find(title: String): Long = known.getOrPut(title) {
        val values = ContentValues().apply {
            put(Groups.TITLE, title)
            put(Groups.ACCOUNT_NAME, account?.name)
            put(Groups.ACCOUNT_TYPE, account?.type)
            // Otherwise some contact apps don't show who is in it
            put(Groups.GROUP_VISIBLE, 1)
        }
        ContentUris.parseId(context.contentResolver.insert(Groups.CONTENT_URI, values) ?: throw CantReadException())
    }
}
