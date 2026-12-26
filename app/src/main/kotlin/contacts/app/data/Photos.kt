package contacts.app.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.min

// Android keeps photos of contacts at this size at most
private const val SIDE = 720

// A contact is sent to Android in one piece, which must stay well below 1 MB
private const val MOST_BYTES = 400_000

// The middle of a picture as a square JPEG. null: it can't be read.
fun squarePhoto(resolver: ContentResolver, uri: Uri): ByteArray? = shrink(ImageDecoder.createSource(resolver, uri), square = true)

// A photo from a file, as it is if it is small enough
fun fittingPhoto(bytes: ByteArray): ByteArray? =
    if (bytes.size <= MOST_BYTES && (bytes.isJpeg() || bytes.isPng())) bytes else shrink(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), square = false)

private fun ByteArray.isJpeg() = size > 2 && this[0] == 0xFF.toByte() && this[1] == 0xD8.toByte()

private fun ByteArray.isPng() = size > 2 && this[0] == 0x89.toByte() && this[1] == 'P'.code.toByte()

private fun shrink(source: ImageDecoder.Source, square: Boolean): ByteArray? = try {
    val picture = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val width = info.size.width
        val height = info.size.height
        val part = min(1f, SIDE / (if (square) min(width, height) else maxOf(width, height)).toFloat())
        decoder.setTargetSize((width * part).toInt().coerceAtLeast(1), (height * part).toInt().coerceAtLeast(1))
    }
    val side = min(picture.width, picture.height)
    val whole = if (square) Bitmap.createBitmap(picture, (picture.width - side) / 2, (picture.height - side) / 2, side, side) else picture
    ByteArrayOutputStream().use {
        whole.compress(Bitmap.CompressFormat.JPEG, 88, it)
        it.toByteArray()
    }
} catch (_: IOException) {
    null
}
