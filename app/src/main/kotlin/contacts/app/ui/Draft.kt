// What is being typed in the editor. It survives when Android stops the app in the background.
package contacts.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import contacts.app.data.Card
import contacts.app.data.Day
import contacts.app.data.Field
import contacts.app.data.Kind
import contacts.app.data.editable
import contacts.app.data.withNew

// One field in the editor. parts: a date is typed as day, month and year, everything else as it is saved.
data class Line(val key: Int, val field: Field, val parts: List<String>, val isDate: Boolean) {
    // Shown under the field when saving was tried
    val isWrong get() = isDate && parts.any { it.isNotBlank() } && day() == null

    private fun day(): Day? {
        val (day, month, year) = parts.map { it.trim() }
        // "80" is more likely 1980 than the year 80
        if (year.isNotEmpty() && year.length != 4) return null
        if (year.isNotEmpty() && year.toIntOrNull() == null) return null
        return Day.of(year.toIntOrNull(), month.toIntOrNull() ?: return null, day.toIntOrNull() ?: return null)
    }

    fun toField(): Field {
        if (!isDate) return field.copy(values = parts)
        val now = day()?.toString().orEmpty()
        // "1980-11-21T00:00" and the like stay as they are if nobody changed them
        val isSame = Day.parse(field.value)?.toString() == now
        return field.copy(values = listOf(if (isSame) field.value else now))
    }

    companion object {
        fun of(key: Int, field: Field): Line {
            if (field.kind != Kind.DATE) return Line(key, field, field.values, false)
            if (field.isEmpty) return Line(key, field, listOf("", "", ""), true)
            // Something that is no date is shown as the text it is
            val day = Day.parse(field.value) ?: return Line(key, field, field.values, false)
            return Line(key, field, listOf(day.day.toString(), day.month.toString(), day.year?.toString().orEmpty()), true)
        }
    }
}

// before: what was there at the start. entries: of the contact, see Entry. photo: a file with the new one.
class Draft(val before: List<Field>, val entries: List<Long>, start: List<Line>, photo: String? = null, noPhoto: Boolean = false) {
    val lines = mutableStateListOf<Line>().apply { addAll(start) }
    var photo by mutableStateOf(photo)
    var noPhoto by mutableStateOf(noPhoto)
    private var nextKey = (start.maxOfOrNull { it.key } ?: 0) + 1

    val fields get() = lines.map { it.toField() }

    // before has the name of a contact that can't be changed, with id 0: that one alone is not a change
    val isChanged: Boolean
        get() = photo != null || noPhoto || lines.any { it.isWrong } || fields.filterNot { it.isEmpty } != before

    fun add(field: Field) {
        val line = Line.of(nextKey++, field)
        // Beside the others of its kind, in the order they are shown
        val at = lines.indexOfLast { it.field.kind <= field.kind }
        lines.add(at + 1, line)
    }

    fun change(line: Line) {
        val at = lines.indexOfFirst { it.key == line.key }
        if (at >= 0) lines[at] = line
    }

    fun remove(line: Line) {
        lines.removeAll { it.key == line.key }
    }

    companion object {
        // card: null = a new contact. given: what another app wants to add.
        fun of(card: Card?, given: List<Field> = emptyList()): Draft {
            val before = card?.editable().orEmpty().filterNot { it.isEmpty }
            // Compared with everything, also with what can't be changed
            val there = before + card?.fields.orEmpty()
            val shown = ArrayList(before + there.withNew(given).drop(there.size))
            // What most people type is there from the start
            if (shown.none { it.kind == Kind.NAME }) shown.add(0, Field.empty(Kind.NAME))
            if (shown.none { it.kind == Kind.PHONE }) shown += Field.empty(Kind.PHONE)
            shown.sortBy { it.kind }
            return Draft(before, card?.entries.orEmpty().map { it.id }, shown.mapIndexed { i, field -> Line.of(i, field) })
        }

        private fun pack(field: Field) = arrayListOf(field.kind.name, field.type.toString(), field.label, field.id.toString(), field.entry.toString(), field.first.toString()) + field.values

        private fun unpack(texts: List<String>) =
            Field(Kind.valueOf(texts[0]), texts.drop(6), texts[1].toInt(), texts[2], texts[3].toLong(), texts[4].toLong(), texts[5].toBoolean())

        private const val HEAD = 3

        // Lists of texts are what Android can keep
        val Keeper: Saver<Draft?, ArrayList<ArrayList<String>>> = Saver(
            save = { draft ->
                if (draft == null) return@Saver null
                val all = ArrayList<ArrayList<String>>()
                all += arrayListOf(draft.photo.orEmpty(), draft.noPhoto.toString(), draft.before.size.toString(), draft.entries.joinToString(" "))
                draft.before.mapTo(all) { ArrayList(pack(it)) }
                for (line in draft.lines) {
                    all += arrayListOf(line.key.toString(), line.isDate.toString(), line.parts.size.toString()).apply {
                        addAll(line.parts)
                        addAll(pack(line.field))
                    }
                }
                all
            },
            restore = { all ->
                val (photo, noPhoto, count, entries) = all[0]
                val before = all.subList(1, 1 + count.toInt()).map(::unpack)
                val lines = all.drop(1 + count.toInt()).map { texts ->
                    val parts = texts[2].toInt()
                    Line(texts[0].toInt(), unpack(texts.drop(HEAD + parts)), texts.subList(HEAD, HEAD + parts).toList(), texts[1].toBoolean())
                }
                Draft(before, entries.split(' ').mapNotNull { it.toLongOrNull() }, lines, photo.ifEmpty { null }, noPhoto.toBoolean())
            },
        )
    }
}
