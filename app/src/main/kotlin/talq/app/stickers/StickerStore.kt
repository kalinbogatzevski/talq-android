package talq.app.stickers

import android.content.Context
import android.graphics.BitmapFactory
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import talq.app.SessionState
import talq.app.files.mediaHttpClient
import talq.core.model.Sticker
import talq.core.model.StickerKey
import talq.core.model.StickerSet
import talq.core.model.isStickerId
import talq.core.model.parseStickerIndex
import talq.core.model.parseStickerSet
import talq.core.model.sameEmoji
import talq.core.model.stickerOf
import talq.core.repo.TalkSession

/**
 * The sticker sets on this phone (what a sticker is: `talq.core.model.Stickers`). As TalQ for desktop's
 * `StickerStore`, they come from three places:
 * - the app itself (`assets/stickers`);
 * - the account's server, where an administrator may offer sets at `/talq/stickers/` (`index.json`, then
 *   `<set>/set.json` and `<set>/<sticker>.png`). Looked at after sign-in; gone at sign-out;
 * - the public collection, asked only for a set that a message names and that is nowhere else.
 *
 * A set is used only once all of it is here. A message can name any set, so each is looked for once in a run of the
 * app and at most [MAX_LOOKS] are. No address is ever taken from a message. Main thread, but for the work inside.
 */
