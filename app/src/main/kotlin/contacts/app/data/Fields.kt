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

// How a number is written doesn't matter: spaces, lines, brackets. What is dialled does.
private const val FILLERS = " -()./\u00A0"

private fun plainNumber(number: String): String {
    val plain = number.filter { it !in FILLERS }
    return (if (plain.startsWith("00")) "+" + plain.drop(2) else plain).ifEmpty { number }
}

// The end of a number is the same with and without the code of the country
private const val NUMBER_END = 9

private fun sameNumber(one: String, other: String): Boolean {
    val a = plainNumber(one)
    val b = plainNumber(other)
    if (a == b) return true
    // Both tell their country: then they differ
    if (a.startsWith("+") && b.startsWith("+")) return false
    val endA = digitsOf(a).takeLast(NUMBER_END)
    return endA.length == NUMBER_END && endA == digitsOf(b).takeLast(NUMBER_END)
}

private fun Field.words() = fold(values.filter { it.isNotBlank() }.joinToString(" ") { it.trim() })

private fun Card.mainName(): Field? {
    val names = of(Kind.NAME)
    // Android chooses one of several names
    return names.find { field -> fold(field.values.filter { it.isNotBlank() }.joinToString(" ")) == fold(name) } ?: names.firstOrNull()
}

// What is exactly the same in several accounts only once. This is also what files and backups get,
// so a birthday and an anniversary on the same day, or a number with two types, must both be here.
fun Card.visible(): List<Field> {
    val name = mainName()
    return Kind.entries.flatMap { kind ->
        if (kind == Kind.NAME) listOfNotNull(name) else of(kind).distinctBy { field ->
            listOf(if (kind == Kind.PHONE) plainNumber(field.value) else field.values.map { it.trim() }, field.type, field.label)
        }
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

// To see whether a contact from a file is here already: it is if nothing in it would be new
class Known(cards: List<Card>) {
    private class Contact(val fields: List<Field>, val hasPhoto: Boolean)

    private val byName = HashMap<String, MutableList<Contact>>()

    init {
        for (card in cards) add(card.fields, card.hasPhoto)
    }

    private fun nameOf(fields: List<Field>) = fields.find { it.kind == Kind.NAME }?.words().orEmpty()

    // The types of numbers and addresses differ from app to app. For a date or a person they are what it is about.
    private fun covers(here: Field, new: Field): Boolean = here.kind == new.kind && when (new.kind) {
        Kind.PHONE -> sameNumber(here.value, new.value)
        Kind.DATE, Kind.RELATION, Kind.MESSENGER -> here.words() == new.words() && here.type == new.type && here.label.equals(new.label, ignoreCase = true)
        else -> here.words() == new.words()
    }

    fun add(fields: List<Field>, hasPhoto: Boolean) {
        byName.getOrPut(nameOf(fields)) { ArrayList(1) } += Contact(fields, hasPhoto)
    }

    fun has(contact: Incoming): Boolean = byName[nameOf(contact.fields)].orEmpty().any { here ->
        (contact.photo == null || here.hasPhoto) &&
            contact.fields.all { new -> new.kind == Kind.NAME || here.fields.any { covers(it, new) } }
    }
}
