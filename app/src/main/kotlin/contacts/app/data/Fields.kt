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

fun plainNumber(number: String): String {
    val plain = number.filter { it !in FILLERS }
    return (if (plain.startsWith("00")) "+" + plain.drop(2) else plain).ifEmpty { number }
}

// The end of a number is the same with and without the code of the country
private const val NUMBER_END = 9

// Both as plainNumber gives them
fun sameNumber(a: String, b: String): Boolean {
    if (a == b) return true
    // Both tell their country: then they differ
    if (a.startsWith("+") && b.startsWith("+")) return false
    val endA = digitsOf(a).takeLast(NUMBER_END)
    return endA.length == NUMBER_END && endA == digitsOf(b).takeLast(NUMBER_END)
}

fun oneLine(text: String) = text.map { if (it.isISOControl()) ' ' else it }.joinToString("")

private fun Field.words() = fold(values.filter { it.isNotBlank() }.joinToString(" ") { it.trim() })

private fun Card.mainName(): Field? {
    val names = of(Kind.NAME)
    // Android chooses one of several names
    return names.find { field -> fold(field.values.filter { it.isNotBlank() }.joinToString(" ")) == fold(name) } ?: names.firstOrNull()
}

// Two apps often write one number differently: "040 123 4567" and "+358 40 123 4567". The one with the country stays.
private fun withoutTwins(phones: List<Field>): List<Field> {
    val result = ArrayList<Field>()
    for (field in phones) {
        val number = plainNumber(field.value)
        val at = result.indexOfFirst { it.type == field.type && it.label == field.label && sameNumber(plainNumber(it.value), number) }
        if (at < 0) {
            result += field
            continue
        }
        val there = result[at]
        val better = if (number.startsWith("+") && !plainNumber(there.value).startsWith("+")) field else there
        result[at] = better.copy(first = there.first || field.first)
    }
    return result
}

// What is the same in several accounts only once. This is also what files and backups get,
// so a birthday and an anniversary on the same day, or a number with two types, must both be here.
fun Card.visible(): List<Field> {
    val name = mainName()
    return Kind.entries.flatMap { kind ->
        when (kind) {
            Kind.NAME -> listOfNotNull(name)
            Kind.PHONE -> withoutTwins(of(kind))
            else -> of(kind).distinctBy { field -> Triple(field.values.map { it.trim() }, field.type, field.label) }
        }
    }
}

// With the name and what the user wants to give away
fun Card.only(keep: (Field) -> Boolean): Card {
    val some = visible().filter { it.kind == Kind.NAME || keep(it) }
    // Without a name of its own it would be called by its number, which may be what the user left out
    return Card(id, lookup, shownName(some), starred = false, hasPhoto = hasPhoto, entries = entries, fields = some)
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

// Without what is here already. What a contact has only once is never replaced.
fun List<Field>.withNew(new: List<Field>): List<Field> {
    val all = toMutableList()
    for (field in new) {
        if (field.isEmpty) continue
        val isThere = all.any {
            it.kind == field.kind && when {
                field.kind.single -> true
                field.kind == Kind.PHONE -> sameNumber(plainNumber(it.value), plainNumber(field.value))
                else -> it.words() == field.words()
            }
        }
        if (!isThere) all += field
    }
    return all
}

// What of "new" has no place, because a contact has it only once and this one has another already. The name is left out:
// the user chose this contact knowing its name.
fun List<Field>.noPlaceFor(new: List<Field>): List<Kind> = new
    .filter { field -> field.kind.single && field.kind != Kind.NAME && !field.isEmpty }
    .filter { field -> any { it.kind == field.kind && !it.isEmpty && it.words() != field.words() } }
    .map { it.kind }
    .distinct()

// To see whether a contact from a file is here already: it is if nothing in it would be new
class Known(private val context: Context, cards: List<Card>) {
    // Made ready once: many contacts can have the same name, or none
    private class Part(val kind: Kind, val text: String, val type: String)
    private class Contact(val parts: List<Part>, val hasPhoto: Boolean)

    private val byName = HashMap<String, MutableList<Contact>>()

    init {
        for (card in cards) add(card.fields, card.hasPhoto)
    }

    private fun nameOf(fields: List<Field>) = fields.find { it.kind == Kind.NAME }?.words().orEmpty()

    // The types of numbers and addresses differ from app to app. For a date or a person they are what it is about.
    // By their name, because that is what a file has: an old "ICQ" comes back as a name of its own.
    private fun parts(fields: List<Field>) = fields.filter { it.kind != Kind.NAME }.map {
        val hasMeaning = it.kind == Kind.DATE || it.kind == Kind.RELATION || it.kind == Kind.MESSENGER
        Part(
            it.kind,
            if (it.kind == Kind.PHONE) plainNumber(it.value) else it.words(),
            if (hasMeaning) fold(oneLine(typeName(context, it)).trim()) else "",
        )
    }

    private fun covers(here: Part, new: Part) = here.kind == new.kind && here.type == new.type &&
        if (new.kind == Kind.PHONE) sameNumber(here.text, new.text) else here.text == new.text

    fun add(fields: List<Field>, hasPhoto: Boolean) {
        byName.getOrPut(nameOf(fields)) { ArrayList(1) } += Contact(parts(fields), hasPhoto)
    }

    // What a contact of the same name here doesn't have. If there are several, of the one that has most. null: nobody has this name.
    class Missing(val fields: List<Field>, val photo: Boolean)

    fun missing(contact: Incoming): Missing? {
        val there = byName[nameOf(contact.fields).ifEmpty { return null }] ?: return null
        val fields = contact.fields.filter { it.kind != Kind.NAME }
        val parts = parts(fields)
        return there
            .map { here -> Missing(fields.filterIndexed { i, _ -> here.parts.none { covers(it, parts[i]) } }, contact.photo != null && !here.hasPhoto) }
            .minByOrNull { it.fields.size + if (it.photo) 1 else 0 }
    }

    fun has(contact: Incoming): Boolean {
        val there = byName[nameOf(contact.fields)] ?: return false
        val parts = parts(contact.fields)
        return there.any { here ->
            (contact.photo == null || here.hasPhoto) && parts.all { new -> here.parts.any { covers(it, new) } }
        }
    }
}
