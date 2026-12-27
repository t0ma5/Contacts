// Between contacts and .vcf files. How the fields belong together follows VcfImporter and VcfExporter of
// Fossify Contacts (GPL-3.0, https://github.com/FossifyOrg/Contacts), what no standard covers follows Apple and Google.
package contacts.app.data

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Relation
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import com.github.mangstadt.vinnie.io.VObjectPropertyValues
import ezvcard.VCard
import ezvcard.VCardVersion
import ezvcard.io.text.VCardWriter
import ezvcard.parameter.ImageType
import ezvcard.property.Address
import ezvcard.property.Anniversary
import ezvcard.property.Birthday
import ezvcard.property.Categories
import ezvcard.property.DateOrTimeProperty
import ezvcard.property.FormattedName
import ezvcard.property.Impp
import ezvcard.property.Nickname
import ezvcard.property.Note
import ezvcard.property.Organization
import ezvcard.property.Photo
import ezvcard.property.ProductId
import ezvcard.property.RawProperty
import ezvcard.property.Revision
import ezvcard.property.StructuredName
import ezvcard.property.Telephone
import ezvcard.property.Title
import ezvcard.property.Uid
import ezvcard.property.Url
import ezvcard.property.VCardProperty
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.time.LocalDate
import java.time.temporal.ChronoField

private const val LABEL = "X-ABLabel"
private const val DATE = "X-ABDATE"
private const val RELATED = "X-ABRELATEDNAMES"
private const val SERVICE = "X-SERVICE-TYPE"
private const val STARRED = "X-ANDROID-STARRED"
private const val ANDROID = "X-ANDROID-CUSTOM"

// Only this app knows these: a hidden contact, and where one of the bin was kept before
const val HIDDEN_MARK = "X-CONTACTS-HIDDEN"
const val KEPT_NAME = "X-CONTACTS-ACCOUNT"
const val KEPT_TYPE = "X-CONTACTS-ACCOUNT-TYPE"

// Apple writes this year for "not known", and older files have no other way either
private const val NO_YEAR = 1604
private const val OMIT_YEAR = "X-APPLE-OMIT-YEAR"

// Older versions of Fossify Contacts wrote this one
private const val OLD_NO_YEAR = 1900

private const val WORK_MOBILE = Phone.TYPE_WORK_MOBILE

private val PhoneTypes = mapOf(
    Phone.TYPE_MOBILE to listOf("CELL"),
    Phone.TYPE_HOME to listOf("HOME"),
    Phone.TYPE_WORK to listOf("WORK"),
    Phone.TYPE_MAIN to listOf("MAIN"),
    Phone.TYPE_FAX_WORK to listOf("WORK", "FAX"),
    Phone.TYPE_FAX_HOME to listOf("HOME", "FAX"),
    Phone.TYPE_OTHER_FAX to listOf("FAX"),
    Phone.TYPE_PAGER to listOf("PAGER"),
    WORK_MOBILE to listOf("WORK", "CELL"),
    Phone.TYPE_OTHER to listOf("VOICE"),
)
private val EmailTypes = mapOf(Email.TYPE_HOME to "HOME", Email.TYPE_WORK to "WORK", Email.TYPE_MOBILE to "CELL", Email.TYPE_OTHER to "INTERNET")
private val AddressTypes = mapOf(StructuredPostal.TYPE_HOME to "HOME", StructuredPostal.TYPE_WORK to "WORK", StructuredPostal.TYPE_OTHER to "POSTAL")

