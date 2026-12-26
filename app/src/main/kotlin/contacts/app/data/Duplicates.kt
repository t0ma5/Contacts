// Contacts that may be the same person. They are joined with Android's own link between entries: nothing is deleted or copied.
package contacts.app.data

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.provider.ContactsContract
import android.provider.ContactsContract.AggregationExceptions
import android.provider.ContactsContract.RawContacts
import androidx.annotation.StringRes
import contacts.app.R

enum class Why(@param:StringRes val text: Int) {
    NAME(R.string.same_name),
    NUMBER(R.string.same_number),
    EMAIL(R.string.same_email),
}

class Duplicate(val one: Person, val two: Person, val why: Set<Why>)

// Two entries, the smaller number first, as Android keeps them
typealias Link = Pair<Long, Long>

private fun link(a: Long, b: Long): Link = if (a < b) a to b else b to a

// What somebody decided about entries, here or in another app
class Links(val together: Set<Link>, val apart: Set<Link>)

fun readLinks(resolver: ContentResolver): Links {
    val together = HashSet<Link>()
    val apart = HashSet<Link>()
    resolver.rows(
        AggregationExceptions.CONTENT_URI,
        arrayOf(AggregationExceptions.TYPE, AggregationExceptions.RAW_CONTACT_ID1, AggregationExceptions.RAW_CONTACT_ID2),
    ) {
        val pair = link(it.getLong(1), it.getLong(2))
        when (it.getInt(0)) {
            AggregationExceptions.TYPE_KEEP_TOGETHER -> together += pair
            AggregationExceptions.TYPE_KEEP_SEPARATE -> apart += pair
        }
    }
    return Links(together, apart)
}

// A number that more contacts than this have is the one of a company or a house, not of a person
private const val CROWD = 8

private const val NUMBER_KEY = 9

private val Between = Regex("""[^\p{L}\p{N}]+""")

// null: nothing to compare
private fun nameKey(name: String): String? {
    // A contact without a name is shown with its number or e-mail
    if ('@' in name) return null
    // "Virtanen, Anna" and "Anna Virtanen"
    val words = fold(name).split(Between).filter { it.isNotEmpty() }
    return if (words.none { word -> word.any(Char::isLetter) }) null else words.sorted().joinToString(" ")
}

// Those with the most in common first, then in the order of people. apart: "Not the same" was said about these.
fun findDuplicates(people: List<Person>, apart: Set<Link>): List<Duplicate> {
    val found = HashMap<Pair<Int, Int>, MutableSet<Why>>()

    fun compare(why: Why, keys: (Person) -> Collection<String>, same: (Person, Person) -> Boolean = { _, _ -> true }) {
        val groups = HashMap<String, MutableList<Int>>()
        people.forEachIndexed { i, person -> for (key in keys(person).toSet()) groups.getOrPut(key) { ArrayList(1) } += i }
        for (group in groups.values) {
            if (group.size > CROWD && why != Why.NAME) continue
            for (a in group.indices) {
                // With very many of one name only neighbours: the others follow when those are joined
                val last = if (group.size > CROWD) minOf(a + 1, group.lastIndex) else group.lastIndex
                for (b in a + 1..last) {
                    if (same(people[group[a]], people[group[b]])) found.getOrPut(group[a] to group[b]) { sortedSetOf<Why>() } += why
                }
            }
        }
    }

    compare(Why.NAME, { listOfNotNull(nameKey(it.name)) })
    compare(
        Why.NUMBER,
        { person -> person.numbers.map { number -> plainNumber(number).let { plain -> digitsOf(plain).takeIf { it.length >= NUMBER_KEY }?.takeLast(NUMBER_KEY) ?: plain } } },
    ) { one, two -> one.numbers.any { a -> two.numbers.any { b -> sameNumber(plainNumber(a), plainNumber(b)) } } }
    compare(Why.EMAIL, { person -> person.emails.map { it.trim().lowercase() } })

    return found.entries
        .sortedWith(compareBy({ -it.value.size }, { it.key.first }, { it.key.second }))
        .map { (pair, why) -> Duplicate(people[pair.first], people[pair.second], why) }
        .filter { it.one.entries.isNotEmpty() && it.two.entries.isNotEmpty() }
        .filter { pair -> pair.one.entries.none { a -> pair.two.entries.any { b -> link(a, b) in apart } } }
}

