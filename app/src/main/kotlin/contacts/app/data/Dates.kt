// Dates as Android keeps them in contacts: "1980-11-21", or "--11-21" without a year
package contacts.app.data

import java.time.DateTimeException
import java.time.LocalDate
import java.time.MonthDay
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Dashed = Regex("""(\d{4}|-)-(\d{1,2})-(\d{1,2})(?:[T ].*)?""")
private val Compact = Regex("""(\d{4}|--)(\d{2})(\d{2})(?:T.*)?""")

// year: null = not known
class Day(val year: Int?, val month: Int, val day: Int) {
    override fun toString() =
        if (year == null) String.format(Locale.ROOT, "--%02d-%02d", month, day) else String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day)

    // "21 November 1980"
    fun inWords(): String =
        if (year == null) MonthDay.of(month, day).format(DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH))
        else LocalDate.of(year, month, day).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH))

    companion object {
        // null: not a date that exists
        fun of(year: Int?, month: Int, day: Int): Day? = try {
            if (year == null) MonthDay.of(month, day) else LocalDate.of(year, month, day)
            Day(year, month, day).takeIf { year == null || year in 1..9999 }
        } catch (_: DateTimeException) {
            null
        }

        fun parse(text: String): Day? {
            val found = Dashed.matchEntire(text.trim()) ?: Compact.matchEntire(text.trim()) ?: return null
            val (year, month, day) = found.destructured
            return of(year.toIntOrNull(), month.toInt(), day.toInt())
        }
    }
}
