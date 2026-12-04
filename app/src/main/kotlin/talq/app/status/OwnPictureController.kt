package talq.app.status

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.SingletonImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import talq.app.Brand
import talq.app.SessionState
import talq.app.files.ownPictureJpeg
import talq.core.TalkError
import talq.core.repo.TalkSession

/** What runs on the own picture. */
enum class PictureWork { Changing, Removing }

/** What the picture actions show. */
data class OwnPictureUi(
    /** Signed in, and the server is not known to refuse a change: the actions can be offered. */
    val available: Boolean = false,
    /** What runs now; null when nothing does. */
    val work: PictureWork? = null,
    /** The last change or removal failed: one line for the user; null otherwise. */
    val error: String? = null,
    /** The picture is one the user set ("Remove picture" is offered); null while that is not known. */
    val custom: Boolean? = null,
    /** What last worked while a screen showed the actions: a short line says so; null otherwise. */
    val done: PictureWork? = null,
    /** The server refuses picture changes: the actions are gone and one line says why. */
    val refused: Boolean = false,
)

/**
 * The signed-in user's own picture ([appContainer][talq.app.AppContainer]`.ownPicture`): change it to a picked photo
 * or remove it, from the status sheet and from Settings. Nextcloud has no setting or capability that says whether a
 * server allows it, so the actions are offered until the server refuses one ([TalkError.Forbidden]: its own 403, or
 * a web server rule in front of it); then they are hidden for that account until the process ends, after one toast.
 * A probe that changes nothing ([probe]) may hide them earlier, but only until it is asked again: for some accounts
 * this is the only way to set a picture.
 * The branded build never offers them: its organisation's server sets the pictures from elsewhere and refuses the
 * route.
 *
 * After a change or a removal the picture shows anew at once, in this app only: the copies the image loader kept of
 * the own picture are dropped (memory and disk; the loader never asks the server again for a copy it holds), and
 * [versionOf] gives every request for it a new memory key, so pictures on screen load again. Other people may see
 * the old one for a while: nothing tells their apps of the change (a browser keeps it up to a day, an app like this
 * one until its own cache lets it go).
 *
 * MAIN THREAD ONLY. One change or removal at a time, on the container's scope, so closing the screen that started it
 * does not cut it. A photo picked while Android had ended the app waits for the session.
 */
