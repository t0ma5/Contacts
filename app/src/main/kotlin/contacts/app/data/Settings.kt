package contacts.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

// Kept on disk; the screens that read a value are drawn again when it changes
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var light by Saved(store, "light", false)
    var sortByLast by Saved(store, "sortByLast", false)
    var showLastFirst by Saved(store, "showLastFirst", false)
    var showNumbers by Saved(store, "showNumbers", false)

    // Android was asked for access once. If it says no without a question after that, only its settings can help.
    var askedAccess by Saved(store, "askedAccess", false)

    // The folder for the automatic backup, empty = off
    var backupFolder by Saved(store, "backupFolder", "")
    var backupTime by Saved(store, "backupTime", 0L)

    // What was in the last file, to see whether something changed
    var backupHash by Saved(store, "backupHash", "")
    var backupFailed by Saved(store, "backupFailed", false)
}

class Saved<T : Any>(private val store: SharedPreferences, private val name: String, default: T) : ReadWriteProperty<Any?, T> {
    private var value by mutableStateOf(read(default))

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = value

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        this.value = value
        store.edit {
            when (value) {
                is Boolean -> putBoolean(name, value)
                is Long -> putLong(name, value)
                is String -> putString(name, value)
                else -> error("Can't save $name")
            }
        }
    }

    // A value of another type can only come from another version of the app: it counts as missing
    @Suppress("UNCHECKED_CAST")
    private fun read(default: T): T = try {
        when (default) {
            is Boolean -> store.getBoolean(name, default)
            is Long -> store.getLong(name, default)
            is String -> store.getString(name, default)
            else -> error("Can't read $name")
        } as T
    } catch (_: ClassCastException) {
        default
    }
}
