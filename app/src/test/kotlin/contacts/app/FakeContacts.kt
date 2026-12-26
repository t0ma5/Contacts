package contacts.app

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import java.io.FileNotFoundException

// What Android 16 tells about each table, as far as it is of use here, from its ContactsProvider2. Any other column is an
// error there, even if the table has it. This list must not be made longer without a look at that file.
private val Told = mapOf(
    "raw_contacts" to setOf("_id", "contact_id", "deleted", "display_name", "display_name_alt", "starred", "account_name", "account_type", "data_set", "dirty", "sourceid", "version"),
    "groups" to setOf("_id", "account_name", "account_type", "data_set", "sourceid", "dirty", "version", "title", "group_visible", "system_id", "deleted", "group_is_read_only"),
    "contacts" to setOf("_id", "has_phone_number", "name_raw_contact_id", "display_name", "display_name_alt", "lookup", "photo_id", "photo_uri", "photo_thumb_uri", "starred"),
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

    override fun onCreate(): Boolean {
        db = SQLiteDatabase.create(null)
        val data = (1..15).joinToString { if (it == 15) "data15 BLOB" else "data$it TEXT" }
        db.execSQL(
            "CREATE TABLE raw_contacts (_id INTEGER PRIMARY KEY AUTOINCREMENT, contact_id INTEGER, version INTEGER DEFAULT 1, account_name TEXT, account_type TEXT, " +
                "deleted INTEGER DEFAULT 0, starred INTEGER DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE rows (_id INTEGER PRIMARY KEY AUTOINCREMENT, raw_contact_id INTEGER, mimetype TEXT, is_primary INTEGER DEFAULT 0, is_super_primary INTEGER DEFAULT 0, $data)")
        db.execSQL("CREATE TABLE groups (_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, account_name TEXT, account_type TEXT, system_id TEXT, group_visible INTEGER, deleted INTEGER DEFAULT 0)")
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
        return db.query(table(uri), projection, both(uri, selection), selectionArgs, null, null, sortOrder)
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
            else -> db.insertOrThrow(table(uri), null, values)
        }
        return ContentUris.withAppendedId(uri, id)
    }

    private fun entriesOf(uri: Uri, where: String?, args: Array<String>?): Set<Long> =
        db.query("rows", arrayOf("raw_contact_id"), both(uri, where), args, null, null, null).use { generateSequence { if (it.moveToNext()) it.getLong(0) else null }.toSet() }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = when (table(uri)) {
        "contacts" -> db.update("raw_contacts", values, "contact_id = ${number(uri)}", null)
        "data" -> {
            entriesOf(uri, selection, selectionArgs).forEach(::changed)
            db.update("rows", values, both(uri, selection), selectionArgs)
        }
        "aggregation_exceptions" -> {
            val (one, two) = listOf("raw_contact_id1", "raw_contact_id2").map { values!!.getAsLong(it) }
            db.execSQL("UPDATE raw_contacts SET contact_id = (SELECT contact_id FROM raw_contacts WHERE _id = $two) WHERE _id = $one")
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
        "raw_contacts" -> {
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
    override fun getType(uri: Uri): String? = null
}
