// What a contact is made of
package contacts.app.data

import android.accounts.Account
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Relation
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import androidx.annotation.StringRes
import contacts.app.R

// One kind of field. Android keeps all of them in the same table, only the meaning of the columns differs.
// columns: what is written, in this order in Field.values. types: what the user can choose, the first one is the default.
// custom: the type that means "see the label".
enum class Kind(
    val mime: String,
    @param:StringRes val title: Int,
    val columns: List<String>,
    val typeColumn: String? = null,
    val labelColumn: String? = null,
    val custom: Int = 0,
    val types: List<Pair<Int, Int>> = emptyList(),
    // At most one for each contact
    val single: Boolean = false,
) {
    NAME(
        StructuredName.CONTENT_ITEM_TYPE, R.string.name,
        listOf(StructuredName.PREFIX, StructuredName.GIVEN_NAME, StructuredName.MIDDLE_NAME, StructuredName.FAMILY_NAME, StructuredName.SUFFIX),
        single = true,
    ),
    NICKNAME(Nickname.CONTENT_ITEM_TYPE, R.string.nickname, listOf(Nickname.NAME), single = true),
    WORK(
        Organization.CONTENT_ITEM_TYPE, R.string.work,
        listOf(Organization.COMPANY, Organization.DEPARTMENT, Organization.TITLE), single = true,
    ),
    PHONE(
        Phone.CONTENT_ITEM_TYPE, R.string.phone, listOf(Phone.NUMBER), Phone.TYPE, Phone.LABEL,
        types = listOf(
            Phone.TYPE_MOBILE to R.string.type_mobile,
            Phone.TYPE_HOME to R.string.type_home,
            Phone.TYPE_WORK to R.string.type_work,
            Phone.TYPE_MAIN to R.string.type_main,
            Phone.TYPE_FAX_WORK to R.string.type_fax_work,
            Phone.TYPE_FAX_HOME to R.string.type_fax_home,
            Phone.TYPE_PAGER to R.string.type_pager,
            Phone.TYPE_OTHER to R.string.type_other,
        ),
    ),
    EMAIL(
        Email.CONTENT_ITEM_TYPE, R.string.email, listOf(Email.ADDRESS), Email.TYPE, Email.LABEL,
        types = listOf(
            Email.TYPE_HOME to R.string.type_home,
            Email.TYPE_WORK to R.string.type_work,
            Email.TYPE_MOBILE to R.string.type_mobile,
            Email.TYPE_OTHER to R.string.type_other,
        ),
    ),
    ADDRESS(
        StructuredPostal.CONTENT_ITEM_TYPE, R.string.address,
        listOf(
            StructuredPostal.STREET, StructuredPostal.POBOX, StructuredPostal.NEIGHBORHOOD, StructuredPostal.POSTCODE,
            StructuredPostal.CITY, StructuredPostal.REGION, StructuredPostal.COUNTRY,
        ),
        StructuredPostal.TYPE, StructuredPostal.LABEL,
        types = listOf(
            StructuredPostal.TYPE_HOME to R.string.type_home,
            StructuredPostal.TYPE_WORK to R.string.type_work,
            StructuredPostal.TYPE_OTHER to R.string.type_other,
        ),
    ),
    DATE(
        Event.CONTENT_ITEM_TYPE, R.string.date, listOf(Event.START_DATE), Event.TYPE, Event.LABEL,
        types = listOf(
            Event.TYPE_BIRTHDAY to R.string.type_birthday,
            Event.TYPE_ANNIVERSARY to R.string.type_anniversary,
            Event.TYPE_OTHER to R.string.type_other,
        ),
    ),
    MESSENGER(
        Im.CONTENT_ITEM_TYPE, R.string.messenger, listOf(Im.DATA), Im.PROTOCOL, Im.CUSTOM_PROTOCOL, custom = -1,
        types = listOf(7 to R.string.type_jabber, 3 to R.string.type_skype),
    ),
    WEBSITE(Website.CONTENT_ITEM_TYPE, R.string.website, listOf(Website.URL)),
    RELATION(
        Relation.CONTENT_ITEM_TYPE, R.string.relation, listOf(Relation.NAME), Relation.TYPE, Relation.LABEL,
        types = listOf(
            Relation.TYPE_PARTNER to R.string.type_partner,
            Relation.TYPE_SPOUSE to R.string.type_spouse,
            Relation.TYPE_CHILD to R.string.type_child,
            Relation.TYPE_PARENT to R.string.type_parent,
            Relation.TYPE_FRIEND to R.string.type_friend,
            Relation.TYPE_RELATIVE to R.string.type_relative,
        ),
    ),
    NOTE(Note.CONTENT_ITEM_TYPE, R.string.note, listOf(Note.NOTE), single = true);

    val firstType get() = types.firstOrNull()?.first ?: 0

    companion object {
        private val byMime = entries.associateBy { it.mime }
        fun of(mime: String?): Kind? = byMime[mime]
    }
}

// Places in the values of a name
const val PREFIX = 0
const val GIVEN = 1
const val MIDDLE = 2
const val FAMILY = 3
const val SUFFIX = 4

// Places in the values of work
const val COMPANY = 0
const val DEPARTMENT = 1
const val TITLE = 2

// id: the row in Android's table, 0 = not saved yet. entry: the entry it belongs to.
data class Field(
    val kind: Kind,
    val values: List<String>,
    val type: Int = kind.firstType,
    val label: String = "",
    val id: Long = 0,
    val entry: Long = 0,
    // The one of several that is used first
    val first: Boolean = false,
) {
    val value get() = values[0]
    val isEmpty get() = values.all { it.isBlank() }

    // The same content, no matter where it is saved
    fun sameAs(other: Field) = kind == other.kind && values == other.values && type == other.type && label == other.label

    companion object {
        fun empty(kind: Kind, type: Int = kind.firstType) = Field(kind, kind.columns.map { "" }, type)
    }
}

// Android joins entries of several accounts into one contact. version: goes up with each change.
class Entry(val id: Long, val version: Long, val account: Account?, val canEdit: Boolean)

// Everything about one contact
class Card(
    val id: Long,
    val lookup: String,
    val name: String,
    val starred: Boolean,
    val hasPhoto: Boolean,
    val entries: List<Entry>,
    val fields: List<Field>,
    val groups: List<String> = emptyList(),
) {
    fun of(kind: Kind) = fields.filter { it.kind == kind }

    // The first entry that can be changed gets what is new
    val home get() = entries.firstOrNull { it.canEdit }
}
