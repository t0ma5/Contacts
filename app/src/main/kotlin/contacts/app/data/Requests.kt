// What other apps can ask for: choosing, showing, adding and changing a contact
package contacts.app.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Intents
import android.provider.ContactsContract.Intents.Insert
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import androidx.core.content.IntentCompat

// fields: what the other app wants to add. Nothing is saved before the user presses "Save".
sealed class Request(val fields: List<Field> = emptyList()) {
    // kind: only one number, e-mail or address of a contact. null: the contact.
    class Choose(val kind: Kind?) : Request()
    class Show(val uri: Uri) : Request()
    class Edit(val uri: Uri, fields: List<Field>) : Request(fields)
    class Add(fields: List<Field>) : Request(fields)

    // To a contact that is here, or to a new one
    class AddTo(fields: List<Field>) : Request(fields)

    // The contact that has this number or e-mail. If nobody has it, a new one with it.
    class ShowOrAdd(val kind: Kind, val value: String, fields: List<Field>) : Request(fields)
}

// null: nothing this app knows. The intent can come from any app, so nothing in it is taken for granted.
fun requestOf(context: Context, intent: Intent): Request? = try {
    val uri = intent.data
    when (intent.action) {
        Intent.ACTION_PICK -> when (intent.resolveType(context)) {
            Contacts.CONTENT_TYPE -> Request.Choose(null)
            Phone.CONTENT_TYPE -> Request.Choose(Kind.PHONE)
            Email.CONTENT_TYPE -> Request.Choose(Kind.EMAIL)
            StructuredPostal.CONTENT_TYPE -> Request.Choose(Kind.ADDRESS)
            else -> null
        }
        Intent.ACTION_VIEW, ContactsContract.QuickContact.ACTION_QUICK_CONTACT -> uri?.let { Request.Show(it) }
        Intent.ACTION_EDIT -> uri?.let { Request.Edit(it, fieldsOf(intent)) }
        Intent.ACTION_INSERT -> Request.Add(fieldsOf(intent))
        Intent.ACTION_INSERT_OR_EDIT -> Request.AddTo(fieldsOf(intent))
        Intents.SHOW_OR_CREATE_CONTACT -> uri?.let { showOrAdd(it, fieldsOf(intent)) }
        else -> null
    }
} catch (e: RuntimeException) {
    // Something in it can't be unpacked
    Log.w("Contacts", "Can't read the request", e)
    null
}

// uri: "tel:040 1" or "mailto:anna@example.com"
private fun showOrAdd(uri: Uri, fields: List<Field>): Request? {
    val kind = when (uri.scheme?.lowercase()) {
        "tel" -> Kind.PHONE
        "mailto" -> Kind.EMAIL
        else -> return null
    }
    // A link to write an e-mail can have a subject after the address
    val value = oneLine(uri.schemeSpecificPart.orEmpty().substringBefore('?')).trim().take(MOST_TEXT)
    if (value.isEmpty()) return null
    return Request.ShowOrAdd(kind, value, listOf(Field(kind, listOf(value))).withNew(fields))
}

private class Extra(val kind: Kind, val value: String, val type: String)

private val Extras = listOf(
    Extra(Kind.PHONE, Insert.PHONE, Insert.PHONE_TYPE),
    Extra(Kind.PHONE, Insert.SECONDARY_PHONE, Insert.SECONDARY_PHONE_TYPE),
    Extra(Kind.PHONE, Insert.TERTIARY_PHONE, Insert.TERTIARY_PHONE_TYPE),
    Extra(Kind.EMAIL, Insert.EMAIL, Insert.EMAIL_TYPE),
    Extra(Kind.EMAIL, Insert.SECONDARY_EMAIL, Insert.SECONDARY_EMAIL_TYPE),
    Extra(Kind.EMAIL, Insert.TERTIARY_EMAIL, Insert.TERTIARY_EMAIL_TYPE),
    Extra(Kind.ADDRESS, Insert.POSTAL, Insert.POSTAL_TYPE),
    Extra(Kind.MESSENGER, Insert.IM_HANDLE, Insert.IM_PROTOCOL),
)

// More than anybody has, but the page must not be filled without end
private const val MOST_FIELDS = 50

// Another app can send a whole book. Nobody types more than this, and Android refuses what is too large to save.
private const val MOST_TEXT = 500
private const val MOST_NOTE = 5_000
private const val MOST_LABEL = 100
private const val MOST_ROWS = 200

private const val NO_TYPE = Int.MIN_VALUE

private fun cut(field: Field): Field {
    val most = if (field.kind == Kind.NOTE) MOST_NOTE else MOST_TEXT
    return field.copy(values = field.values.map { it.take(most) }, label = field.label.take(MOST_LABEL))
}