// Names that Apple and Google know, written as _$!<Spouse>!$_
private val RelationNames = mapOf(
    Relation.TYPE_ASSISTANT to "Assistant", Relation.TYPE_BROTHER to "Brother", Relation.TYPE_CHILD to "Child",
    Relation.TYPE_DOMESTIC_PARTNER to "DomesticPartner", Relation.TYPE_FATHER to "Father", Relation.TYPE_FRIEND to "Friend",
    Relation.TYPE_MANAGER to "Manager", Relation.TYPE_MOTHER to "Mother", Relation.TYPE_PARENT to "Parent",
    Relation.TYPE_PARTNER to "Partner", Relation.TYPE_REFERRED_BY to "ReferredBy", Relation.TYPE_RELATIVE to "Relative",
    Relation.TYPE_SISTER to "Sister", Relation.TYPE_SPOUSE to "Spouse",
)
private val DateNames = mapOf(Event.TYPE_ANNIVERSARY to "Anniversary", Event.TYPE_BIRTHDAY to "Birthday", Event.TYPE_OTHER to "Other")

private const val KNOWN_START = "_\$!<"
private const val KNOWN_END = ">!\$_"

// One contact as text. Each by itself, so one that can't be written doesn't stop the others.
fun cardBytes(card: VCard): ByteArray {
    val out = ByteArrayOutputStream()
    // 3.0: more apps read it than 4.0
    val writer = VCardWriter(out, VCardVersion.V3_0)
    writer.isAddProdId = false
    // Otherwise a quotation mark in the name of a messenger is an error
    writer.isCaretEncodingEnabled = true
    writer.write(card)
    writer.flush()
    return out.toByteArray()
}

// ownNames: false for a QR code. The cameras of phones don't read a line that begins with "item1.", so the number would be lost.
fun toVCard(context: Context, card: Card, photo: ByteArray?, ownNames: Boolean = true): VCard {
    val result = VCard()
    var items = 0

    // A name of its own for a field: a second line that belongs to the same item
    fun label(property: VCardProperty, name: String) {
        if (!ownNames) return
        val item = "item${++items}"
        property.group = item
        result.addExtendedProperty(LABEL, VObjectPropertyValues.escape(name)).group = item
    }

    val fields = card.visible()
    val name = fields.find { it.kind == Kind.NAME }
    // Which job belongs to which company is told only if there are several
    val manyJobs = fields.count { it.kind == Kind.WORK } > 1
    result.structuredName = StructuredName().apply {
        if (name != null) {
            family = name.values[FAMILY].ifEmpty { null }
            given = name.values[GIVEN].ifEmpty { null }
            if (name.values[MIDDLE].isNotEmpty()) additionalNames += name.values[MIDDLE]
            if (name.values[PREFIX].isNotEmpty()) prefixes += name.values[PREFIX]
            if (name.values[SUFFIX].isNotEmpty()) suffixes += name.values[SUFFIX]
        }
    }
    val inOrder = name?.values?.filter { it.isNotBlank() }?.joinToString(" ")
    result.formattedName = FormattedName(inOrder?.ifEmpty { null } ?: card.name)

    for (field in fields) {
        when (field.kind) {
            Kind.NAME -> {}
            Kind.NICKNAME -> result.addProperty(Nickname().apply { values += field.value })
            Kind.WORK -> {
                val item = if (manyJobs) "item${++items}" else null
                if (field.values[COMPANY].isNotEmpty() || field.values[DEPARTMENT].isNotEmpty()) {
                    result.addProperty(Organization().apply {
                        values += field.values[COMPANY]
                        if (field.values[DEPARTMENT].isNotEmpty()) values += field.values[DEPARTMENT]
                        group = item
                    })
                }
                if (field.values[TITLE].isNotEmpty()) result.addTitle(field.values[TITLE]).group = item
            }
            Kind.PHONE -> result.addTelephoneNumber(Telephone(field.value).apply {
                PhoneTypes[field.type]?.forEach { parameters.addType(it) } ?: label(this, typeName(context, field))
                if (field.first) pref = 1
            })
            Kind.EMAIL -> result.addEmail(ezvcard.property.Email(field.value).apply {
                EmailTypes[field.type]?.let { parameters.addType(it) } ?: label(this, typeName(context, field))
                if (field.first) pref = 1
            })
            Kind.ADDRESS -> result.addAddress(Address().apply {
                val (street, box, area, code, city, region, land) = Postal(field.values)
                streetAddress = street
                poBox = box
                extendedAddress = area
                postalCode = code
                locality = city
                this.region = region
                country = land
                AddressTypes[field.type]?.let { parameters.addType(it) } ?: label(this, typeName(context, field))
            })
            Kind.DATE -> {
                val day = Day.parse(field.value)
                val date = day?.let { LocalDate.of(it.year ?: NO_YEAR, it.month, it.day) }
                if (field.type == Event.TYPE_BIRTHDAY && date != null && result.birthday == null) {
                    result.birthday = Birthday(date).apply { if (day.year == null) setParameter(OMIT_YEAR, NO_YEAR.toString()) }
                } else {
                    val property = result.addExtendedProperty(DATE, date?.toString() ?: VObjectPropertyValues.escape(field.value))
                    if (date != null && day.year == null) property.setParameter(OMIT_YEAR, NO_YEAR.toString())
                    label(property, DateNames[field.type]?.let { KNOWN_START + it + KNOWN_END } ?: typeName(context, field))
                }
            }
            Kind.MESSENGER -> result.addImpp(when (field.type) {
                3 -> Impp.skype(field.value)
                7 -> Impp.xmpp(field.value)
                // An own name with a space can't be the start of an address (Fossify Contacts, issue 499)
                else -> Impp("x-apple", field.value).apply { setParameter(SERVICE, oneLine(typeName(context, field))) }
            })
            Kind.WEBSITE -> result.addUrl(field.value)
            Kind.RELATION -> label(
                result.addExtendedProperty(RELATED, VObjectPropertyValues.escape(field.value)),
                RelationNames[field.type]?.let { KNOWN_START + it + KNOWN_END } ?: typeName(context, field),
            )
            Kind.NOTE -> result.addNote(field.value)
        }
    }
    if (card.groups.isNotEmpty()) result.categories = Categories().apply { values += card.groups }
    if (card.starred) result.addExtendedProperty(STARRED, "1")
    if (photo != null) result.addPhoto(Photo(photo, if (isPng(photo)) ImageType.PNG else ImageType.JPEG))
    return result
}

