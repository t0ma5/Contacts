// Numbers without the code of a country: "040 123 4567" works at home only, "+358 40 1234567" everywhere.
// Android knows the rules of each country. Everything here takes time: not on the main thread, unless it says otherwise.
package contacts.app.data

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.util.Log
import java.util.Locale

// Android refuses more than 500 changes at once
private const val MOST = 400

// row: its number in Android's contacts
class NumberChange(val row: Long, val from: String, val to: String)

// One number of a contact. It can be in several accounts, and written differently in each.
class LocalNumber(val person: Person, val changes: List<NumberChange>) {
    val id get() = changes[0].row
    val from get() = changes[0].from
    val to get() = changes[0].to
}

// "FI". Of the SIM card, or else of the network or the language. Empty: nobody knows. Quick.
fun homeCountry(context: Context): String {
    val phone = context.getSystemService(TelephonyManager::class.java)
    val told = try {
        listOf(phone?.simCountryIso, phone?.networkCountryIso)
    } catch (e: RuntimeException) {
        // A tablet without a phone in it
        Log.w("Contacts", "No country", e)
        emptyList()
    }
    val all = Locale.getISOCountries()
    return (told + Locale.getDefault().country).firstNotNullOfOrNull { code -> code?.uppercase(Locale.ROOT)?.takeIf { it in all } }.orEmpty()
}

// "Finland"
fun countryName(code: String): String = Locale.Builder().setRegion(code).build().displayCountry

// null: it has a code already, or it isn't a whole number of that country. Emergency and other short numbers stay as they are.
fun withCountry(number: String, country: String): String? {
    val plain = plainNumber(number)
    // Also not one with a pause or a star in it: that is for a machine
    if (plain.any { it !in '0'..'9' }) return null
    val whole = PhoneNumberUtils.formatNumberToE164(plain, country) ?: return null
    // With spaces. In some countries Android leaves the code out again.
    return PhoneNumberUtils.formatNumber(whole, country)?.takeIf { plainNumber(it) == whole } ?: whole
}

// In the order of people. Without what only another app may change.
fun findLocal(context: Context, people: List<Person>, country: String): List<LocalNumber> {
    val resolver = context.contentResolver
    val accounts = Accounts(context)
    val editable = HashSet<Long>()
    resolver.rows(RawContacts.CONTENT_URI, arrayOf(RawContacts._ID, RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE), "${RawContacts.DELETED}=0") {
        val name = it.getString(1)
        val type = it.getString(2)
        if (accounts.canEdit(if (name.isNullOrEmpty() || type.isNullOrEmpty()) null else android.accounts.Account(name, type))) editable += it.getLong(0)
    }
    val found = HashMap<Long, MutableList<NumberChange>>()
    resolver.rows(
        Data.CONTENT_URI, arrayOf(Data._ID, Data.CONTACT_ID, Data.RAW_CONTACT_ID, Phone.NUMBER),
        "${Data.MIMETYPE}=?", arrayOf(Phone.CONTENT_ITEM_TYPE), Data._ID,
    ) {
        val number = it.getString(3)
        if (it.getLong(2) in editable && !number.isNullOrBlank()) {
            withCountry(number, country)?.let { to -> found.getOrPut(it.getLong(1)) { ArrayList(1) } += NumberChange(it.getLong(0), number, to) }
        }
    }
    return people.flatMap { person -> found[person.id].orEmpty().groupBy { it.to }.values.map { LocalNumber(person, it) } }
}

// Only where the number is still the same as before. Returns what was changed: all of it, or less if Android refused some.
fun changeNumbers(resolver: ContentResolver, changes: List<NumberChange>): List<NumberChange> {
    val done = ArrayList<NumberChange>()
    for (some in changes.chunked(MOST)) {
        val operations = some.mapTo(ArrayList()) {
            ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Data.CONTENT_URI, it.row))
                .withSelection("${Phone.NUMBER}=?", arrayOf(it.from))
                .withValue(Phone.NUMBER, it.to)
                .build()
        }
        try {
            val results = resolver.applyBatch(ContactsContract.AUTHORITY, operations)
            done += some.filterIndexed { i, _ -> (results[i].count ?: 0) > 0 }
        } catch (e: Exception) {
            // What was done before can still be undone
            if (done.isEmpty()) throw e
            Log.w("Contacts", "Not all numbers changed", e)
            break
        }
    }
    return done
}