private fun fieldsOf(intent: Intent): List<Field> {
    // Cut before anything is done with it, and once more at the end for each kind
    fun text(key: String) = intent.getCharSequenceExtra(key)?.take(MOST_NOTE)?.toString()?.trim().orEmpty()
    val fields = ArrayList<Field>()
    splitName(oneLine(text(Insert.NAME)))?.let { fields += it }
    val company = oneLine(text(Insert.COMPANY))
    val job = oneLine(text(Insert.JOB_TITLE))
    if (company.isNotEmpty() || job.isNotEmpty()) fields += Field(Kind.WORK, listOf(company, "", job))
    for (extra in Extras) {
        val value = text(extra.value)
        // A number for the types that Android knows, or a name of its own
        fields += filled(extra.kind, listOf(value), intent.getIntExtra(extra.type, NO_TYPE).takeIf { it != NO_TYPE }, intent.getStringExtra(extra.type).orEmpty())
    }
    fields += Field(Kind.NOTE, listOf(text(Insert.NOTES)))
    for (row in IntentCompat.getParcelableArrayListExtra(intent, Insert.DATA, ContentValues::class.java).orEmpty().take(MOST_ROWS)) {
        val kind = Kind.of(row.getAsString(Data.MIMETYPE)) ?: continue
        val values = kind.columns.map { row.getAsString(it)?.trim().orEmpty() }
        fields += if (kind == Kind.NAME && values.all { it.isEmpty() }) {
            splitName(oneLine(row.getAsString(StructuredName.DISPLAY_NAME).orEmpty())) ?: continue
        } else if (kind == Kind.ADDRESS && values.all { it.isEmpty() }) {
            filled(kind, listOf(row.getAsString(Data.DATA1).orEmpty()), kind.typeColumn?.let(row::getAsInteger), "")
        } else {
            filled(kind, values, kind.typeColumn?.let(row::getAsInteger), kind.labelColumn?.let(row::getAsString).orEmpty())
        }
    }
    return emptyList<Field>().withNew(fields.map(::cut)).take(MOST_FIELDS)
}

// type: null = not told
private fun filled(kind: Kind, values: List<String>, type: Int?, label: String): Field {
    // Only these have several lines
    val clean = if (kind == Kind.ADDRESS || kind == Kind.NOTE) values else values.map(::oneLine)
    val all = clean + List(kind.columns.size - clean.size) { "" }
    return when {
        type != null && type != kind.custom -> Field(kind, all, type)
        kind.labelColumn != null && label.isNotBlank() -> Field(kind, all, kind.custom, oneLine(label.trim()))
        // Which messenger it is was not told: better "Other" than the first one of the list
        kind == Kind.MESSENGER -> Field(kind, all, kind.custom)
        else -> Field(kind, all)
    }
}

// The number and the key of the contact that another app means. null: it isn't here.
fun contactFor(resolver: ContentResolver, request: Request): Pair<Long, String>? = when (request) {
    is Request.Show -> contactAt(resolver, request.uri)
    is Request.Edit -> contactAt(resolver, request.uri)
    is Request.ShowOrAdd -> contactHaving(resolver, request.kind, request.value)
    else -> null
}

// Android compares numbers and e-mails itself: "040 1" is found as "+358 40 1" too. The first one, if several have it.
private fun contactHaving(resolver: ContentResolver, kind: Kind, value: String): Pair<Long, String>? {
    val id = if (kind == Kind.PHONE) {
        firstNumber(resolver, Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(value)), PhoneLookup.CONTACT_ID)
    } else {
        firstNumber(resolver, Uri.withAppendedPath(Email.CONTENT_LOOKUP_URI, Uri.encode(value)), Data.CONTACT_ID)
    } ?: return null
    return withKey(resolver, id)
}

private fun withKey(resolver: ContentResolver, id: Long): Pair<Long, String>? {
    resolver.rows(contactUri(id), arrayOf(Contacts.LOOKUP_KEY)) { return id to it.getString(0).orEmpty() }
    return null
}

fun contactAt(resolver: ContentResolver, uri: Uri): Pair<Long, String>? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != ContactsContract.AUTHORITY) return null
    val path = uri.pathSegments
    val number = path.getOrNull(1)?.toLongOrNull()
    // Not simply asked as it is: "contacts/5/data" would answer with the number of something else
    val id = when {
        path.firstOrNull() == "contacts" && path.size == 2 && number != null -> number
        path.firstOrNull() == "contacts" && path.getOrNull(1) == "lookup" && path.size in 3..4 -> firstNumber(resolver, uri, Contacts._ID)
        path.firstOrNull() == "raw_contacts" && path.size == 2 && number != null -> contactWith(resolver, listOf(number))
        path.firstOrNull() == "data" && path.size == 2 && number != null -> firstNumber(resolver, uri, Data.CONTACT_ID)
        else -> null
    } ?: return null
    return withKey(resolver, id)
}

private fun firstNumber(resolver: ContentResolver, uri: Uri, column: String): Long? {
    resolver.rows(uri, arrayOf(column)) { return it.getLong(0) }
    return null
}