private fun isPng(bytes: ByteArray) = bytes.size > 4 && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()

// Kotlin takes only five apart by itself
private class Postal(private val values: List<String>) {
    private fun at(i: Int) = values[i].ifEmpty { null }
    operator fun component1() = at(0)
    operator fun component2() = at(1)
    operator fun component3() = at(2)
    operator fun component4() = at(3)
    operator fun component5() = at(4)
    operator fun component6() = at(5)
    operator fun component7() = at(6)
}

// A contact from a file. leftOut: how many details this app has no place for.
class Incoming(val fields: List<Field>, val groups: List<String>, val photo: ByteArray?, val starred: Boolean, val leftOut: Int, val isHidden: Boolean = false)

private val Unimportant = setOf(
    "X-ABLABEL", "X-ABADR", "X-ABUID", "X-ABSHOWAS", "X-PRODID", "X-IMAGEHASH", "X-IMAGETYPE", "X-SHARED-PHOTO-DISPLAY-PREF", STARRED, HIDDEN_MARK, KEPT_NAME, KEPT_TYPE,
)

fun fromVCard(card: VCard): Incoming {
    val fields = ArrayList<Field>()
    val groups = LinkedHashSet<String>()
    val notes = ArrayList<String>()
    var photo: ByteArray? = null
    var leftOut = 0
    // With the group they are in, which tells what belongs together
    val companies = ArrayList<Pair<String?, List<String>>>()
    val titles = ArrayList<Pair<String?, String>>()
    val labels = card.getExtendedProperties(LABEL)
        .filter { it.group != null && !it.value.isNullOrBlank() }
        .associate { it.group.lowercase() to VObjectPropertyValues.unescape(it.value).trim() }

    fun labelOf(property: VCardProperty) = property.group?.let { labels[it.lowercase()] }

    // known: what the types say. A name of its own wins, one that Apple knows is a type.
    fun add(kind: Kind, value: String?, property: VCardProperty, known: Int?, names: Map<Int, String> = emptyMap(), types: List<String> = emptyList()) {
        if (value.isNullOrBlank()) return
        val label = labelOf(property)
        val plain = label?.removeSurrounding(KNOWN_START, KNOWN_END)
        val named = plain?.let { text -> names.entries.find { it.value.equals(text, ignoreCase = true) }?.key }
        val first = types.any { it == "PREF" } || property.parameters.get("PREF").any { it == "1" }
        fields += when {
            named != null -> Field(kind, listOf(value.trim()), named, first = first)
            plain != null -> Field(kind, listOf(value.trim()), kind.custom, plain, first = first)
            known != null -> Field(kind, listOf(value.trim()), known, first = first)
            // "TYPE=Summer house", as Fossify writes it. Without anything that says more it is "Other", the last one.
            else -> (types - setOf("PREF", "INTERNET", "VOICE")).firstOrNull()
                ?.let { Field(kind, listOf(value.trim()), kind.custom, it.lowercase().replaceFirstChar(Char::uppercase), first = first) }
                ?: Field(kind, listOf(value.trim()), kind.types.last().first, first = first)
        }
    }

    for (property in card) {
        val types = property.parameters.types.flatMap { it.split(',', ';') }.map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        when (property) {
            is FormattedName, is StructuredName, is ProductId, is Revision, is Uid -> {}
            is Nickname -> property.values.filter { !it.isNullOrBlank() }.joinToString(", ").ifEmpty { null }?.let { fields += Field(Kind.NICKNAME, listOf(it)) }
            is Organization -> {
                val department = property.values.drop(1).filter { !it.isNullOrBlank() }.joinToString(", ") { it.trim() }
                companies += property.group?.lowercase() to listOf(property.values.getOrNull(0).orEmpty().trim(), department)
            }
            is Title -> if (!property.value.isNullOrBlank()) titles += property.group?.lowercase() to property.value.trim()
            is Telephone -> add(Kind.PHONE, property.text ?: property.uri?.number, property, phoneType(types), types = types)
            is ezvcard.property.Email -> add(Kind.EMAIL, property.value, property, emailType(types), types = types)
            is Address -> {
                val values = listOf(property.streetAddress, property.poBox, property.extendedAddress, property.postalCode, property.locality, property.region, property.country)
                    .map { it.orEmpty().trim() }
                if (values.any { it.isNotEmpty() }) {
                    val own = labelOf(property)?.removeSurrounding(KNOWN_START, KNOWN_END)
                    val type = when {
                        "HOME" in types -> StructuredPostal.TYPE_HOME
                        "WORK" in types -> StructuredPostal.TYPE_WORK
                        else -> StructuredPostal.TYPE_OTHER
                    }
                    fields += if (own != null) Field(Kind.ADDRESS, values, Kind.ADDRESS.custom, own) else Field(Kind.ADDRESS, values, type)
                }
            }
            is Birthday -> dateOf(property)?.let { fields += Field(Kind.DATE, listOf(it), Event.TYPE_BIRTHDAY) } ?: leftOut++
            is Anniversary -> dateOf(property)?.let { fields += Field(Kind.DATE, listOf(it), Event.TYPE_ANNIVERSARY) } ?: leftOut++
            is Impp -> messengerOf(property)?.let { fields += it } ?: leftOut++
            is Url -> if (!property.value.isNullOrBlank()) fields += Field(Kind.WEBSITE, listOf(property.value.trim()))
            is Note -> property.value?.trim()?.takeIf { it.isNotEmpty() && it !in notes }?.let { notes += it }
            is Categories -> property.values.mapNotNullTo(groups) { it?.trim()?.ifEmpty { null } }
            // One that is only a link would need the internet
            is Photo -> if (property.data != null && photo == null) photo = property.data else leftOut++
            is RawProperty -> {
                val name = property.propertyName.toString().uppercase()
                val value = VObjectPropertyValues.unescape(property.value.orEmpty()).trim()
                when {
                    name in Unimportant || value.isEmpty() -> {}
                    name == DATE || name == "X-ANNIVERSARY" -> {
                        val day = Day.parse(value)
                        val text = if (day == null) value else withoutYear(day, property).toString()
                        add(Kind.DATE, text, property, Event.TYPE_ANNIVERSARY.takeIf { name != DATE } ?: Event.TYPE_OTHER, DateNames)
                    }
                    name == RELATED -> add(Kind.RELATION, value, property, Relation.TYPE_RELATIVE, RelationNames)
                    name == "X-SPOUSE" -> add(Kind.RELATION, value, property, Relation.TYPE_SPOUSE)
                    name == ANDROID -> androidField(property.value)?.let { fields += it } ?: leftOut++
                    else -> leftOut++
                }
            }
            else -> leftOut++
        }
    }

    for ((group, company) in companies) {
        // The usual file has one of each, whatever their groups are
        val at = titles.indexOfFirst { it.first == group }.let { if (it < 0 && companies.size == 1) titles.lastIndex else it }
        fields += Field(Kind.WORK, company + if (at >= 0) titles.removeAt(at).second else "")
    }
    titles.mapTo(fields) { Field(Kind.WORK, listOf("", "", it.second)) }
    if (notes.isNotEmpty()) fields += Field(Kind.NOTE, listOf(notes.joinToString("\n\n")))
    // A contact without a name has something else in its place, and that must not become its name
    val others = fields.filter { it.kind == Kind.EMAIL }.map { it.value } + companies.map { it.second[COMPANY] } +
        // Many files have no other name than these. Only if the file says that there is none.
        if (card.structuredName == null) emptyList() else fields.filter { it.kind == Kind.NICKNAME || it.kind == Kind.WORK }.flatMap { it.values }
    nameOf(card, others, fields.filter { it.kind == Kind.PHONE }.map { plainNumber(it.value) })?.let { fields.add(0, it) }
    val whole = fields.filterNot { it.isEmpty }.distinctBy { listOf(it.kind, it.values, it.type, it.label) }
    return Incoming(whole, groups.toList(), photo, card.getExtendedProperty(STARRED)?.value == "1", leftOut, card.getExtendedProperty(HIDDEN_MARK)?.value == "1")
}

