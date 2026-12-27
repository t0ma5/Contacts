// A contact as a QR code that the camera of another phone can read
package contacts.app.data

import android.content.Context
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

// leftOut: how many details didn't fit
class QrCode(val squares: BitMatrix, val leftOut: Int)

// More would fit, but then the squares get too small for many cameras
private const val MOST_BYTES = 800

// The most important first: what doesn't fit is taken away from the end
private val InCode = listOf(Kind.NAME, Kind.PHONE, Kind.EMAIL, Kind.ADDRESS)

// What can be in a code
fun forCode(card: Card): List<Field> = card.visible().filter { it.kind in InCode && !it.isEmpty }

// without: the numbers of fields that the user doesn't want in it.
// null: there is nothing to put in it, or not even the first detail fits
fun qrCode(context: Context, card: Card, without: Set<Long> = emptySet()): QrCode? {
    val fields = forCode(card).filter { it.kind == Kind.NAME || it.id !in without }
    for (count in fields.size downTo 1) {
        val part = Card(card.id, card.lookup, shownName(fields.take(count)), starred = false, hasPhoto = false, entries = emptyList(), fields = fields.take(count))
        val bytes = cardBytes(toVCard(context, part, null, ownNames = false))
        if (bytes.size <= MOST_BYTES) return QrCode(squares(bytes.toString(Charsets.UTF_8)), fields.size - count)
    }
    return null
}

private fun squares(text: String): BitMatrix {
    val hints = HashMap<EncodeHintType, Any>()
    hints[EncodeHintType.ERROR_CORRECTION] = ErrorCorrectionLevel.M
    // Only if it is needed: some readers don't understand the mark that this adds
    if (text.any { it.code > 127 }) hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
    // 0: one point for each square, with the empty border that readers need
    return QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
}
