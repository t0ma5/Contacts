package contacts.app.ui

import android.os.Build
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import contacts.app.R
import contacts.app.data.newPlace
import contacts.app.data.placeName
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsPage(hands: Hands, onClose: () -> Unit) {
    val app = hands.app
    val settings = app.settings
    val context = LocalContext.current
    var showLicences by remember { mutableStateOf(false) }

    // Read again when the user comes back from Android's settings
    val life by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val place by produceState("", life) {
        if (app.people.canRead) value = withContext(Dispatchers.IO) { placeName(context, newPlace(context).account) }
    }

    ToolScreen(stringResource(R.string.settings), onClose) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.page().padding(bottom = 24.dp)) {
                Group(R.string.settings_list)
                Setting(R.string.sort_last, null, settings.sortByLast) {
                    settings.sortByLast = it
                    app.people.refresh()
                }
                Setting(R.string.show_last_first, R.string.show_last_first_note, settings.showLastFirst) { settings.showLastFirst = it }
                Setting(R.string.show_numbers, null, settings.showNumbers) { settings.showNumbers = it }
                Setting(R.string.light_theme, null, settings.light) { settings.light = it }

                Group(R.string.settings_backup)
                if (settings.backupFolder.isEmpty()) {
                    Press(stringResource(R.string.backup_on), stringResource(R.string.backup_on_note)) { hands.chooseBackupFolder() }
                } else {
                    Press(stringResource(R.string.backup_folder), app.backup.folderName()) { hands.chooseBackupFolder() }
                    val last = settings.backupTime
                    Press(
                        stringResource(R.string.backup_now),
                        when {
                            settings.backupFailed -> stringResource(R.string.backup_failed)
                            last == 0L -> stringResource(R.string.backup_never)
                            else -> stringResource(R.string.backup_last, time(context.resources.configuration.locales[0], DateFormat.is24HourFormat(context), last))
                        },
                    ) {
                        app.scope.launch { app.files.news.trySend(context.getString(if (app.backup.run(always = true)) R.string.backup_done else R.string.backup_failed)) }
                    }
                    Press(stringResource(R.string.backup_off), stringResource(R.string.backup_off_note)) { app.backup.turnOff() }
                }

                if (app.people.canRead) {
                    Group(R.string.settings_contacts)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                        Press(stringResource(R.string.new_go_to), place) { openPlaceSettings(hands) }
                    }
                    Press(stringResource(R.string.import_file), stringResource(R.string.import_note)) { hands.import() }
                    Press(stringResource(R.string.export), stringResource(R.string.export_note)) { hands.export(null) }
                }

                Group(R.string.settings_about)
                Press(stringResource(R.string.licences), stringResource(R.string.licences_note)) { showLicences = true }
            }
        }
    }
    if (showLicences) {
        ActionBox(stringResource(R.string.licences), stringResource(R.string.licences_text), { showLicences = false }, listOf(Action(stringResource(R.string.close), strong = true) { showLicences = false }))
    }
}

// "21 Nov 2025 · 14:05"
private fun time(locale: Locale, is24: Boolean, millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(if (is24) "d MMM yyyy · HH:mm" else "d MMM yyyy · h:mm a", locale))