// Spaces around names would break the sorting (Fossify Contacts, pull request 574)
// others, numbers: what such a file has as the name of a contact without one
private fun nameOf(card: VCard, others: List<String>, numbers: List<String>): Field? {
    val name = card.structuredName
    if (name != null) {
        fun all(parts: List<String?>) = parts.mapNotNull { it?.trim()?.ifEmpty { null } }.joinToString(" ")
        val values = listOf(all(name.prefixes), name.given.orEmpty().trim(), all(name.additionalNames), name.family.orEmpty().trim(), all(name.suffixes))
        if (values.any { it.isNotEmpty() }) return Field(Kind.NAME, values)
    }
    // Some files have only the whole name (Fossify Contacts, pull request 497). For a company that is no name, nor is a number.
    val whole = card.formattedName?.value.orEmpty().trim()
    return if (whole in others || numbers.any { sameNumber(it, plainNumber(whole)) }) null else splitName(whole)
}

// null: there is none
fun splitName(whole: String): Field? {
    if (whole.isBlank()) return null
    val last = whole.substringAfterLast(' ', "")
    val first = if (last.isEmpty()) whole else whole.substringBeforeLast(' ').trim()
    return Field(Kind.NAME, listOf("", first, "", last, ""))
}

// null: a name of its own
private fun phoneType(types: List<String>): Int? {
    val rest = types - setOf("PREF", "VOICE", "MSG", "IPHONE", "TEXT", "OTHER")
    return when {
        rest.isEmpty() -> Phone.TYPE_OTHER
        "FAX" in rest -> if ("HOME" in rest) Phone.TYPE_FAX_HOME else if ("WORK" in rest) Phone.TYPE_FAX_WORK else Phone.TYPE_OTHER_FAX
        "PAGER" in rest -> Phone.TYPE_PAGER
        "CELL" in rest || "MOBILE" in rest -> if ("WORK" in rest) WORK_MOBILE else Phone.TYPE_MOBILE
        "MAIN" in rest -> Phone.TYPE_MAIN
        "HOME" in rest -> Phone.TYPE_HOME
        "WORK" in rest -> Phone.TYPE_WORK
        else -> null
    }
}

