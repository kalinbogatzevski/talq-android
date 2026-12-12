package talq.app.call

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What others see behind the user in a call. The words and their order are TalQ for desktop's. */
enum class BackgroundMode(val id: String, val label: String) {
    Off("off", "Off"),
    Blur("blur", "Blur"),
    Image("image", "Image"),
}

/** The mode, and the picture [BackgroundMode.Image] shows (a key of [CallBackgroundStore]; kept while another mode is on). */
data class CallBackgroundChoice(val mode: BackgroundMode, val picture: String)

/** One picture that comes with the app: its file under `assets/backgrounds/` and its name in the picker. */
data class BundledBackground(val key: String, val label: String)

/**
 * The call background, on this device (signing out keeps it; with "Keep my settings in sync" on it follows the
 * account's settings file as `call_background`, but the user's own picture never leaves the device): Off, Blur or
 * Image, and which picture. Off until the user picks something. Stored like TalQ for desktop's `Talk/Backgrounds` group: whether a
 * background is on, its type, and the picture, so a later Off keeps the type and picture for the next time.
 *
 * The user's own picture is copied into the app's files (`files/call_background/own-<time>.jpg`, at most 1280 px on
 * its long edge, turned upright, without its metadata); a new one replaces it. Its key is `own:<time>`, so a new
 * picture is a new key and everything showing the old one loads again.
 *
 * Main thread, except [open] and [importOwn]'s file work.
 */
class CallBackgroundStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("call_background", Context.MODE_PRIVATE)

    private val _own = MutableStateFlow(ownKeyOnDisk(appContext))

    /** The key of the user's own picture, or null while they have none. */
    val own: StateFlow<String?> = _own.asStateFlow()

    private val _choice = MutableStateFlow(read())

    /** The background as chosen; [BackgroundMode.Off] until one is picked. */
    val choice: StateFlow<CallBackgroundChoice> = _choice.asStateFlow()

    /** Off, Blur, or Image (with the picture picked last, or the first one that comes with the app). */
    fun setMode(mode: BackgroundMode) {
        val edit = prefs.edit().putBoolean(KEY_ENABLED, mode != BackgroundMode.Off)
        if (mode != BackgroundMode.Off) edit.putString(KEY_TYPE, mode.id)
        edit.apply()
        _choice.value = read()
    }

    /** Shows [key] behind the user (Image mode). */
    fun setPicture(key: String) {
        prefs.edit().putBoolean(KEY_ENABLED, true).putString(KEY_TYPE, BackgroundMode.Image.id).putString(KEY_PICTURE, key).apply()
        _choice.value = read()
    }

    /**
     * Copies the picture at [uri] (from the system photo picker) as the user's own and shows it. False when it could
     * not be read or decoded; the previous picture is kept then.
     */
    suspend fun importOwn(uri: Uri): Boolean {
        val key = withContext(Dispatchers.IO) {
            try {
                copyOwn(uri)
            } catch (e: Exception) {
                Log.w(TAG, "the picture could not be used (${e::class.simpleName})")
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        } ?: return false
        _own.value = key
        setPicture(key)
        return true
    }

    /**
     * What is STORED, for settings sync: null while nothing was ever picked here (no `enabled` stored), so a
     * background nobody chose is no claim; otherwise the choice as it shows (a picture that is gone reads as the
     * one shown in its place, as everywhere else).
     */
    val storedChoice: CallBackgroundChoice?
        get() = if (prefs.contains(KEY_ENABLED)) read() else null

    /**
     * Settings sync's setter: [mode], and for [BackgroundMode.Image] the bundled picture [picture] (never the user's
     * own: another device's own picture is not here). It STORES before it changes [choice], because the sync's
     * nudge collector runs inside this call and reads the stored value at once; and it stores even a value already
     * in effect, so a synced value is never left unset. Off keeps the stored type and picture, as [setMode] does.
     * False when there is nothing to store (an Image without a bundled picture).
     */
    fun storeSynced(mode: BackgroundMode, picture: String?): Boolean {
        if (mode == BackgroundMode.Image && bundled.none { it.key == picture }) return false
        val edit = prefs.edit().putBoolean(KEY_ENABLED, mode != BackgroundMode.Off)
        if (mode != BackgroundMode.Off) edit.putString(KEY_TYPE, mode.id)
        if (mode == BackgroundMode.Image) edit.putString(KEY_PICTURE, picture)
        edit.apply()
        _choice.value = read()
        return true
    }

    private fun read(): CallBackgroundChoice {
        val mode = if (!prefs.getBoolean(KEY_ENABLED, false)) BackgroundMode.Off
        else if (prefs.getString(KEY_TYPE, null) == BackgroundMode.Image.id) BackgroundMode.Image
        else BackgroundMode.Blur
        val stored = prefs.getString(KEY_PICTURE, null)
        // A picture that is no longer there (an own picture replaced or removed, a name a later version dropped)
        // falls back to the first one that comes with the app.
        val picture = stored?.takeIf { key -> bundled.any { it.key == key } || (key == _own.value) } ?: bundled.first().key
        return CallBackgroundChoice(mode, picture)
    }

    /** Worker thread. Decodes, turns upright, shrinks and writes the picture; then removes any older own picture. */
    private fun copyOwn(uri: Uri): String? {
        val resolver = appContext.contentResolver
        fun open(): InputStream = resolver.openInputStream(uri) ?: throw IOException("no stream")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE_PX) sample *= 2
        val decoded = open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: return null
        val exif = runCatching { open().use { ExifInterface(it) } }.getOrNull()
        val scale = minOf(1f, MAX_EDGE_PX.toFloat() / maxOf(decoded.width, decoded.height))
        val m = Matrix()
        m.postScale(scale, scale)
        // As in Staging.shrink: the flip first, then the rotation.
        if (exif?.isFlipped == true) m.postScale(-1f, 1f)
        exif?.rotationDegrees?.takeIf { it != 0 }?.let { m.postRotate(it.toFloat()) }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
        // Drawn onto white: a picture with transparent parts would otherwise come out black there.
        val opaque = Bitmap.createBitmap(upright.width, upright.height, Bitmap.Config.ARGB_8888)
        Canvas(opaque).apply {
            drawColor(android.graphics.Color.WHITE)
            drawBitmap(upright, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        if (upright !== decoded) upright.recycle()
        decoded.recycle()
        val dir = File(appContext.filesDir, OWN_DIR).apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        val part = File(dir, "own-$stamp.jpg.part")
        try {
            part.outputStream().use { out -> if (!opaque.compress(Bitmap.CompressFormat.JPEG, OWN_QUALITY, out)) throw IOException("not written") }
        } finally {
            opaque.recycle()
        }
        val file = File(dir, "own-$stamp.jpg")
        if (!part.renameTo(file)) {
            part.delete()
            return null
        }
        dir.listFiles()?.filter { it.name != file.name }?.forEach { it.delete() }
        return "$OWN_PREFIX$stamp"
    }

    companion object {
        private const val TAG = "TalqBackground"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_TYPE = "type"
        private const val KEY_PICTURE = "picture"
        private const val OWN_DIR = "call_background"
        private const val OWN_PREFIX = "own:"
        private const val OWN_QUALITY = 85
        private const val MAX_EDGE_PX = 1280

        /** The pictures that come with the app, in TalQ for desktop's order and with its names. */
        val bundled: List<BundledBackground> = listOf(
            BundledBackground("1_office.jpg", "Office"),
            BundledBackground("2_home.jpg", "Home"),
            BundledBackground("3_abstract.jpg", "Abstract"),
            BundledBackground("4_beach.jpg", "Beach"),
            BundledBackground("5_park.jpg", "Park"),
            BundledBackground("6_theater.jpg", "Theater"),
            BundledBackground("7_library.jpg", "Library"),
            BundledBackground("8_space_station.jpg", "Space Station"),
        )

        fun isOwn(key: String): Boolean = key.startsWith(OWN_PREFIX)

        /** The picture behind [key], or null when there is none (any thread; the caller closes it). */
        fun open(context: Context, key: String): InputStream? = try {
            if (isOwn(key)) {
                val file = File(File(context.filesDir, OWN_DIR), "own-${key.removePrefix(OWN_PREFIX)}.jpg")
                if (file.isFile) file.inputStream() else null
            } else if (bundled.any { it.key == key }) {
                context.assets.open("backgrounds/$key")
            } else {
                null
            }
        } catch (e: IOException) {
            null
        }

        /**
         * Decodes [key] no smaller than [minEdgePx] on its long edge where the picture is that large (a power-of-two
         * step down from the file), or null. Any thread but the main one.
         */
        fun decode(context: Context, key: String, minEdgePx: Int): Bitmap? = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open(context, key)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                null
            } else {
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minEdgePx) sample *= 2
                open(context, key)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }

        private fun ownKeyOnDisk(context: Context): String? =
            File(context.filesDir, OWN_DIR).listFiles()
                ?.mapNotNull { f -> f.name.removePrefix("own-").removeSuffix(".jpg").takeIf { f.name.endsWith(".jpg") && it.all(Char::isDigit) && it.isNotEmpty() } }
                ?.maxByOrNull { it.toLong() }
                ?.let { "$OWN_PREFIX$it" }
    }
}
