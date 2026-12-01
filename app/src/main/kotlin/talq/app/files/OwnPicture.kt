package talq.app.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * A picked photo made ready to be the user's own picture: the middle square of it, upright (the EXIF rotation and
 * flip applied to the pixels), at most [OWN_PICTURE_PX] on a side, as JPEG. The server takes only an exactly square
 * image and does not crop it itself. The new JPEG carries none of the original's metadata (no location, no camera
 * details); a transparent part becomes white, not JPEG's black. Null when the picture could not be read or decoded.
 * Slow: not on the main thread.
 */
fun ownPictureJpeg(context: Context, uri: Uri): ByteArray? = try {
    squareJpeg { context.contentResolver.openInputStream(uri) ?: throw IOException("no stream") }
} catch (e: Exception) {
    // Unreadable (gone, or the picker's permission to read it is), or not a picture this phone can decode.
    null
} catch (e: OutOfMemoryError) {
    null
}

private fun squareJpeg(open: () -> java.io.InputStream): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    // The smallest power-of-two size whose short edge is still at least the wanted size, and never a decoded picture
    // of more than MAX_DECODED_PIXELS (a long panorama would not fit in memory whole).
    var sample = 1
    while (minOf(width, height) / (sample * 2) >= OWN_PICTURE_PX) sample *= 2
    while ((width.toLong() / sample) * (height.toLong() / sample) > MAX_DECODED_PIXELS) sample *= 2
    val decoded = open().use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: return null
    val exif = runCatching { open().use { ExifInterface(it) } }.getOrNull()

    val side = minOf(decoded.width, decoded.height)
    val target = minOf(side, OWN_PICTURE_PX)
    // Drawn into a bitmap made at the exact size: a scaled copy could come out a pixel short on one side, and the
    // server refuses a picture that is not exactly square.
    val out = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val middle = target / 2f
        // As in Staging.shrink: the flip first, then the rotation. Turning or mirroring a square about its middle
        // keeps it the same square, so the middle square is cut first.
        if (exif != null) {
            val degrees = exif.rotationDegrees
            if (degrees != 0) canvas.rotate(degrees.toFloat(), middle, middle)
            if (exif.isFlipped) canvas.scale(-1f, 1f, middle, middle)
        }
        val left = (decoded.width - side) / 2
        val top = (decoded.height - side) / 2
        canvas.drawBitmap(
            decoded,
            Rect(left, top, left + side, top + side),
            Rect(0, 0, target, target),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        val bytes = ByteArrayOutputStream()
        if (!out.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes)) return null
        return bytes.toByteArray()
    } finally {
        out.recycle()
        decoded.recycle()
    }
}

/** The side of the own picture sent: the server keeps 512 and 64 pixel copies of it. */
const val OWN_PICTURE_PX = 512

private const val JPEG_QUALITY = 90
private const val MAX_DECODED_PIXELS = 16L * 1024 * 1024
