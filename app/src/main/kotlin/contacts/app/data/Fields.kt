// How fields are named, compared and shown
package contacts.app.data

import android.content.Context
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Im
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Relation
import contacts.app.R

// "Mobile", "Summer house"
fun typeName(context: Context, field: Field): String {
    val kind = field.kind
    if (kind.typeColumn == null) return context.getString(kind.title)
    if (field.type == kind.custom && field.label.isNotBlank()) return field.label
    kind.types.find { it.first == field.type }?.let { return context.getString(it.second) }
    if (field.type == kind.custom) return context.getString(R.string.type_other)
    // Rare ones have no text of this app, but one of Android
    return when (kind) {
        Kind.PHONE -> Phone.getTypeLabel(context.resources, field.type, field.label)
        Kind.EMAIL -> Email.getTypeLabel(context.resources, field.type, field.label)
        Kind.RELATION -> Relation.getTypeLabel(context.resources, field.type, field.label)
        Kind.MESSENGER -> @Suppress("DEPRECATION") Im.getProtocolLabel(context.resources, field.type, field.label)
        else -> context.getString(R.string.type_other)
    }.toString()
}

// The end of a number is the same with and without the code of the country
private const val NUMBER_END = 9

fun numberKey(number: String) = digitsOf(number).takeLast(NUMBER_END).ifEmpty { number }

private fun Field.key(): String = when (kind) {
    Kind.PHONE -> numberKey(value)
    else -> fold(values.filter { it.isNotBlank() }.joinToString(" ") { it.trim() })
}

private fun Card.mainName(): Field? {
    val names = of(Kind.NAME)
    // Android chooses one of several names
    return names.find { field -> fold(field.values.filter { it.isNotBlank() }.joinToString(" ")) == fold(name) } ?: names.firstOrNull()
}

// What is the same in several accounts only once
fun Card.visible(): List<Field> {
    val name = mainName()
    return Kind.entries.flatMap { kind ->
        if (kind == Kind.NAME) listOfNotNull(name) else of(kind).distinctBy { it.key() }
    }
}

// What can be changed here. Rows that are exactly the same in several accounts are one, see saveContact.
fun Card.editable(): List<Field> {
    val writable = entries.filter { it.canEdit }.mapTo(HashSet()) { it.id }
    val own = fields.filter { it.entry in writable }
    val name = mainName()?.takeIf { it.entry in writable } ?: own.find { it.kind == Kind.NAME }
    val shown = Kind.entries.flatMap { kind ->
        when {
            kind == Kind.NAME -> listOfNotNull(name)
            kind.single -> own.filter { it.kind == kind }.take(1)
            else -> own.filter { it.kind == kind }.distinctBy { listOf(it.values, it.type, it.label) }
        }
    }
    // Nothing of it can be changed: the name begins as it is, the rest is added beside it
    return if (writable.isEmpty()) listOfNotNull(mainName()?.copy(id = 0, entry = 0)) else shown
}

private const val PHOTO_KEY = "photo"

// To see whether a contact from a file is here already: it is if nothing in it would be new
class Known(cards: List<Card>) {
    private val byName = HashMap<String, MutableList<Set<String>>>()

    init {
        for (card in cards) add(card.fields, card.hasPhoto)
    }

    private fun nameKey(fields: List<Field>) = fields.find { it.kind == Kind.NAME }?.key().orEmpty()

    private fun keys(fields: List<Field>, hasPhoto: Boolean): Set<String> {
        val keys = fields.filter { it.kind != Kind.NAME }.mapTo(HashSet()) { it.kind.name + it.key() }
        if (hasPhoto) keys += PHOTO_KEY
        return keys
    }

    fun add(fields: List<Field>, hasPhoto: Boolean) {
        byName.getOrPut(nameKey(fields)) { ArrayList(1) } += keys(fields, hasPhoto)
    }

    fun has(contact: Incoming): Boolean {
        val keys = keys(contact.fields, contact.photo != null)
        return byName[nameKey(contact.fields)].orEmpty().any { it.containsAll(keys) }
    }
}
