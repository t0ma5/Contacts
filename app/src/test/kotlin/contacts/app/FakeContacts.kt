package contacts.app

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import java.io.FileNotFoundException

// What Android 16 tells about each table, as far as it is of use here, from its ContactsProvider2. Any other column is an
// error there, even if the table has it. This list must not be made longer without a look at that file.
private val Told = mapOf(
    "raw_contacts" to setOf("_id", "contact_id", "deleted", "display_name", "display_name_alt", "starred", "account_name", "account_type", "data_set", "dirty", "sourceid", "version"),
    "groups" to setOf("_id", "account_name", "account_type", "data_set", "sourceid", "dirty", "version", "title", "group_visible", "system_id", "deleted", "group_is_read_only"),
    "contacts" to setOf("_id", "has_phone_number", "name_raw_contact_id", "display_name", "display_name_alt", "display_name_source", "lookup", "photo_id", "photo_uri", "photo_thumb_uri", "starred"),
    "aggregation_exceptions" to setOf("_id", "type", "raw_contact_id1", "raw_contact_id2"),
    "phone_lookup" to setOf("_id", "contact_id", "lookup"),
    "data" to setOf("_id", "raw_contact_id", "contact_id", "mimetype", "is_primary", "is_super_primary", "data_version", "account_name", "account_type", "display_name", "lookup", "starred") +
        (1..15).map { "data$it" },
)

// Stands in for Android's contacts: the same tables, as far as the app uses them
class FakeContacts : ContentProvider() {
    lateinit var db: SQLiteDatabase
        private set

    // As Android 16 does while the default for new contacts is an online account
    @Volatile
    var refusesPhone = false

    // A contact of more entries than this is not made. Android's own limit is 50.
    @Volatile
    var mostTogether = 50

    // As if the contacts of the phone failed just then
    @Volatile
    var refusesDelete = false

