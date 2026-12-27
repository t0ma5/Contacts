// Groups of contacts. Android keeps them for each account by itself: "Choir" of Google and "Choir" of this phone are two
// groups, and a contact can only be in one of its own account. Here they are one, by their name.
// Everything here takes time: not on the main thread.
package contacts.app.data

import android.accounts.Account
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.icu.text.Collator
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts

// parts: the groups of Android with this name. members: the numbers of the contacts.
class ContactGroup(val title: String, val parts: List<Part>, val members: Set<Long>) {
    class Part(val id: Long, val account: Account?, val canEdit: Boolean)

    // Some apps have groups that only they may change
    val canEdit get() = parts.all { it.canEdit }
}

// An entry in a group: what is needed to put it back
class Membership(val entry: Long, val account: Account?)

// Android refuses more than 500 changes at once
private const val MOST = 400

private fun accountOf(name: String?, type: String?) = if (name.isNullOrEmpty() || type.isNullOrEmpty()) null else Account(name, type)

fun readGroups(context: Context): List<ContactGroup> {
    val resolver = context.contentResolver
    val accounts = Accounts(context)
    val parts = LinkedHashMap<String, MutableList<ContactGroup.Part>>()
    // Those with a system id ("My Contacts") are made by Android or Google itself
    resolver.rows(
        Groups.CONTENT_URI, arrayOf(Groups._ID, Groups.TITLE, Groups.ACCOUNT_NAME, Groups.ACCOUNT_TYPE, Groups.GROUP_IS_READ_ONLY),
        "${Groups.DELETED}=0 AND ${Groups.SYSTEM_ID} IS NULL", order = Groups._ID,
    ) {
        val title = it.getString(1)?.trim().orEmpty()
        val account = accountOf(it.getString(2), it.getString(3))
        if (title.isNotEmpty()) parts.getOrPut(title) { ArrayList(1) } += ContactGroup.Part(it.getLong(0), account, it.getInt(4) == 0 && accounts.canEdit(account))
    }
    if (parts.isEmpty()) return emptyList()
    val members = HashMap<Long, MutableSet<Long>>()
    resolver.rows(Data.CONTENT_URI, arrayOf(GroupMembership.GROUP_ROW_ID, Data.CONTACT_ID), "${Data.MIMETYPE}=?", arrayOf(GroupMembership.CONTENT_ITEM_TYPE)) {
        members.getOrPut(it.getLong(0)) { HashSet() } += it.getLong(1)
    }
    val collator = Collator.getInstance()
    return parts.map { (title, same) -> ContactGroup(title, same, same.flatMapTo(HashSet<Long>()) { members[it.id].orEmpty() }) }.sortedWith { a, b -> collator.compare(a.title, b.title) }
}

private fun Context.write(operations: List<ContentProviderOperation>) {
    for (some in operations.chunked(MOST)) contentResolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(some))
}

// The rows that put these entries in these groups: number of the row and its entry
private fun membershipRows(context: Context, groups: List<Long>, entries: Collection<Long>?): List<Pair<Long, Long>> {
    val rows = ArrayList<Pair<Long, Long>>()
    if (groups.isEmpty()) return rows
    for (some in entries?.chunked(MOST) ?: listOf(null)) {
        val where = "${Data.MIMETYPE}=? AND ${GroupMembership.GROUP_ROW_ID} IN (${groups.joinToString(",")})" +
            if (some == null) "" else " AND ${Data.RAW_CONTACT_ID} IN (${some.joinToString(",")})"
        context.contentResolver.rows(Data.CONTENT_URI, arrayOf(Data._ID, Data.RAW_CONTACT_ID), where, arrayOf(GroupMembership.CONTENT_ITEM_TYPE)) { rows += it.getLong(0) to it.getLong(1) }
    }
    return rows
}

private fun accountsOf(context: Context, entries: Collection<Long>): Map<Long, Account?> {
    val accounts = HashMap<Long, Account?>()
    for (some in entries.chunked(MOST)) {
        context.contentResolver.rows(
            RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE),
            "${RawContacts._ID} IN (${some.joinToString(",")}) AND ${RawContacts.DELETED}=0",
        ) { accounts[it.getLong(0)] = accountOf(it.getString(1), it.getString(2)) }
    }
    return accounts
}