private fun emailType(types: List<String>): Int? {
    val rest = types - setOf("PREF", "INTERNET", "OTHER")
    return when {
        rest.isEmpty() -> Email.TYPE_OTHER
        "HOME" in rest -> Email.TYPE_HOME
        "WORK" in rest -> Email.TYPE_WORK
        "CELL" in rest || "MOBILE" in rest -> Email.TYPE_MOBILE
        else -> null
    }
}

private fun withoutYear(day: Day, property: VCardProperty) =
    if (day.year == NO_YEAR || day.year == OLD_NO_YEAR || day.year?.toString() == property.getParameter(OMIT_YEAR)) Day(null, day.month, day.day) else day

private fun dateOf(property: DateOrTimeProperty): String? {
    val date = property.date
    val partial = property.partialDate
    val day = when {
        date != null && date.isSupported(ChronoField.YEAR) && date.isSupported(ChronoField.DAY_OF_MONTH) ->
            Day.of(date.get(ChronoField.YEAR), date.get(ChronoField.MONTH_OF_YEAR), date.get(ChronoField.DAY_OF_MONTH))
        partial?.month != null && partial.date != null -> Day.of(partial.year, partial.month, partial.date)
        else -> null
    }
    return if (day != null) withoutYear(day, property).toString() else property.text?.trim()?.ifEmpty { null }
}

