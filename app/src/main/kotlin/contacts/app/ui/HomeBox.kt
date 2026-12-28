// What an icon on the home screen opens
package contacts.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import contacts.app.R
import contacts.app.data.Card
import contacts.app.data.Kind
import contacts.app.data.visible

// onChoose: a number, or null for the page of the contact
@Composable
fun HomeBox(card: Card, onClose: () -> Unit, onChoose: (String?) -> Unit) {
    val numbers = remember(card) { card.visible().filter { it.kind == Kind.PHONE }.map { it.value }.distinct() }
    ActionBox(stringResource(R.string.icon_opens), null, onClose, listOf(Action(stringResource(R.string.cancel), onClick = onClose))) {
        Column {
            BoxRow(stringResource(R.string.this_contact), null) { onChoose(null) }
            for (number in numbers) BoxRow(number, stringResource(R.string.phone_app)) { onChoose(number) }
        }
    }
}