// Android takes at most 500 at once
private const val AT_ONCE = 400

// types: for each pair the type of AggregationExceptions that it gets
private fun write(resolver: ContentResolver, types: Map<Link, Int>) {
    val operations = types.map { (pair, type) ->
        ContentProviderOperation.newUpdate(AggregationExceptions.CONTENT_URI)
            .withValue(AggregationExceptions.TYPE, type)
            .withValue(AggregationExceptions.RAW_CONTACT_ID1, pair.first)
            .withValue(AggregationExceptions.RAW_CONTACT_ID2, pair.second)
            .build()
    }
    for (part in operations.chunked(AT_ONCE)) resolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(part))
}

private fun write(resolver: ContentResolver, pairs: Collection<Link>, type: Int) = write(resolver, pairs.associateWith { type })

// Each entry of one with each of two
private fun between(one: List<Long>, two: List<Long>): List<Link> = one.flatMap { a -> two.filter { it != a }.map { b -> link(a, b) } }.distinct()

// The type each pair has now. A pair without a link is left to Android.
private fun typesOf(resolver: ContentResolver, pairs: Collection<Link>): Map<Link, Int> {
    val links = readLinks(resolver)
    return pairs.associateWith {
        when (it) {
            in links.together -> AggregationExceptions.TYPE_KEEP_TOGETHER
            in links.apart -> AggregationExceptions.TYPE_KEEP_SEPARATE
            else -> AggregationExceptions.TYPE_AUTOMATIC
        }
    }
}

// The contact of each entry. One that is gone is not in it.
private fun contactsOf(resolver: ContentResolver, entries: Collection<Long>): Map<Long, Long> {
    val contacts = HashMap<Long, Long>()
    if (entries.isEmpty()) return contacts
    resolver.rows(
        RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.CONTACT_ID),
        "${RawContacts._ID} IN (${entries.joinToString(",")}) AND ${RawContacts.DELETED}=0",
    ) {
        if (!it.isNull(1)) contacts[it.getLong(0)] = it.getLong(1)
    }
    return contacts
}

// All entries of the contact that these belong to now. It may have got more or lost some since the page read it.
private fun entriesNow(resolver: ContentResolver, entries: List<Long>): List<Long> {
    val contact = contactWith(resolver, entries) ?: return emptyList()
    val all = ArrayList<Long>()
    resolver.rows(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.CONTACT_ID}=$contact AND ${RawContacts.DELETED}=0", order = RawContacts._ID) {
        all += it.getLong(0)
    }
    return all
}

private fun areOne(resolver: ContentResolver, sides: List<List<Long>>): Boolean {
    val all = sides.flatten()
    val contacts = contactsOf(resolver, all)
    return contacts.size == all.size && contacts.values.toSet().size == 1
}

// No contact has entries of two sides
private fun areApart(resolver: ContentResolver, sides: List<List<Long>>): Boolean {
    val contacts = contactsOf(resolver, sides.flatten())
    val each = sides.map { side -> side.mapNotNull { contacts[it] }.toSet() }
    for (a in each.indices) for (b in a + 1..each.lastIndex) if (each[a].any { it in each[b] }) return false
    return true
}

// What was written, so it can be taken back exactly. before: the type each pair had. sides: the entries of the contacts it was
// about, as they really were. contacts: how many there are afterwards.
class Change(val before: Map<Link, Int>, val sides: List<List<Long>>, val contacts: Int)