private fun messengerOf(property: Impp): Field? {
    val uri = property.uri ?: return null
    val handle = uri.schemeSpecificPart?.trim().orEmpty()
    if (handle.isEmpty()) return null
    val service = property.getParameter(SERVICE)
    val scheme = uri.scheme.orEmpty()
    return when {
        service != null && !service.equals("skype", true) && !service.equals("jabber", true) -> Field(Kind.MESSENGER, listOf(handle), Kind.MESSENGER.custom, service)
        property.isSkype || service.equals("skype", true) -> Field(Kind.MESSENGER, listOf(handle), 3)
        property.isXmpp || service.equals("jabber", true) || scheme.equals("jabber", true) -> Field(Kind.MESSENGER, listOf(handle), 7)
        else -> {
            val name = try {
                URLDecoder.decode(scheme, "UTF-8")
            } catch (_: IllegalArgumentException) {
                scheme
            }
            Field(Kind.MESSENGER, listOf(handle), Kind.MESSENGER.custom, name.replaceFirstChar(Char::uppercase))
        }
    }
}

// Android's own contacts app: "vnd.android.cursor.item/nickname;Ann;1;;;"
private fun androidField(value: String?): Field? {
    val parts = VObjectPropertyValues.parseSemiStructured(value ?: return null)
    val kind = Kind.of(parts.getOrNull(0)) ?: return null
    if (kind != Kind.NICKNAME && kind != Kind.DATE && kind != Kind.RELATION) return null
    val text = parts.getOrNull(1)?.trim()?.ifEmpty { null } ?: return null
    if (kind == Kind.NICKNAME) return Field(kind, listOf(text))
    return Field(kind, listOf(text), parts.getOrNull(2)?.toIntOrNull() ?: kind.firstType, parts.getOrNull(3).orEmpty())
}
