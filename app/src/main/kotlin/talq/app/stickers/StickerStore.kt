package talq.app.stickers

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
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
import talq.core.model.StickerOffer
import talq.core.model.StickerSet
import talq.core.model.isStickerId
import talq.core.model.parseStickerIndex
import talq.core.model.parseStickerOffers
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
 * - the public collection, asked for a set that a message names and that is nowhere else, and for its list when the
 *   person opens "Add stickers". Its sets are drawn wherever they are met, but only added ones are offered to send.
 *
 * A set is used only once all of it is here. A message can name any set, so in a run of the app each is looked for
 * at most every [LOOK_AGAIN_MILLIS] and no more than [MAX_LOOKS] are. No address is ever taken from a message. Main thread, but for the work inside.
 */
class StickerStore(context: Context, private val scope: CoroutineScope, private val session: () -> TalkSession?) {
    /** A set and where its pictures are, as the image loader takes it. */
    class Held(val set: StickerSet, val base: String, val rev: Int, val own: Boolean, val fromCollection: Boolean = false)

    /** The list of the public collection. */
    sealed interface Collection {
        data object Unknown : Collection
        data object Asking : Collection
        data object Failed : Collection

        /** Without the sets the app itself or the server has. */
        class Here(val offers: List<StickerOffer>) : Collection
    }

    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences("stickers", Context.MODE_PRIVATE) }
    private val root = File(appContext.filesDir, "stickers")
    private val disk = Mutex()
    private val lookedFor = HashMap<String, Long>()
    private val downloads = Semaphore(4)
    private var askedAt = 0L

    private val _sets = MutableStateFlow<List<Held>>(emptyList())
    val sets: StateFlow<List<Held>> = _sets.asStateFlow()

    private val _recent = MutableStateFlow<List<StickerKey>>(emptyList())

    /** The ones sent last, newest first; some may be of a set that is not here now. */
    val recent: StateFlow<List<StickerKey>> = _recent.asStateFlow()

    private val _collection = MutableStateFlow<Collection>(Collection.Unknown)
    val collection: StateFlow<Collection> = _collection.asStateFlow()

    private val _added = MutableStateFlow<List<String>>(emptyList())

    /** The public sets the person added; one that is not in [sets] yet is on its way. */
    val added: StateFlow<List<String>> = _added.asStateFlow()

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
            _added.value = storedAdded
        }
        reload()
        state.collectLatest { now ->
            when (now) {
                is SessionState.SignedIn -> {
                    // A server's own sets are for its people: not offered in an account on another one.
                    val server = now.session.credentials.server
                    val before = prefs.getString(SERVER_OF, null)
                    if (before != null && before != server) forgetServerSets()
                    prefs.edit { putString(SERVER_OF, server) }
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
        if (sets.value.any { it.set.id == set }) return
        // The network may have been away: again after a while, when the message is shown again.
        val now = SystemClock.elapsedRealtime()
        val before = lookedFor[set]
        if (if (before == null) lookedFor.size >= MAX_LOOKS else now - before < LOOK_AGAIN_MILLIS) return
        lookedFor[set] = now
        scope.launch {
            if (fetch(set, 0, SERVER) { serverGet(open, "$set/$it") } || session() !== open) return@launch
            fetchPublic(set, 0)
        }
    }

    /** The sets to send from: all but the public ones nobody added here. */
    fun offered(among: List<Held>, added: List<String>): List<Held> = among.filter { !it.fromCollection || it.set.id in added }

    /** Where a picture of [offer] is, for a set that is not here. */
    fun offerPicture(offer: StickerOffer, sticker: String): String = PUBLIC_SETS + offer.id + "/" + sticker + ".png"

    fun askCollection() {
        if (_collection.value == Collection.Asking) return
        val before = _collection.value
        if (before !is Collection.Here) _collection.value = Collection.Asking
        scope.launch {
            val list = get(publicClient, PUBLIC_SETS + "index.json")?.decodeToString()?.let(::parseStickerOffers)
            val offers = list?.filter { o -> sets.value.none { it.set.id == o.id && !it.fromCollection } }
            _collection.value = if (offers != null) Collection.Here(offers) else before as? Collection.Here ?: Collection.Failed
            // Added sets that are not here yet: added on another device, or the network was away.
            for (o in offers.orEmpty()) if (o.id in _added.value) bring(o.id)
            for (o in offers.orEmpty()) {
                if (sets.value.any { it.set.id == o.id && it.rev != o.rev }) fetchPublic(o.id, o.rev)
            }
        }
    }

    private val _bringing = MutableStateFlow<Set<String>>(emptySet())

    /** Public sets on their way here. */
    val bringing: StateFlow<Set<String>> = _bringing.asStateFlow()

    /** Fetches an offered set so that all of it can be looked at; it is not added by that. */
    fun bring(set: String) {
        val offer = (_collection.value as? Collection.Here)?.offers?.firstOrNull { it.id == set } ?: return
        if (set in _bringing.value || sets.value.any { it.set.id == set }) return
        _bringing.value += set
        scope.launch {
            fetchPublic(set, offer.rev)
            _bringing.value -= set   // an added one stays added: it is looked for again (askCollection)
        }
    }

    /** What is stored: the public sets added here, and those removed again (settings sync tells them from "never added"). */
    val storedAdded: List<String> get() = storedSets(ADDED)
    val storedRemoved: List<String> get() = storedSets(REMOVED)

    /** A set was added or removed. */
    var onAddedChanged: (String) -> Unit = {}

    /** Stored at once; its pictures come when they can. */
    fun add(set: String) {
        if (!isStickerId(set)) return
        if (set !in storedAdded) keepAdded(set, true)
        if (sets.value.any { it.set.id == set }) return
        if ((_collection.value as? Collection.Here)?.offers?.any { it.id == set } == true) bring(set) else askCollection()
    }

    /** Its pictures stay: messages show them. */
    fun remove(set: String) {
        if (isStickerId(set)) keepAdded(set, false)
    }

    private fun storedSets(key: String): List<String> = prefs.getString(key, null).orEmpty().split(' ').filter { isStickerId(it) }

    private fun keepAdded(set: String, added: Boolean) {
        val now = storedAdded - set + if (added) listOf(set) else emptyList()
        val removed = (storedRemoved - set + if (added) emptyList() else listOf(set)).takeLast(KEEP_REMOVED)
        prefs.edit {
            putString(ADDED, now.joinToString(" "))
            putString(REMOVED, removed.joinToString(" "))
        }
        _added.value = now
        onAddedChanged(set)
    }

    private suspend fun fetchPublic(set: String, rev: Int): Boolean = fetch(set, rev, PUBLIC) { get(publicClient, PUBLIC_SETS + "$set/$it") }

    /** The stickers are opened: a new set on the server needs no restart. The question is tiny, and asked once in a while. */
    fun refreshIfDue() {
        val open = session() ?: return
        if (askedAt != 0L && SystemClock.elapsedRealtime() - askedAt < ASK_GAP_MILLIS) return
        scope.launch { refreshFromServer(open) }
    }

    private suspend fun refreshFromServer(open: TalkSession) {
        askedAt = SystemClock.elapsedRealtime()
        if (_added.value.any { a -> a !in _bringing.value && sets.value.none { it.set.id == a } }) askCollection()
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
        askedAt = 0L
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
                    val held = Held(set, "file://${dir.path}/", File(dir, "rev").readText().trim().toIntOrNull() ?: 0, own = false, fromCollection = kind == PUBLIC)
                    val have = out[set.id]
                    // The first one stays, unless a set of the app has grown since this version was made.
                    if (have == null || (have.own && set.stickers.size > have.set.stickers.size)) out[set.id] = if (have == null) held else Held(set, held.base, held.rev, own = true)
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

        /** Whose the sets in [SERVER] are. */
        const val SERVER_OF = "server_of"
        const val ADDED = "added"
        const val REMOVED = "removed"
        const val KEEP_REMOVED = 60
        const val KEEP_RECENT = 16
        const val MAX_LOOKS = 20
        const val LOOK_AGAIN_MILLIS = 5 * 60_000L
        const val MAX_BYTES = 200L * 1024
        const val MAX_SIDE = 1024
        const val START_DELAY_MILLIS = 4_000L
        const val ASK_GAP_MILLIS = 30_000L
    }
}