    // A contact that comes from joining or separating gets a number far above those of the entries: Android never gives
    // an old one again, and a test that still uses the old one must fail
    private var nextContact = 1_000_000L

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        val data = (1..15).joinToString { if (it == 15) "data15 BLOB" else "data$it TEXT" }
        db.execSQL(
            "CREATE TABLE raw_contacts (_id INTEGER PRIMARY KEY AUTOINCREMENT, contact_id INTEGER, version INTEGER DEFAULT 1, account_name TEXT, account_type TEXT, " +
                "deleted INTEGER DEFAULT 0, starred INTEGER DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE rows (_id INTEGER PRIMARY KEY AUTOINCREMENT, raw_contact_id INTEGER, mimetype TEXT, is_primary INTEGER DEFAULT 0, is_super_primary INTEGER DEFAULT 0, $data)")
        db.execSQL("CREATE TABLE groups (_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, account_name TEXT, account_type TEXT, system_id TEXT, group_visible INTEGER, group_is_read_only INTEGER DEFAULT 0, deleted INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE aggregation_exceptions (_id INTEGER PRIMARY KEY AUTOINCREMENT, type INTEGER, raw_contact_id1 INTEGER, raw_contact_id2 INTEGER, UNIQUE (raw_contact_id1, raw_contact_id2))")
        db.execSQL("CREATE INDEX rows_entry ON rows (raw_contact_id)")
        db.execSQL("CREATE INDEX entry_contact ON raw_contacts (contact_id)")
        db.execSQL("CREATE VIEW data AS SELECT rows.*, raw_contacts.contact_id AS contact_id FROM rows JOIN raw_contacts ON raw_contacts._id = rows.raw_contact_id")
        fun name(first: String, last: String, between: String) =
            "(SELECT CASE WHEN $first IS NULL THEN $last WHEN $last IS NULL THEN $first ELSE $first || '$between' || $last END " +
                "FROM data d WHERE d.contact_id = r.contact_id AND mimetype = '${StructuredName.CONTENT_ITEM_TYPE}' ORDER BY is_super_primary DESC, _id LIMIT 1)"
        val number = "(SELECT data1 FROM data d WHERE d.contact_id = r.contact_id AND mimetype = '${Phone.CONTENT_ITEM_TYPE}' ORDER BY _id LIMIT 1)"
        val photo = "(SELECT 'content://com.android.contacts/contacts/' || r.contact_id || '/photo' FROM data d WHERE d.contact_id = r.contact_id AND mimetype = '${Photo.CONTENT_ITEM_TYPE}' LIMIT 1)"
        db.execSQL(
            "CREATE VIEW contacts AS SELECT r.contact_id AS _id, 'key' || r.contact_id AS lookup, " +
                "coalesce(${name("data2", "data3", " ")}, $number) AS display_name, coalesce(${name("data3", "data2", ", ")}, $number) AS display_name_alt, " +
                // As Android's DisplayNameSources: 40 a name, 20 a number, 0 nothing
                "CASE WHEN ${name("data2", "data3", " ")} IS NOT NULL THEN 40 WHEN $number IS NOT NULL THEN 20 ELSE 0 END AS display_name_source, " +
                "max(r.starred) AS starred, $photo AS photo_uri, $photo AS photo_thumb_uri FROM raw_contacts r GROUP BY r.contact_id",
        )
        return true
    }

    // For the tests: a contact as another app would add it. Returns the number of the contact.
    fun add(first: String, last: String, vararg numbers: String, account: String? = null, starred: Boolean = false, with: Long? = null): Long {
        val entry = db.insert("raw_contacts", null, ContentValues().apply {
            put("account_name", account)
            put("account_type", account?.let { "test.$it" })
            put("starred", if (starred) 1 else 0)
        })
        db.execSQL("UPDATE raw_contacts SET contact_id = ${with ?: entry} WHERE _id = $entry")
        row(entry, StructuredName.CONTENT_ITEM_TYPE, "data2" to first, "data3" to last)
        for (number in numbers) row(entry, Phone.CONTENT_ITEM_TYPE, "data1" to number, "data2" to "2")
        return with ?: entry
    }

    fun row(entry: Long, mime: String, vararg values: Pair<String, String>): Long = db.insert("rows", null, ContentValues().apply {
        put("raw_contact_id", entry)
        put("mimetype", mime)
        for ((column, value) in values) put(column, value)
    })

    fun count(table: String, where: String = "1"): Int = db.rawQuery("SELECT count(*) FROM $table WHERE $where", null).use {
        it.moveToFirst()
        it.getInt(0)
    }

    // contacts/lookup/key5/5 and contacts/5 are the same
    private fun number(uri: Uri): Long? = uri.pathSegments.drop(1).firstNotNullOfOrNull { it.toLongOrNull() }
    private fun table(uri: Uri) = uri.pathSegments[0]
    private fun both(uri: Uri, where: String?) = listOfNotNull(number(uri)?.let { "_id = $it" }, where?.let { "($it)" }).joinToString(" AND ").ifEmpty { null }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor {
        if (uri.lastPathSegment == "photo") {
            return db.rawQuery("SELECT data15 FROM data WHERE contact_id = ${number(uri)} AND mimetype = '${Photo.CONTENT_ITEM_TYPE}'", null)
        }
        for (column in projection.orEmpty()) require(column in Told.getValue(table(uri))) { "Invalid column $column" }
        if (table(uri) == "phone_lookup") return lookUpNumber(uri, projection)
        val path = uri.pathSegments
        val where = when {
            // data/emails/lookup/anna%40example.com
            path.size == 4 && path[1] == "emails" && path[2] == "lookup" -> {
                require(path[3].none { it == '\'' }) { "The fake takes no quotes" }
                listOfNotNull("mimetype = '${Email.CONTENT_ITEM_TYPE}' AND data1 = '${path[3]}' COLLATE NOCASE", selection?.let { "($it)" }).joinToString(" AND ")
            }
            path.size > 1 && path[1] in kinds -> listOfNotNull("mimetype = '${kinds[path[1]]}'", both(uri, selection)).joinToString(" AND ")
            // contacts/lookup/key5, without the number
            path.getOrNull(1) == "lookup" && number(uri) == null -> listOfNotNull("lookup = '${path[2]}'", selection?.let { "($it)" }).joinToString(" AND ")
            else -> both(uri, selection)
        }
        return db.query(table(uri), projection, where, selectionArgs, null, null, sortOrder)
    }

    private fun changed(entry: Long) = db.execSQL("UPDATE raw_contacts SET version = version + 1 WHERE _id = $entry")

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val id = when (table(uri)) {
            "raw_contacts" -> {
                if (refusesPhone && values!!.getAsString("account_name") == null) {
                    throw IllegalArgumentException("Cannot add contacts to local or SIM accounts when default account is set to cloud")
                }
                db.insertOrThrow("raw_contacts", null, values).also { db.execSQL("UPDATE raw_contacts SET contact_id = _id WHERE _id = $it") }
            }
            "data" -> db.insertOrThrow("rows", null, values).also { changed(values!!.getAsLong("raw_contact_id")) }
            "groups" -> {
                // The same rule as for contacts
                if (refusesPhone && values!!.getAsString("account_name") == null) throw IllegalArgumentException("Cannot add groups to local or SIM accounts when default account is set to cloud")
                db.insertOrThrow("groups", null, values)
            }
            else -> db.insertOrThrow(table(uri), null, values)
        }
        return ContentUris.withAppendedId(uri, id)
    }

    private fun entriesOf(uri: Uri, where: String?, args: Array<String>?): Set<Long> =
        db.query("rows", arrayOf("raw_contact_id"), both(uri, where), args, null, null, null).use { generateSequence { if (it.moveToNext()) it.getLong(0) else null }.toSet() }

    private fun numbers(sql: String): List<Long> = db.rawQuery(sql, null).use { generateSequence { if (it.moveToNext()) it.getLong(0) else null }.toList() }

    private fun has(type: Int, a: Long, b: Long) = count("aggregation_exceptions", "type = $type AND raw_contact_id1 = ${minOf(a, b)} AND raw_contact_id2 = ${maxOf(a, b)}") > 0

    private fun texts(sql: String): List<String> = db.rawQuery(sql, null).use { generateSequence { if (it.moveToNext()) it.getString(0).orEmpty() else null }.toList() }

    // null: none, as the entry of a chat app often has
    private fun nameOf(entry: Long): String? =
        texts("SELECT coalesce(data2, '') || ' ' || coalesce(data3, '') FROM rows WHERE raw_contact_id = $entry AND mimetype = '${StructuredName.CONTENT_ITEM_TYPE}' ORDER BY _id LIMIT 1")
            .firstOrNull()?.trim()?.ifEmpty { null }

    private fun accountOf(entry: Long) = texts("SELECT coalesce(account_name, '') || '/' || coalesce(account_type, '') FROM raw_contacts WHERE _id = $entry").single()

    private fun numbersOf(entry: Long) = texts("SELECT data1 FROM rows WHERE raw_contact_id = $entry AND mimetype = '${Phone.CONTENT_ITEM_TYPE}'").map { number -> number.filter(Char::isDigit) }

    private fun emailsOf(entry: Long) = texts("SELECT data1 FROM rows WHERE raw_contact_id = $entry AND mimetype = '${Email.CONTENT_ITEM_TYPE}'").map { it.trim().lowercase() }

    private fun share(a: Long, b: Long) = numbersOf(a).any { it.isNotEmpty() && it in numbersOf(b) } || emailsOf(a).any { it.isNotEmpty() && it in emailsOf(b) }

    private fun entriesIn(contact: Long) = numbers("SELECT _id FROM raw_contacts WHERE contact_id = $contact AND deleted = 0 ORDER BY _id")

    // Puts together those of which "same" says so, and those that are tied to them in turn
    private fun grouped(start: List<Set<Long>>, same: (Set<Long>, Set<Long>) -> Boolean): List<Set<Long>> {
        val groups = start.map { it.toMutableSet() }.toMutableList()
        var merged = true
        while (merged) {
            merged = false
            for (a in groups.indices) {
                val b = (a + 1..groups.lastIndex).firstOrNull { same(groups[a], groups[it]) } ?: continue
                groups[a].addAll(groups.removeAt(b))
                merged = true
                break
            }
        }
        return groups
    }

    // What Android 16 does with an entry after a link of it changed, as its ContactAggregator2 does it, as far as the app
    // depends on it: a link "together" joins, also over several entries. Without one, entries with the same name are one contact
    // if they are in different accounts, or if they share a number or an e-mail. An entry without a name goes by number or
    // e-mail. A contact with a "separate" inside is held together by links only. And a contact that is split gets a new number.
    private fun aggregate(entry: Long) {
        val all = numbers("SELECT _id FROM raw_contacts WHERE deleted = 0 ORDER BY _id")
        if (entry !in all) return
        val tied = arrayListOf(entry)
        var at = 0
        while (at < tied.size) {
            val here = tied[at++]
            tied += all.filter { it !in tied && has(1, it, here) }
        }
        val name = nameOf(entry)
        val alike = all.filter { it != entry && if (name != null) nameOf(it) == name else share(it, entry) }
        val candidates = (tied.drop(1) + alike).distinct().filter { !has(2, it, entry) }
        val own = numbers("SELECT contact_id FROM raw_contacts WHERE _id = $entry").single()
        if (candidates.isEmpty()) {
            // Nothing holds it where it is
            if (entriesIn(own).size > 1) db.execSQL("UPDATE raw_contacts SET contact_id = ${nextContact++} WHERE _id = $entry")
            return
        }
        // Android leaves very large contacts as they are
        if (candidates.size + 1 > mostTogether) return
        val sure = grouped((listOf(entry) + candidates).map { setOf(it) }) { a, b -> a.any { x -> b.any { y -> has(1, x, y) || share(x, y) } } }
        // The name alone is enough between accounts: one account doesn't have a person twice
        val byName = grouped(sure) { a, b -> a.map(::accountOf).none { it in b.map(::accountOf) } }
        val groups = byName.flatMap { group ->
            if (group.none { x -> group.any { y -> x < y && has(2, x, y) } }) listOf(group) else grouped(group.map { setOf(it) }) { a, b -> a.any { x -> b.any { y -> has(1, x, y) } } }
        }
        // The one with this entry first: what it leaves behind can keep the old number
        for (group in groups.sortedByDescending { entry in it }) {
            val whole = numbers("SELECT DISTINCT contact_id FROM raw_contacts WHERE _id IN (${group.joinToString()}) ORDER BY contact_id").filter { group.containsAll(entriesIn(it)) }
            val contact = if (entry in group) own.takeIf { it in whole } else whole.firstOrNull()
            db.execSQL("UPDATE raw_contacts SET contact_id = ${contact ?: nextContact++} WHERE _id IN (${group.joinToString()})")
        }
    }

    // data/phones/5 and data/5 are the same row
    private val kinds = mapOf("phones" to Phone.CONTENT_ITEM_TYPE, "emails" to Email.CONTENT_ITEM_TYPE, "postals" to StructuredPostal.CONTENT_ITEM_TYPE)

    // Android compares numbers loosely: with or without the code of the country
    private fun sameNumber(a: String, b: String): Boolean {
        val one = a.filter(Char::isDigit)
        val two = b.filter(Char::isDigit)
        return one.isNotEmpty() && (one == two || (one.length >= 7 && two.length >= 7 && one.takeLast(7) == two.takeLast(7)))
    }

    // phone_lookup/040%201: the contacts that have this number
    private fun lookUpNumber(uri: Uri, projection: Array<String>?): Cursor {
        val columns = projection ?: arrayOf("_id", "contact_id", "lookup")
        val found = MatrixCursor(columns)
        val wanted = uri.pathSegments.getOrNull(1).orEmpty()
        db.rawQuery("SELECT contact_id, data1 FROM data WHERE mimetype = '${Phone.CONTENT_ITEM_TYPE}' ORDER BY _id", null).use {
            while (it.moveToNext()) {
                val contact = it.getLong(0)
                if (sameNumber(it.getString(1).orEmpty(), wanted)) found.addRow(columns.map { column -> if (column == "lookup") "key$contact" else contact })
            }
        }
        return found
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = when (table(uri)) {
        "contacts" -> db.update("raw_contacts", values, "contact_id = ${number(uri)}", null)
        "data" -> {
            entriesOf(uri, selection, selectionArgs).forEach(::changed)
            db.update("rows", values, both(uri, selection), selectionArgs)
        }
        "aggregation_exceptions" -> {
            val (one, two) = listOf("raw_contact_id1", "raw_contact_id2").map { values!!.getAsLong(it) }.sorted()
            val type = values!!.getAsInteger("type")
            db.execSQL("DELETE FROM aggregation_exceptions WHERE raw_contact_id1 = $one AND raw_contact_id2 = $two")
            // 0: automatic, which is the same as no link
            if (type != 0) db.execSQL("INSERT INTO aggregation_exceptions (type, raw_contact_id1, raw_contact_id2) VALUES ($type, $one, $two)")
            // Both are looked at again, the one with the smaller number first
            aggregate(one)
            aggregate(two)
            1
        }
        else -> db.update(table(uri), values, both(uri, selection), selectionArgs)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = when (table(uri)) {
        "contacts" -> {
            db.execSQL("DELETE FROM rows WHERE raw_contact_id IN (SELECT _id FROM raw_contacts WHERE contact_id = ${number(uri)})")
            db.delete("raw_contacts", "contact_id = ${number(uri)}", null).coerceAtMost(1)
        }
        "data" -> {
            entriesOf(uri, selection, selectionArgs).forEach(::changed)
            db.delete("rows", both(uri, selection), selectionArgs)
        }
        // The members go at once, the group itself is only marked until it is synchronised
        "groups" -> {
            db.execSQL("DELETE FROM rows WHERE mimetype = '${GroupMembership.CONTENT_ITEM_TYPE}' AND data1 = '${number(uri)}'")
            db.update("groups", ContentValues().apply { put("deleted", 1) }, "_id = ${number(uri)}", null)
        }
        "raw_contacts" -> {
            if (refusesDelete) throw IllegalStateException("Not now")
            db.execSQL("DELETE FROM rows WHERE raw_contact_id = ${number(uri)}")
            db.delete("raw_contacts", both(uri, selection), selectionArgs)
        }
        else -> db.delete(table(uri), both(uri, selection), selectionArgs)
    }

    // All or nothing, as Android does it
    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
        db.beginTransaction()
        try {
            return super.applyBatch(operations).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = throw FileNotFoundException("Photos are in the table")

    // As ContactsProvider2 of Android 16 answers, for what the app or another app asks about
    override fun getType(uri: Uri): String? {
        val path = uri.pathSegments
        val isOne = path.size > 1
        return when (path.firstOrNull()) {
            "contacts" -> if (isOne) Contacts.CONTENT_ITEM_TYPE else Contacts.CONTENT_TYPE
            "raw_contacts" -> if (isOne) RawContacts.CONTENT_ITEM_TYPE else RawContacts.CONTENT_TYPE
            "data" -> when {
                !isOne -> Data.CONTENT_TYPE
                path[1] == "phones" -> if (path.size > 2) Phone.CONTENT_ITEM_TYPE else Phone.CONTENT_TYPE
                path[1] == "emails" -> if (path.size > 2) Email.CONTENT_ITEM_TYPE else Email.CONTENT_TYPE
                path[1] == "postals" -> if (path.size > 2) StructuredPostal.CONTENT_ITEM_TYPE else StructuredPostal.CONTENT_TYPE
                else -> texts("SELECT mimetype FROM rows WHERE _id = ${path[1].toLong()}").firstOrNull()
            }
            "phone_lookup" -> "vnd.android.cursor.dir/phone_lookup"
            "aggregation_exceptions" -> AggregationExceptions.CONTENT_TYPE
            else -> null
        }
    }
}