// The two contacts as they are now, by entries that were read some time ago. null: one is gone, or they are one contact already.
private fun sidesNow(resolver: ContentResolver, one: List<Long>, two: List<Long>): List<List<Long>>? {
    val sides = listOf(entriesNow(resolver, one), entriesNow(resolver, two))
    return if (sides.any { it.isEmpty() } || sides[0].any { it in sides[1] }) null else sides
}

// one, two: the entries of two contacts. null: one of them is gone, they are one already, or Android didn't join them.
fun join(resolver: ContentResolver, one: List<Long>, two: List<Long>): Change? {
    val sides = sidesNow(resolver, one, two) ?: return null
    val before = typesOf(resolver, between(sides[0], sides[1]))
    write(resolver, before.keys, AggregationExceptions.TYPE_KEEP_TOGETHER)
    if (areOne(resolver, sides)) return Change(before, sides, 1)
    // Android didn't do it, for example because the contact would get too large. The links must not stay and join them some day later.
    write(resolver, before)
    return null
}

// As it was before join
fun undoJoin(resolver: ContentResolver, change: Change): Boolean {
    val pairs = change.before.keys
    write(resolver, pairs, AggregationExceptions.TYPE_KEEP_SEPARATE)
    // With that link the two would not be offered as duplicates again. If Android then joins them by itself, the link must stay.
    write(resolver, change.before)
    if (!areApart(resolver, change.sides)) write(resolver, pairs, AggregationExceptions.TYPE_KEEP_SEPARATE)
    return areApart(resolver, change.sides)
}

// "Not the same": they are not offered any more, and Android doesn't join them by itself either. null: one of them is gone.
fun keepApart(resolver: ContentResolver, one: List<Long>, two: List<Long>): Change? {
    val sides = sidesNow(resolver, one, two) ?: return null
    val before = typesOf(resolver, between(sides[0], sides[1]))
    write(resolver, before.keys, AggregationExceptions.TYPE_KEEP_SEPARATE)
    return Change(before, sides, 2)
}

// For keepApart and separate: the links that were there before
fun takeBack(resolver: ContentResolver, change: Change) = write(resolver, change.before)

// The contacts that were joined by hand, which is what "Separate" goes back to. Empty: nothing was joined by hand.
// Two entries without a link between them were one contact before the join, so they stay one part. An entry without any link
// was put here by Android itself, such as that of WhatsApp: it is in no part and goes where Android puts it.
fun partsOf(entries: List<Long>, together: Set<Link>): List<List<Long>> {
    val rest = entries.filterTo(ArrayList()) { a -> entries.any { b -> a != b && link(a, b) in together } }
    val parts = ArrayList<List<Long>>()
    while (rest.isNotEmpty()) {
        val part = arrayListOf(rest.removeAt(0))
        var at = 0
        while (at < part.size) {
            val near = rest.filter { link(it, part[at]) !in together }
            part += near
            rest -= near.toSet()
            at++
        }
        parts += part
    }
    return if (parts.size > 1) parts else emptyList()
}

// parts: see partsOf. null: it didn't work, and the links are as before.
fun separate(resolver: ContentResolver, parts: List<List<Long>>): Change? {
    val pairs = parts.indices.flatMap { a -> (a + 1..parts.lastIndex).flatMap { b -> between(parts[a], parts[b]) } }
    val before = typesOf(resolver, pairs)
    write(resolver, pairs, AggregationExceptions.TYPE_KEEP_SEPARATE)
    if (areApart(resolver, parts)) {
        // With these links they would never be offered as duplicates again. If Android then joins them by itself, the links must stay.
        write(resolver, pairs, AggregationExceptions.TYPE_AUTOMATIC)
        if (!areApart(resolver, parts)) write(resolver, pairs, AggregationExceptions.TYPE_KEEP_SEPARATE)
    }
    if (!areApart(resolver, parts)) {
        write(resolver, before)
        return null
    }
    // Entries that were joined one after the other can fall into more contacts than there are parts
    return Change(before, parts, contactsOf(resolver, parts.flatten()).values.toSet().size)
}