class OwnPictureController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val onUnauthorized: () -> Unit,
) {

    private val _ui = MutableStateFlow(OwnPictureUi())
    val ui: StateFlow<OwnPictureUi> = _ui.asStateFlow()

    /** [TalkClient.userAvatarPrefix][talq.core.TalkClient.userAvatarPrefix] of the signed-in user; empty without one. */
    private var prefix by mutableStateOf("")

    /** Counts the changes and removals of this process; never goes back, so a new request never equals an old one. */
    private var version by mutableIntStateOf(0)

    private var session: TalkSession? = null
    private var job: Job? = null
    private var lookJob: Job? = null

    /** A photo picked before the session was open (the app was started again behind the picker). */
    private var pending: Uri? = null

    /** Nobody is signed in: a photo picked now is dropped, never kept for the next account. */
    private var signedOutNow = false

    /**
     * [prefix] of the account whose server refused a change or removal in this process: the actions stay hidden for it.
     * Only a real refusal sets it ([refused]); a probe never clears it.
     */
    private var refusedFor: String? = null

    /** The last [probe] of this session found the route refused: hidden until a probe says otherwise. */
    private var probeRefused = false
    private var probeJob: Job? = null

    /** The screens showing the actions now: a failure while none is shown is said in a toast. */
    private var watchers = 0

    /**
     * What a request for [url] adds to its memory key: the number of the last change when [url] is the own picture,
     * else 0 (nothing). Read in composition, so a picture on screen is asked for again when it changes.
     */
    fun versionOf(url: String): Int {
        val own = prefix
        return if (own.isNotEmpty() && url.startsWith(own)) version else 0
    }

    /** Follows the session for as long as the process lives. */
    suspend fun run(states: StateFlow<SessionState>) {
        states.collect { state ->
            signedOutNow = state is SessionState.SignedOut
            val s = (state as? SessionState.SignedIn)?.session
            if (s != null) {
                attach(s)
            } else {
                detach()
                if (signedOutNow) pending = null
            }
        }
    }

    private fun attach(s: TalkSession) {
        if (session === s) return
        detach()
        session = s
        prefix = s.client.userAvatarPrefix(s.user.userId)
        val refusedHere = refusedFor == prefix
        _ui.value = OwnPictureUi(available = !Brand.isBranded && !refusedHere, refused = refusedHere)
        probe(s)
        if (watchers > 0) look()
        pending?.let {
            pending = null
            change(it)
        }
    }

    private fun detach() {
        job?.cancel()
        lookJob?.cancel()
        probeJob?.cancel()
        job = null
        lookJob = null
        probeJob = null
        probeRefused = false
        session = null
        prefix = ""
        _ui.value = OwnPictureUi()
    }

    /** Signed out (any path): stop what runs and forget the account's picture state. */
    fun signedOut() {
        pending = null
        detach()
    }

    /**
     * A screen with the actions is shown ([on]) or gone. The first one asks whether the picture is one the user set;
     * when the last one goes, a failure line it showed goes with it.
     */
    fun watching(on: Boolean) {
        watchers = (watchers + if (on) 1 else -1).coerceAtLeast(0)
        if (on && watchers == 1) {
            // Only the probe said no: asked again (the rule may be gone, or the answer was a passing one).
            if (probeRefused) session?.let(::probe)
            look()
        }
        if (watchers == 0) _ui.update { it.copy(error = null, done = null) }
    }

    /** Show [text] as the actions' failure line, or in a toast when they are not on screen. */
    fun say(text: String) {
        if (watchers > 0) _ui.update { it.copy(error = text, done = null) } else Toast.makeText(appContext, text, Toast.LENGTH_LONG).show()
    }

    /**
     * Does the server refuse picture changes ([TalkClient.ownAvatarRefused])? Asked when the session opens, and again
     * when a screen with the actions opens while the last answer was yes. Yes hides the actions before anyone taps
     * them, but only until the next answer: a refusal of this request is a hint, not the change refused (it may also
     * be a passing one). A no shows them again. A real refusal ([refusedFor]) wins: nothing is asked over it. No
     * answer changes nothing: the change itself still finds out.
     */
    private fun probe(s: TalkSession) {
        if (Brand.isBranded || refusedFor == prefix || probeJob?.isActive == true) return
        probeJob = scope.launch {
            try {
                val refusedNow = s.client.ownAvatarRefused()
                // Signed out, or a change or removal was refused meanwhile.
                if (session !== s || refusedFor == prefix) return@launch
                probeRefused = refusedNow
                _ui.update { it.copy(available = !refusedNow, refused = refusedNow, error = if (refusedNow) null else it.error) }
                // Shown again: whether the picture is one the user set was not asked while they were hidden.
                if (!refusedNow && watchers > 0) look()
            } catch (e: CancellationException) {
                throw e
            } catch (e: TalkError) {
                Log.w(TAG, "picture route not probed: ${e::class.simpleName}")
            }
        }
    }

    /** Whether the picture is one the user set, once per session (a change or removal sets it from then on). */
    private fun look() {
        val s = session ?: return
        if (!_ui.value.available || _ui.value.custom != null || lookJob?.isActive == true) return
        // A change or removal that ends meanwhile knows better.
        val asked = version
        lookJob = scope.launch {
            try {
                val custom = s.client.hasCustomAvatar(s.user.userId)
                if (session === s && version == asked && _ui.value.work == null) _ui.update { it.copy(custom = custom) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TalkError) {
                Log.w(TAG, "own picture not looked at: ${e::class.simpleName}")
            }
        }
    }

    /** Make the photo at [uri] the own picture: its middle square, upright, 512 px, JPEG (see [ownPictureJpeg]). */
    fun change(uri: Uri) {
        val s = session
        if (s == null) {
            if (!signedOutNow) pending = uri
            return
        }
        start(s, PictureWork.Changing) {
            val image = withContext(Dispatchers.Default) { ownPictureJpeg(appContext, uri) }
                ?: return@start "That picture couldn't be read."
            s.client.setOwnAvatar(image)
            null
        }
    }

    /** Remove the own picture: the server makes its default one again. */
    fun remove() {
        val s = session ?: return
        start(s, PictureWork.Removing) {
            s.client.removeOwnAvatar()
            null
        }
    }

    /** Run [step] (null = done, else the line to show), then show the result. One at a time. */
    private fun start(s: TalkSession, work: PictureWork, step: suspend () -> String?) {
        if (_ui.value.work != null || !_ui.value.available) return
        _ui.update { it.copy(work = work, error = null, done = null) }
        job = scope.launch {
            var failed: String? = null
            try {
                failed = step()
                if (failed == null && session === s) {
                    forgetCopies(s)
                    _ui.update { it.copy(custom = work == PictureWork.Changing, done = if (watchers > 0) work else null) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TalkError) {
                // The class only: a refusal's words are the server's, and a web server's page is never kept.
                Log.w(TAG, "own picture not ${if (work == PictureWork.Changing) "changed" else "removed"}: ${e::class.simpleName}")
                when (e) {
                    is TalkError.Unauthorized -> onUnauthorized()
                    is TalkError.Forbidden -> if (session === s) refused()
                    else -> failed = errorText(e, work)
                }
            } finally {
                if (session === s) _ui.update { it.copy(work = null) }
            }
            if (failed != null && session === s) say(failed)
        }
    }

    /**
     * Drop every copy the image loader holds of the own picture, then count a change so the pictures on screen load
     * again. The disk copies are kept under their URL: those of the sizes the app asks for, light and dark, and of
     * any other size found in memory.
     */
    private suspend fun forgetCopies(s: TalkSession) {
        val loader = SingletonImageLoader.get(appContext)
        val own = s.client.userAvatarPrefix(s.user.userId)
        val memory = loader.memoryCache
        val held = memory?.keys?.filter { it.key.startsWith(own) }.orEmpty()
        val urls = buildSet {
            for (size in AVATAR_SIZES) for (dark in listOf(false, true)) add(s.client.userAvatarUrl(s.user.userId, size, dark))
            held.mapTo(this) { it.key }
        }
        withContext(Dispatchers.IO) {
            val disk = loader.diskCache ?: return@withContext
            for (url in urls) {
                try {
                    disk.remove(url)
                } catch (e: Exception) {
                    Log.w(TAG, "a copy of the own picture was not removed: ${e::class.simpleName}")
                }
            }
        }
        held.forEach { memory?.remove(it) }
        version++
    }

    /** The server refused the route: hide the actions for this account, and say why once (they are gone from view). */
    private fun refused() {
        refusedFor = prefix
        probeJob?.cancel()
        probeRefused = false
        _ui.update { it.copy(available = false, refused = true, error = null, done = null) }
        Toast.makeText(appContext, "This server doesn't allow changing your picture.", Toast.LENGTH_LONG).show()
    }

    private fun errorText(e: TalkError, work: PictureWork): String = when (e) {
        is TalkError.Network -> "No connection. Try again."
        is TalkError.Server -> "The server reported an error. Try again in a moment."
        else -> if (work == PictureWork.Changing) "The server didn't accept that picture." else "The picture wasn't removed. Try again."
    }

    private companion object {
        const val TAG = "OwnPicture"

        /** Every size the app asks for a user's picture in (`userAvatarUrl`, `actorAvatarUrl`). A new one goes here too. */
        val AVATAR_SIZES = listOf(64, 128, 256)
    }
}