// An empty one, where new contacts go
fun addGroup(context: Context, title: String) {
    GroupFinder(context, newPlace(context).account).find(title.trim())
}

// added: what is new in the group. refused: how many contacts can't be in one, because only another app may change them or
// because Android allows no new group in their account.
class Added(val added: List<Membership>, val refused: Int)

// contacts: the entries of each
fun addToGroup(context: Context, title: String, contacts: List<List<Long>>): Added {
    val accounts = Accounts(context)
    val there = accountsOf(context, contacts.flatten())
    val groups = readGroups(context).find { it.title == title.trim() }?.parts.orEmpty().map { it.id }
    val inIt = membershipRows(context, groups, there.keys).mapTo(HashSet()) { it.second }
    val new = ArrayList<Membership>()
    var refused = 0
    for (entries in contacts) {
        if (entries.any { it in inIt }) continue
        // The first one that can be changed gets what is new, as with everything else
        val home = entries.firstOrNull { it in there && accounts.canEdit(there[it]) }
        if (home == null) refused++ else new += Membership(home, there[home])
    }
    val done = putBack(context, title, new)
    return Added(done, refused + new.size - done.size)
}

// Each in the group of its own account. That one is made if it isn't there. Android 16 can refuse that on the phone itself,
// as it does with new contacts. Returns those that are in it now.
fun putBack(context: Context, title: String, members: List<Membership>): List<Membership> {
    val groups = members.map { it.account }.distinct().associateWith { GroupFinder(context, it).findOrNull(title.trim()) }
    val possible = members.filter { groups[it.account] != null }
    context.write(
        possible.map { member ->
            ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValue(Data.MIMETYPE, GroupMembership.CONTENT_ITEM_TYPE)
                .withValue(Data.RAW_CONTACT_ID, member.entry)
                .withValue(GroupMembership.GROUP_ROW_ID, groups[member.account])
                .build()
        },
    )
    return possible
}

// Returns what was taken out. The contacts stay.
fun takeOut(context: Context, group: ContactGroup, entries: Collection<Long>): List<Membership> {
    val accounts = Accounts(context)
    val there = accountsOf(context, entries)
    val rows = membershipRows(context, group.parts.filter { it.canEdit }.map { it.id }, entries).filter { (_, entry) -> entry in there && accounts.canEdit(there[entry]) }
    context.write(rows.map { (row, _) -> ContentProviderOperation.newDelete(ContentUris.withAppendedId(Data.CONTENT_URI, row)).build() })
    return rows.map { (_, entry) -> Membership(entry, there[entry]) }
}

fun renameGroup(context: Context, group: ContactGroup, title: String) {
    val values = ContentValues().apply { put(Groups.TITLE, title.trim()) }
    context.write(group.parts.map { ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Groups.CONTENT_URI, it.id)).withValues(values).build() })
}

// accounts: where there was one with this name, also without anybody in it
class RemovedGroup(val title: String, val accounts: List<Account?>, val members: List<Membership>)

fun removeGroup(context: Context, group: ContactGroup): RemovedGroup {
    val entries = membershipRows(context, group.parts.map { it.id }, null).map { it.second }
    val there = accountsOf(context, entries)
    context.write(group.parts.map { ContentProviderOperation.newDelete(ContentUris.withAppendedId(Groups.CONTENT_URI, it.id)).build() })
    return RemovedGroup(group.title, group.parts.map { it.account }.distinct(), entries.filter { it in there }.distinct().map { Membership(it, there[it]) })
}

// false: Android doesn't allow all of it again
fun undoRemove(context: Context, removed: RemovedGroup): Boolean {
    val made = removed.accounts.count { GroupFinder(context, it).findOrNull(removed.title) != null }
    return putBack(context, removed.title, removed.members).size == removed.members.size && made == removed.accounts.size
}