class StickerStore(context: Context, private val scope: CoroutineScope, private val session: () -> TalkSession?) {
    /** A set and where its pictures are, as the image loader takes it. */
    class Held(val set: StickerSet, val base: String, val rev: Int, val own: Boolean)

    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences("stickers", Context.MODE_PRIVATE) }
    private val root = File(appContext.filesDir, "stickers")
    private val disk = Mutex()
    private val lookedFor = HashSet<String>()
    private val downloads = Semaphore(4)

    private val _sets = MutableStateFlow<List<Held>>(emptyList())
    val sets: StateFlow<List<Held>> = _sets.asStateFlow()

    private val _recent = MutableStateFlow<List<StickerKey>>(emptyList())

    /** The ones sent last, newest first; some may be of a set that is not here now. */
    val recent: StateFlow<List<StickerKey>> = _recent.asStateFlow()

    private val publicClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    suspend fun run(state: StateFlow<SessionState>) {
        withContext(Dispatchers.IO) {
            _recent.value = prefs.getString(RECENT, null).orEmpty().split(' ').mapNotNull(StickerKey::parse)
        }
        reload()
        state.collectLatest { now ->
            when (now) {
                is SessionState.SignedIn -> {
                    delay(START_DELAY_MILLIS)   // the conversations first
                    refreshFromServer(now.session)
                }
                SessionState.SignedOut -> forgetServerSets()
                else -> Unit
            }
        }
    }

    fun find(key: StickerKey, among: List<Held> = sets.value): Sticker? =
        among.firstOrNull { it.set.id == key.set }?.set?.stickers?.firstOrNull { it.id == key.sticker }

    /** What the image loader draws for [key], or null. */
    fun picture(key: StickerKey, among: List<Held> = sets.value): String? =
        among.firstOrNull { it.set.id == key.set }?.let { it.base + key.sticker + ".png" }

    /** The sticker a message shows: the one its [referenceId] names, when it is here and [text] is its emoji. */
    fun shown(referenceId: String, text: String, among: List<Held>): StickerKey? {
        val key = stickerOf(referenceId) ?: return null
        return key.takeIf { k -> find(k, among)?.let { sameEmoji(it.emoji, text) } == true }
    }

    fun noteUsed(key: StickerKey) {
        val now = (listOf(key) + _recent.value.filter { it != key }).take(KEEP_RECENT)
        prefs.edit { putString(RECENT, now.joinToString(" ")) }
        _recent.value = now
    }

    /** A message names a sticker of [set], which is not here. */
    fun lookFor(set: String) {
        val open = session() ?: return
        if (sets.value.any { it.set.id == set } || lookedFor.size >= MAX_LOOKS || !lookedFor.add(set)) return
        scope.launch {
            if (fetch(set, 0, SERVER) { serverGet(open, "$set/$it") } || session() !== open) return@launch
            fetch(set, 0, PUBLIC) { get(publicClient, PUBLIC_SETS + "$set/$it") }
        }
    }

    private suspend fun refreshFromServer(open: TalkSession) {
        val offered = serverGet(open, "index.json")?.decodeToString()?.let(::parseStickerIndex) ?: return
        val gone = withContext(Dispatchers.IO) {
            disk.withLock {
                File(root, SERVER).listFiles().orEmpty().filter { it.name !in offered }.onEach { it.deleteRecursively() }.isNotEmpty()
            }
        }
        if (gone) reload()
        for ((id, rev) in offered) {
            if (sets.value.none { it.set.id == id && (it.own || it.rev == rev) }) fetch(id, rev, SERVER) { serverGet(open, "$id/$it") }
        }
    }

    private suspend fun forgetServerSets() {
        lookedFor.clear()
        withContext(Dispatchers.IO) { disk.withLock { File(root, SERVER).deleteRecursively() } }
        reload()
    }

    /** Brings the set [id] here, whole or not at all. */
    private suspend fun fetch(id: String, rev: Int, into: String, get: suspend (String) -> ByteArray?): Boolean {
        val account = session()
        val json = get("set.json") ?: return false
        val set = parseStickerSet(json.decodeToString())?.takeIf { it.id == id } ?: return false
        val pictures = coroutineScope {
            set.stickers.map { s -> async { downloads.withPermit { get("${s.id}.png")?.takeIf(::isPicture) } } }.awaitAll()
        }
        if (pictures.any { it == null } || session() !== account) return false
        val stored = withContext(Dispatchers.IO) {
            disk.withLock {
                val part = File(root, "part-$into-$id")
                val target = File(File(root, into), id)
                try {
                    part.deleteRecursively()
                    if (!part.mkdirs()) throw IOException("no folder")
                    set.stickers.forEachIndexed { i, s -> File(part, "${s.id}.png").writeBytes(checkNotNull(pictures[i])) }
                    File(part, "rev").writeText(rev.toString())
                    File(part, "set.json").writeBytes(json)
                    target.deleteRecursively()
                    target.parentFile?.mkdirs()
                    part.renameTo(target)
                } catch (_: IOException) {
                    false
                } finally {
                    part.deleteRecursively()
                }
            }
        }
        if (stored) reload()
        // Signed out while it was written: it was the account's.
        if (into == SERVER && session() !== account) forgetServerSets()
        return stored
    }

    private suspend fun reload() {
        _sets.value = withContext(Dispatchers.IO) { disk.withLock { read() } }
    }

    private fun read(): List<Held> {
        val out = LinkedHashMap<String, Held>()
        for (id in BUNDLED) {
            val json = try {
                appContext.assets.open("stickers/$id/set.json").use { it.readBytes().decodeToString() }
            } catch (_: IOException) {
                continue
            }
            parseStickerSet(json)?.let { out[id] = Held(it, "file:///android_asset/stickers/$id/", 0, own = true) }
        }
        for (kind in listOf(SERVER, PUBLIC)) {
            for (dir in File(root, kind).listFiles().orEmpty().sortedBy { it.name }) {
                if (!isStickerId(dir.name)) continue
                try {
                    val set = parseStickerSet(File(dir, "set.json").readText())?.takeIf { it.id == dir.name } ?: continue
                    val held = Held(set, "file://${dir.path}/", File(dir, "rev").readText().trim().toIntOrNull() ?: 0, own = false)
                    val have = out[set.id]
                    // The first one stays, unless a set of the app has grown since this version was made.
                    if (have == null || (have.own && set.stickers.size > have.set.stickers.size)) out[set.id] = held
                } catch (_: IOException) {
                    continue
                }
            }
        }
        return out.values.toList()
    }

    private suspend fun serverGet(open: TalkSession, path: String): ByteArray? =
        get(mediaHttpClient(open.files).newBuilder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build(),
            open.client.serverUrl + "/talq/stickers/" + path)

    /** Null for anything but a 200 of at most [MAX_BYTES]: a longer answer is dropped while it arrives. */
    private suspend fun get(client: OkHttpClient, url: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url(url).header("User-Agent", "TalQ").build()).execute().use { response ->
                val source = response.body.source()
                if (response.code != 200 || source.request(MAX_BYTES + 1)) null else source.readByteArray()
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun isPicture(bytes: ByteArray): Boolean {
        if (bytes.size > MAX_BYTES) return false
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outMimeType == "image/png" && o.outWidth in 1..MAX_SIDE && o.outHeight in 1..MAX_SIDE
    }

    private companion object {
        /** In the order they are shown. */
        val BUNDLED = listOf("koleda", "fox", "robot", "planet", "house")
        const val PUBLIC_SETS = "https://raw.githubusercontent.com/kalinbogatzevski/talq-stickers/main/"
        const val SERVER = "server"
        const val PUBLIC = "public"
        const val RECENT = "recent"
        const val KEEP_RECENT = 16
        const val MAX_LOOKS = 20
        const val MAX_BYTES = 200L * 1024
        const val MAX_SIDE = 1024
        const val START_DELAY_MILLIS = 4_000L
    }
}
