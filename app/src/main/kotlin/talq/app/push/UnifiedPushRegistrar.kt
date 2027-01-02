package talq.app.push

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.ResolvedDistributor
import talq.app.AppContainer
import talq.app.appDisplayName
import talq.app.BuildConfig
import talq.app.SessionState
import talq.app.data.Account
import talq.app.ui.common.userMessage
import talq.app.ui.message.plainPreview
import talq.core.TalkError
import talq.core.WebPushRegistration
import talq.core.WebPushResult
import talq.core.model.ChatMessage
import talq.core.model.NotificationLevel
import talq.core.model.RoomType
import talq.core.model.TalkNotification
import talq.core.model.mentionsByName
import talq.core.repo.TalkSession
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Push through UnifiedPush: a distributor holds the connection, the server's notifications app
 * sends Web Push to the distributor's endpoint, and the connector library decrypts it for us.
 * The distributor is an app such as ntfy, or, in the google variant, Google Play services
 * through the embedded FCM distributor in this app (our own package name in the list). The
 * Google route is used directly when no other distributor is installed; Settings can switch ([useRoute]).
 * The app never moves an account to or from Google by itself: it asks ([googleOffer]) only when the
 * chosen push app stops working (missing, or it dropped the subscription), and keeps a "Keep" answer
 * per account. The route in use is remembered outside the connector while the account is signed in;
 * a sign-out deletes it with every other key of the account ([forgetOnPhone]).
 *
 * The chain, each step triggered by the one before:
 * 1. [onLoggedIn]: pick a distributor, fetch the server's VAPID key, `UnifiedPush.register`.
 * 2. The distributor answers with an endpoint -> [onNewEndpoint] registers endpoint and keys
 *    with the server. 200 = already active. 201 = the server sends an activation push.
 * 3. The activation push arrives -> [onMessage] -> `webpush/activate`. Now [PushStatus.Active].
 *
 * Steps 2 and 3 run again whenever the distributor hands out a new endpoint. The connector
 * callbacks arrive through [TalqPushService], possibly in a freshly started process, so each
 * of them waits for the stored session to be restored first.
 */
class UnifiedPushRegistrar(context: Context, private val container: AppContainer) : PushRegistrar {
    private val appContext = context.applicationContext
    private val appName = appDisplayName(appContext)

    private val _status = MutableStateFlow<PushStatus>(PushStatus.Unknown)
    override val status: StateFlow<PushStatus> = _status.asStateFlow()

    /** Fails a registration that never gets its answer (distributor or activation push). */
    private var watchdog: Job? = null

    /** Our own `UnifiedPush.unregister` must not be reported as "the push app dropped us". */
    @Volatile
    private var loggingOut = false

    /**
     * Bumped by every route switch. A registration with the server that started before a switch
     * and finishes after it may have overwritten the new endpoint with the old one: it then
     * registers again instead of reporting ([onNewEndpoint]).
     */
    @Volatile
    private var routeGeneration = 0

    /** The route that was in use when it last worked: names it after the connector forgot it. */
    @Volatile
    private var lastRoute: String? = null

    @Volatile
    private var missingChosen = false

    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _routes = MutableStateFlow(PushRoutes())
    override val routes: StateFlow<PushRoutes> = _routes.asStateFlow()

    private val _googleOffer = MutableStateFlow<GooglePushOffer?>(null)
    override val googleOffer: StateFlow<GooglePushOffer?> = _googleOffer.asStateFlow()

    init {
        TalqNotifications.ensureChannels(appContext)
    }

    // ------------------------------------------------------------------ PushRegistrar

    override suspend fun onLoggedIn() {
        loggingOut = false
        // TalQ has started, or changed the account: what was up before may be gone.
        val first = !askedEveryone && ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (first) askedEveryone = true
        container.scope.launch { putBackWaiting(everyAccount = first) }
        setUp()
    }

    // ------------------------------------------------------------------ after a restart

    /** The other accounts have been asked in this process (only once, and only when the user opened the app). */
    private var askedEveryone = false
    private val puttingBack = Mutex()

    /** What came back without a sound, as `slot:nid`; a push about one of them says that nobody has been told of it yet. */
    private val cameBack: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** What a push is about in this process: that one shows it, with its sound. */
    private val pushed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Android takes an app's notifications down when the app is updated or stopped and when the phone restarts, and the
     * number on the icon goes with them. The server still has what nobody has read: that is put up again, without a
     * sound. Not what the user took down here ([TakenDown]), what has been read, calls, and what is older than
     * [WAITING_MILLIS]. False: a server could not be asked.
     */
    override suspend fun putBackWaiting(everyAccount: Boolean): Boolean = puttingBack.withLock {
        container.restoreIfUnreachable()
        val session = awaitSession() ?: return@withLock container.sessionState.value is SessionState.SignedOut
        val slot = container.slot.value
        if (gone(session)) return@withLock true
        var done = false
        val list = waiting(session, slot)
        if (list != null) {
            done = true
            if (list.isNotEmpty()) withTimeoutOrNull(ROOMS_TIMEOUT_MS) { reloadRooms(session).join() }
            for (one in comingBack(list, session)) {
                if (gone(session)) break
                val push = pushOf(one.detail)
                if (!(push.isTalk && aboutHiddenRoom(push))) showNotification(push, slot, one)
            }
        }
        if (everyAccount) for (other in container.accounts.others(slot)) done = putBackOther(other) && done
        done
    }

    private suspend fun putBackOther(account: Account): Boolean {
        val session = container.others.session(account.slot)
            ?: return container.accounts.of(account.slot) == null || account.slot == container.slot.value
        val list = waiting(session, account.slot) ?: return false
        if (list.isNotEmpty()) withTimeoutOrNull(ROOMS_TIMEOUT_MS) { session.rooms.refresh() }
        for (one in comingBack(list, session)) {
            val push = pushOf(one.detail)
            if (push.isTalk && container.debugLog.hidesToken(account.key, push.objectId.substringBefore('/'))) continue
            showOther(account, push, one)
        }
        return true
    }

    /**
     * One that comes back. [newest]: of the messages of its conversation that do; that one carries what is left of the
     * unread number, the older ones count as one each (all of them together are the number on the icon).
     */
    private class Waiting(val detail: TalkNotification, val newest: Boolean)

    private fun comingBack(list: List<TalkNotification>, session: TalkSession): List<Waiting> {
        val unread = list.filterNot { isRead(it, session) }
        fun room(one: TalkNotification) = one.roomToken.ifEmpty { one.objectId.substringBefore('/') }
        val newest = unread.filter { it.objectType == "chat" && "reaction" !in it.subjectRichParameters }.groupBy(::room).mapValues { it.value.last().id }
        return unread.map { Waiting(it, newest[room(it)] == it.id) }
    }

    /** What the server of [session] still has and this phone does not show, the oldest first; null: it did not answer. */
    private suspend fun waiting(session: TalkSession, slot: String): List<TalkNotification>? {
        val taken = TakenDown.of(appContext, slot)
        val all = try {
            withTimeoutOrNull(FETCH_TIMEOUT_MS) { session.client.notifications() } ?: return null
        } catch (e: TalkError) {
            Log.w(TAG, "the waiting notifications could not be fetched: ${e::class.simpleName}")
            return null
        }
        // What the server has dropped needs no remembering; it lists only its newest ones.
        val oldest = all.minOfOrNull { it.id } ?: 0L
        TakenDown.forget(appContext, slot, taken.filter { id -> id >= oldest && all.none { it.id == id } })
        val since = System.currentTimeMillis() - WAITING_MILLIS
        return all.filter {
            it.app in TALK_APPS && it.objectType != "call" && parseTime(it.datetime) >= since && mayComeBack(it.id, slot)
        }.sortedBy { it.id }
    }

    private fun mayComeBack(nid: Long, slot: String): Boolean =
        nid !in TakenDown.of(appContext, slot) && "$slot:$nid" !in pushed && !TalqNotifications.isUp(appContext, nid, slot)

    /** The message it is about is behind the read marker (a reaction is about an old one, a reminder too). */
    private fun isRead(one: TalkNotification, session: TalkSession): Boolean {
        if (one.objectType != "chat" || "reaction" in one.subjectRichParameters) return false
        val message = one.messageId.takeIf { it > 0 } ?: one.objectId.split('/').getOrNull(1)?.toLongOrNull() ?: return false
        val room = session.rooms.room(one.roomToken.ifEmpty { one.objectId.substringBefore('/') }) ?: return false
        return room.lastReadMessage >= message
    }

    private fun pushOf(one: TalkNotification) = PushPayload.Notify(one.id, one.app, one.subject, one.objectType, one.objectId)

    /** A push is about to be told: if it came back silently a moment ago, it starts afresh, with its sound. */
    private fun pushComes(nid: Long, slot: String) {
        pushed.add("$slot:$nid")
        if (cameBack.remove("$slot:$nid")) TalqNotifications.cancel(appContext, listOf(nid), slot)
    }

    override fun retry() {
        // At once, so whatever offered the retry (Settings, the list's notice) shows it running.
        if (container.session != null && !loggingOut) {
            watchdog?.cancel()
            _status.value = PushStatus.Registering
        }
        container.scope.launch { setUp() }
    }

    override fun refreshRoutes() {
        container.scope.launch { updateRoutes() }
    }

    /** Package manager and the connector's database: off the main thread. */
    private suspend fun updateRoutes() {
        val routes = withContext(Dispatchers.IO) {
            val all = try {
                UnifiedPush.getDistributors(appContext).map { pkg ->
                    val builtIn = pkg == appContext.packageName
                    PushRoute(pkg, if (builtIn) GOOGLE_ROUTE else labelOf(pkg), builtIn)
                }.sortedByDescending { it.builtIn }
            } catch (e: Exception) {
                Log.w(TAG, "distributor list failed", e)
                emptyList()
            }
            PushRoutes(all, currentRoute())
        }
        _routes.value = routes
    }

    /** The distributor in use per the connector, or null. Not from the main thread. */
    private fun currentRoute(): String? = try {
        UnifiedPush.getAckDistributor(appContext) ?: UnifiedPush.getSavedDistributor(appContext)
    } catch (e: Exception) {
        null
    }

    override fun useRoute(packageName: String) {
        container.scope.launch {
            if (withContext(Dispatchers.IO) { currentRoute() } != packageName) {
                routeGeneration++
                try {
                    // Makes it the primary distributor and tells the previous one to drop us (the
                    // connector discards that one's answer); the registration below hands the
                    // server the new endpoint, which replaces the old one.
                    withContext(Dispatchers.IO) { UnifiedPush.saveDistributor(appContext, packageName) }
                } catch (e: Exception) {
                    Log.w(TAG, "switching distributor failed", e)
                    return@launch
                }
            }
            // A pick in Settings is the choice of that app, not an answer to the question about Google.
            remember(packageName)
            _googleOffer.value = null
            watchdog?.cancel()
            _status.value = PushStatus.Registering
            setUp()
            // The other accounts of the phone go the new way too.
            for (other in container.accounts.others(container.slot.value)) registerOther(other.slot)
        }
    }

    /** Gives an account that is not on the screen an address of its own at the push app in use ([onNewEndpoint] tells its server). */
    private suspend fun registerOther(slot: String) {
        try {
            val vapid = (container.others.session(slot)?.client?.webPushVapidKey() as? WebPushResult.Ok)?.value ?: return
            UnifiedPush.register(appContext, instanceOf(slot), null, vapid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // It is registered when it is on the screen the next time.
            Log.w(TAG, "push of another account: ${e::class.simpleName}")
        }
    }

    /** The account's route while it is signed in (the connector forgets its own at each sign-out; [forgetOnPhone] deletes this). */
    private fun remember(packageName: String) {
        lastRoute = packageName
        val editor = prefs.edit().putString(KEY_ROUTE, packageName)
            .putString(KEY_ROUTE_LABEL, if (packageName == appContext.packageName) GOOGLE_ROUTE else labelOf(packageName))
        container.session?.let {
            val account = NotificationGate.accountKey(it)
            editor.putString(KEY_ROUTE_OWNER, account).putString(KEY_ACCOUNT_ROUTE + account, packageName)
                .putString(KEY_ACCOUNT_ROUTE_LABEL + account,
                    if (packageName == appContext.packageName) GOOGLE_ROUTE else labelOf(packageName))
        }
        editor.apply()
    }

    private fun answerKey(): String? = container.session?.let { KEY_GOOGLE_ANSWER + NotificationGate.accountKey(it) }

    private fun rememberGoogleAnswer(yes: Boolean) {
        answerKey()?.let { prefs.edit().putBoolean(it, yes).apply() }
    }

    override fun answerGoogleOffer(useGoogle: Boolean) {
        if (_googleOffer.value == null) return
        if (useGoogle) useRoute(appContext.packageName) else {
            rememberGoogleAnswer(false)
            _googleOffer.value = null
        }
    }

    /** Back or a tap outside: no answer, so the question comes again at the next failure. */
    override fun dismissGoogleOffer() {
        _googleOffer.value = null
    }

    /** Only where the chosen push app stopped working (missing, or it dropped us); never while it works. */
    private fun offerGoogle(distributor: String, available: List<String>) {
        val key = answerKey() ?: return
        if (BuildConfig.GOOGLE_PUSH && appContext.packageName in available &&
            distributor != appContext.packageName && !prefs.contains(key)
        ) _googleOffer.value = GooglePushOffer(
            if (distributor in available) labelOf(distributor)
            else container.session?.let { prefs.getString(KEY_ACCOUNT_ROUTE_LABEL + NotificationGate.accountKey(it), null) }
                ?: prefs.getString(KEY_ROUTE_LABEL, null) ?: distributor,
        )
    }

    private fun labelOf(pkg: String): String = try {
        val pm = appContext.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    /** Push goes through Google Play services (the distributor built into this app). */
    private fun viaGoogle(): Boolean = (lastRoute ?: prefs.getString(KEY_ROUTE, null)) == appContext.packageName

    /** Who to name in a message: Google Play services, or the user's push app. */
    private fun pushApp(): String = if (viaGoogle()) GOOGLE_ROUTE else "Your push app"

    override suspend fun onLoggedOut() {
        loggingOut = true
        watchdog?.cancel()
        // TalkSession.logout() also removes the server subscription; doing it here as well
        // keeps this class correct on its own. Both are best effort.
        try {
            container.session?.client?.webPushUnregister()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "server unregister failed", e)
        }
        forgetOnPhone()
    }

    override fun onOtherLost(slot: String, account: String) {
        if (account.isNotEmpty()) prefs.edit().apply { ACCOUNT_PREFIXES.forEach { remove(it + account) } }.apply()
        try {
            UnifiedPush.unregister(appContext, instanceOf(slot))
        } catch (e: Exception) {
            Log.w(TAG, "distributor unregister failed", e)
        }
        TalqNotifications.cancelAll(appContext, slot)
    }

    override fun onNextAccount() {
        loggingOut = false
    }

    override fun onSessionLost() {
        loggingOut = true
        watchdog?.cancel()
        forgetOnPhone()
    }

    private fun forgetOnPhone() {
        _googleOffer.value = null
        // Every key of the account (server and login name are in them), of earlier accounts too, and the
        // route: whoever signs in next starts afresh. Also with no session (a 401 at start, the saved list).
        // With other accounts on the phone the route stays theirs: only what is this one's own goes.
        val slot = container.slot.value
        val alone = container.accounts.others(slot).isEmpty()
        val key = container.accounts.of(slot)?.key.orEmpty()
        lastRoute = null
        val routeKeys = prefs.edit()
        prefs.all.keys.filter { k ->
            if (alone) k == KEY_ROUTE || k == KEY_ROUTE_LABEL || k == KEY_ROUTE_OWNER || ACCOUNT_PREFIXES.any { k.startsWith(it) }
            else key.isNotEmpty() && ACCOUNT_PREFIXES.any { k == it + key }
        }.forEach { routeKeys.remove(it) }
        if (!alone && key.isNotEmpty() && prefs.getString(KEY_ROUTE_OWNER, null) == key) routeKeys.remove(KEY_ROUTE_OWNER)
        routeKeys.apply()
        try {
            UnifiedPush.unregister(appContext, instanceOf(slot))
        } catch (e: Exception) {
            Log.w(TAG, "distributor unregister failed", e)
        }
        if (BuildConfig.GOOGLE_PUSH && alone) {
            val embedded = appContext.getSharedPreferences(EMBEDDED_FCM_PREFS, Context.MODE_PRIVATE)
            val editor = embedded.edit()
            embedded.all.keys.filter { it.startsWith(EMBEDDED_FCM_VAPID_PREFIX) }.forEach { editor.remove(it) }
            editor.apply()
        }
        TalqNotifications.cancelAll(appContext, slot)
        _status.value = PushStatus.Unknown
    }

    // ------------------------------------------------------------------ step 1

    private suspend fun setUp() {
        val session = container.session ?: return
        // Its own registration: another account may come on the screen while its server is asked.
        val slot = container.slot.value
        val chosen = withContext(Dispatchers.IO) { chooseDistributor() }
        updateRoutes()
        if (!chosen) {
            watchdog?.cancel()
            _status.value = if (missingChosen)
                PushStatus.Error(if (viaGoogle()) "$GOOGLE_ROUTE is not available." else "Your chosen push app is not available.")
            else PushStatus.NoDistributor
            return
        }
        // A push app is there again: a question about its failure no longer applies.
        _googleOffer.value = null
        _status.value = PushStatus.Registering
        val vapid = try {
            when (val result = session.client.webPushVapidKey()) {
                is WebPushResult.Ok -> result.value
                WebPushResult.Disabled -> return fail(PushStatus.ServerDisabled)
                WebPushResult.Unsupported ->
                    return fail(PushStatus.Error("This server's notifications app is too old for push to $appName."))
                is WebPushResult.Rejected ->
                    return fail(PushStatus.Error("The server did not answer the push setup. Try again, or run diagnostics.").also {
                        Log.w(TAG, "push key refused: ${result.status}")
                    })
            }
        } catch (e: TalkError) {
            return fail(PushStatus.Error(e.userMessage(), network = e is TalkError.Network))
        }
        if (slot != container.slot.value) return
        try {
            // Passing the server's VAPID key makes the connector create the Web Push key pair
            // and decrypt incoming messages itself. The answer comes back as onNewEndpoint
            // or onRegistrationFailed.
            UnifiedPush.register(appContext, instanceOf(slot), null, vapid)
        } catch (e: Exception) {
            Log.w(TAG, "UnifiedPush.register failed", e)
            return fail(PushStatus.Error("${pushApp()} refused the registration."))
        }
        startWatchdog(
            if (viaGoogle()) "$GOOGLE_ROUTE did not answer. Check the connection, then try again."
            else "Your push app did not answer. Open it once, then try again.",
        )
    }

    /** True when a distributor is (now) selected. Never shows UI: this runs without an activity. */
    private fun chooseDistributor(): Boolean {
        try {
            missingChosen = false
            val available = UnifiedPush.getDistributors(appContext)
            val google = appContext.packageName
            val owner = prefs.getString(KEY_ROUTE_OWNER, null)
            val account = container.session?.let { NotificationGate.accountKey(it) }
            val remembered = account?.let { prefs.getString(KEY_ACCOUNT_ROUTE + it, null) }
                ?: prefs.getString(KEY_ROUTE, null).takeIf { owner == null || owner == account }
            val inUse = UnifiedPush.getAckDistributor(appContext) ?: UnifiedPush.getSavedDistributor(appContext)
            // The route in use stays, Google too (also one stored before the question existed): no move by itself.
            if (inUse != null && inUse in available && (remembered == null || inUse == remembered)) {
                remember(inUse)
                return true
            }
            // The route the account had before, if it is still there.
            if (remembered != null && remembered in available) {
                UnifiedPush.saveDistributor(appContext, remembered)
                remember(remembered)
                return true
            }
            // A chosen route that is missing is never replaced by itself: a push app not by Google (the question
            // is asked instead), Google not by a push app.
            if (BuildConfig.GOOGLE_PUSH && remembered != null && remembered !in available &&
                (remembered == google || google in available)) {
                missingChosen = true
                offerGoogle(remembered, available)
                return false
            }
            val resolved = UnifiedPush.resolveDefaultDistributor(appContext)
            if (resolved is ResolvedDistributor.Found && resolved.packageName != google && resolved.packageName in available) {
                UnifiedPush.saveDistributor(appContext, resolved.packageName)
                remember(resolved.packageName)
                return true
            }
            // First setup: another distributor if one is installed, else Google. Nothing is asked while it works.
            val first = available.firstOrNull { it != google }
                ?: available.firstOrNull { it == google && BuildConfig.GOOGLE_PUSH }
                ?: return false
            UnifiedPush.saveDistributor(appContext, first)
            remember(first)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "distributor lookup failed", e)
            return false
        }
    }

    // ------------------------------------------------------------------ connector callbacks

    /** Step 2. Also called when the distributor rotates the endpoint. */
    fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val slot = slotOf(instance)
        if (slot != container.slot.value) {
            container.scope.launch { otherEndpoint(slot, endpoint) }
            return
        }
        container.scope.launch {
            val session = awaitSession() ?: return@launch
            // The address belongs to one account: never told to the server of the one that came on the screen meanwhile.
            if (slot != container.slot.value) return@launch otherEndpoint(slot, endpoint)
            val keys = endpoint.pubKeySet
            if (keys == null) {
                fail(PushStatus.Error("${pushApp()} is too old: it does not support encrypted push."))
                return@launch
            }
            _status.value = PushStatus.Registering
            val generation = routeGeneration
            val result = try {
                session.client.webPushRegister(endpoint.url, keys.pubKey, keys.auth, APP_TYPES)
            } catch (e: TalkError) {
                if (generation != routeGeneration) return@launch
                fail(PushStatus.Error(e.userMessage(), network = e is TalkError.Network))
                return@launch
            }
            if (generation != routeGeneration) {
                // The route changed while this was on its way: the server may now hold this
                // (old) endpoint. Register again through the route in use.
                Log.i(TAG, "push route changed during registration; registering again")
                setUp()
                return@launch
            }
            when (result) {
                is WebPushResult.Ok -> when (result.value) {
                    WebPushRegistration.ALREADY_ACTIVE -> succeed()
                    WebPushRegistration.CREATED_NEEDS_ACTIVATION ->
                        startWatchdog(
                            if (viaGoogle()) "The server's test push did not arrive through $GOOGLE_ROUTE. Try again in a moment."
                            else "The server's test push did not arrive. Check that your push app is running and connected.",
                        )
                }
                WebPushResult.Disabled -> fail(PushStatus.ServerDisabled)
                WebPushResult.Unsupported ->
                    fail(PushStatus.Error("This server's notifications app is too old for push to $appName."))
                is WebPushResult.Rejected -> fail(PushStatus.Error(rejectionMessage(result)))
            }
        }
    }

    /** The same for an account that is not on the screen. Its server's test push comes to [onMessage]. */
    private suspend fun otherEndpoint(slot: String, endpoint: PushEndpoint) {
        val keys = endpoint.pubKeySet ?: return
        try {
            container.others.session(slot)?.client?.webPushRegister(endpoint.url, keys.pubKey, keys.auth, APP_TYPES)
        } catch (e: TalkError) {
            Log.w(TAG, "push of another account was not registered: ${e::class.simpleName}")
        }
    }

    fun onRegistrationFailed(reason: FailedReason, instance: String) {
        if (loggingOut || slotOf(instance) != container.slot.value) return
        fail(
            PushStatus.Error(
                network = reason == FailedReason.NETWORK,
                message = when (reason) {
                    FailedReason.NETWORK -> "${pushApp()} has no connection right now."
                    FailedReason.ACTION_REQUIRED ->
                        if (viaGoogle()) "$GOOGLE_ROUTE could not register $appName. Check that it is up to date and signed in."
                        else "Your push app needs attention. Open it and finish its setup."
                    else -> "${pushApp()} could not register $appName."
                },
            ),
        )
    }

    /** The distributor dropped us (uninstalled, account removed there, ...). */
    fun onUnregistered(instance: String) {
        // Another account's: it registers again when it is on the screen.
        if (loggingOut || slotOf(instance) != container.slot.value) return
        // The connector has already forgotten the route (it unregisters before calling us), so
        // what was lost is the route last in use.
        val lost = lastRoute ?: prefs.getString(KEY_ROUTE, null)
        container.scope.launch {
            try {
                container.session?.client?.webPushUnregister()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "server unregister failed", e)
            }
            if (container.session == null) return@launch
            val available = withContext(Dispatchers.IO) {
                try {
                    UnifiedPush.getDistributors(appContext)
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val google = appContext.packageName
            if (lost != null) offerGoogle(lost, available)
            updateRoutes()
            val who = if (lost == google) GOOGLE_ROUTE else "Your push app"
            fail(if (available.isNotEmpty()) PushStatus.Error("$who dropped $appName's subscription.") else PushStatus.NoDistributor)
        }
    }

    /** A decrypted push from the server. */
    fun onMessage(content: ByteArray, instance: String) {
        val slot = slotOf(instance)
        if (slot != container.slot.value) {
            onOtherMessage(slot, content)
            return
        }
        // Not after a sign-out: a push still on its way must not stamp the time again.
        if (!loggingOut) talq.app.diag.DiagStore.pushReceived(appContext)
        val payload = PushPayload.parse(content)
        if (payload == null) {
            Log.w(TAG, "unreadable push payload (${content.size} bytes)")
            return
        }
        // A push can start the process while it has no network of its own; a start-up that
        // failed for that reason gets another go now that something is happening.
        container.restoreIfUnreachable()
        if (payload is PushPayload.Notify) pushComes(payload.nid, slot)
        when (payload) {
            is PushPayload.Activation -> container.scope.launch { activate(payload.token, slot) }
            // The user's own debug-log room is shown nowhere: nothing about it rings or shows (its level is "never" and its
            // calls are off on the server already; a level changed elsewhere would still come).
            // A call rings like a phone call (CallRinger), in a group conversation too; a call
            // push the ringer cannot place stays an ordinary notification.
            is PushPayload.Notify -> if (payload.isTalk && aboutHiddenRoom(payload)) {
                Unit
            } else if (payload.isTalk && payload.objectType == "call") {
                if (loggingOut) return
                container.scope.launch {
                    if (!container.ringer.ring(payload.nid, payload.objectId.substringBefore('/'), payload.subject)) {
                        showAtOnce(payload)
                        showNotification(payload, slot)
                    }
                }
            } else {
                showAtOnce(payload)
                container.scope.launch { showNotification(payload, slot) }
            }
            // Deletes mean something was read elsewhere: the number on the icon follows. A
            // ringing call whose notification goes was answered or dismissed elsewhere.
            is PushPayload.Delete -> {
                TakenDown.add(appContext, slot, payload.nids)
                TalqNotifications.cancel(appContext, payload.nids)
                container.scope.launch { container.ringer.stop(payload.nids, slot) }
                recountAfterRead()
            }
            PushPayload.DeleteAll -> {
                TalqNotifications.cancelAll(appContext, slot)
                container.scope.launch { container.ringer.stopAll(slot) }
                recountAfterRead()
            }
        }
    }

    // ------------------------------------------------------------------ the accounts that are not on the screen

    /** The same as [onMessage] for the account in [slot], which is signed in but not on the screen. */
    private fun onOtherMessage(slot: String, content: ByteArray) {
        // Signed out here: its server has not heard of that yet.
        val account = container.accounts.of(slot) ?: return
        val payload = PushPayload.parse(content) ?: return
        if (payload is PushPayload.Notify) pushComes(payload.nid, slot)
        when (payload) {
            is PushPayload.Activation -> container.scope.launch { activateOther(payload.token, slot) }
            is PushPayload.Notify -> {
                val token = payload.objectId.substringBefore('/')
                if (payload.isTalk && container.debugLog.hidesToken(account.key, token)) return
                container.scope.launch {
                    if (payload.isTalk && payload.objectType == "call" && container.ringer.ring(payload.nid, token, payload.subject, slot)) return@launch
                    showOther(account, payload)
                }
            }
            is PushPayload.Delete -> {
                TakenDown.add(appContext, slot, payload.nids)
                TalqNotifications.cancel(appContext, payload.nids, slot)
                container.scope.launch { container.ringer.stop(payload.nids, slot) }
            }
            PushPayload.DeleteAll -> {
                TalqNotifications.cancelAll(appContext, slot)
                container.scope.launch { container.ringer.stopAll(slot) }
            }
        }
    }

    private suspend fun activateOther(token: String, slot: String) {
        try {
            container.others.session(slot)?.client?.webPushActivate(token)
        } catch (e: TalkError) {
            Log.w(TAG, "push of another account was not activated: ${e::class.simpleName}")
        }
    }

    /**
     * [showNotification] for an account that is not on the screen: at once what the push says, then what its server says. The
     * rules are the same (never means never, the user's own actions show nothing); only the number on the icon is not worked out.
     * [waiting]: as in [showNotification].
     */
    private suspend fun showOther(account: Account, push: PushPayload.Notify, waiting: Waiting? = null) {
        fun signedOut() = container.accounts.of(account.slot) == null
        fun drop() = TalqNotifications.cancel(appContext, listOf(push.nid), account.slot)
        val gate = container.gate
        val early = describe(push, null, null, account).let { it.copy(topicKnown = it.threadId > 0 || !it.aboutChat) }
        if (waiting == null &&
            (!early.aboutChat || gate.quick(early.token, early.threadId, null, account.key) == NotificationGate.Quick.Show)
        ) {
            TalqNotifications.show(appContext, early)
        }
        val session = container.others.session(account.slot)
        if (session == null) {
            // It may have come on the screen this moment: then it is told as that one's.
            if (account.slot == container.slot.value) showNotification(push, account.slot, waiting)
            return
        }
        val reload = if (waiting != null) null else container.scope.launch { withTimeoutOrNull(ROOMS_TIMEOUT_MS) { session.rooms.refresh() } }
        val detail = waiting?.detail ?: try {
            withTimeoutOrNull(FETCH_TIMEOUT_MS) { session.client.notification(push.nid) }
        } catch (_: TalkError.NotFound) {
            return drop()
        } catch (e: TalkError) {
            Log.w(TAG, "notification of another account could not be fetched: ${e::class.simpleName}")
            null
        }
        if (signedOut() || (detail != null && byTheUser(detail, session))) return drop()
        reload?.join()
        var content = describe(push, detail, session, account)
        var topicKnown = content.threadId > 0 || !session.supportsTopics
        var message: ChatMessage? = null
        if (!topicKnown && content.token.isNotEmpty() && content.messageId > 0) {
            message = messageOf(session, content.token, content.messageId)
            message?.topicId?.let {
                topicKnown = true
                if (it > 0) content = content.copy(threadId = it)
            }
        }
        content = content.copy(
            topicKnown = topicKnown || !content.aboutChat,
            kind = kindOf(push, detail, session, content.token, message, named = false, account = account.key),
        )
        if (content.aboutChat) {
            if (!topicKnown && gate.hasSilencedTopics(session, content.token, account.key)) return drop()
            val verdict = gate.check(session, content.token, content.threadId, account.key)
            if (verdict.blocked || signedOut()) return drop()
            if (content.topicTitle.isEmpty() && !content.sensitive) content = content.copy(topicTitle = verdict.topic?.title.orEmpty())
        }
        val unread = session.rooms.room(content.token)?.takeIf { it.notificationLevel != NotificationLevel.NEVER }?.unreadMessages ?: 0
        if (waiting != null && !comesBack(push.nid, account.slot)) return
        TalqNotifications.show(
            appContext, content, if (waiting?.newest == false) 0 else unread, container.messageActions.offered(session, content),
            alert = if (waiting != null) Alert.Never else Alert.Once,
        )
    }

    /** Asked again right before it is put up: a push may have come, or the user has read it, while its details were fetched. */
    private fun comesBack(nid: Long, slot: String): Boolean = mayComeBack(nid, slot).also { if (it) cameBack.add("$slot:$nid") }

    /**
     * [payload] is about the user's own debug-log room (its object id is the token, or `token/message`): the stored one,
     * or one the open session's list hides (by name, owner and archive).
     */
    private fun aboutHiddenRoom(payload: PushPayload.Notify): Boolean {
        val token = payload.objectId.substringBefore('/')
        return container.debugLog.hidesToken(container.gate.account(), token) || container.session?.rooms?.hides(token) == true
    }

    private fun recountAfterRead() {
        if (loggingOut) return
        container.scope.launch {
            val session = awaitSession() ?: return@launch
            if (gone(session)) return@launch
            withTimeoutOrNull(ROOMS_TIMEOUT_MS) { reloadRooms(session).join() }
            container.badge.request()
        }
    }

    /** Signed out (or signed in as someone else) since [session] was taken: nothing of it may be shown or counted. */
    private fun gone(session: TalkSession?): Boolean = loggingOut || (session != null && container.session !== session)

    private var roomsJob: Job? = null
    private var roomsFor: TalkSession? = null
    private var roomsAgain = false

    /**
     * Reload the conversation list for a push. A burst of pushes shares one request: while one
     * is running, further calls only ask for one more after it (what they are about may be
     * newer than its answer). The returned job ends when the list is as new as the call.
     * Main thread only.
     */
    private fun reloadRooms(session: TalkSession): Job {
        val running = roomsJob
        if (running != null && running.isActive && roomsFor === session) {
            roomsAgain = true
            return running
        }
        roomsFor = session
        roomsAgain = false
        return container.scope.launch {
            do {
                roomsAgain = false
                withTimeoutOrNull(ROOMS_TIMEOUT_MS) { session.rooms.refresh() }
            } while (roomsAgain && !gone(session))
        }.also { roomsJob = it }
    }

    // ------------------------------------------------------------------ step 3

    private suspend fun activate(token: String, slot: String) {
        val session = awaitSession() ?: return
        if (slot != container.slot.value) return activateOther(token, slot)
        val result = try {
            session.client.webPushActivate(token)
        } catch (e: TalkError) {
            fail(PushStatus.Error(e.userMessage(), network = e is TalkError.Network))
            return
        }
        when (result) {
            is WebPushResult.Ok -> succeed()
            WebPushResult.Disabled -> fail(PushStatus.ServerDisabled)
            WebPushResult.Unsupported ->
                fail(PushStatus.Error("This server's notifications app is too old for push to $appName."))
            is WebPushResult.Rejected -> fail(PushStatus.Error(rejectionMessage(result)))
        }
    }

    // ------------------------------------------------------------------ notifications

    /**
     * Put the notification up from what the push itself says, before this callback returns.
     * The details ([showNotification]) need up to three requests, and nothing keeps a process
     * that a push started alive for them: without this the notification could be late or lost.
     * The detailed one replaces this one silently (same id).
     *
     * The alert it goes to ([kindOf]) is known at once in a one-to-one chat. In any other the push does not say
     * whether it mentions the user, so it is put up among the other messages; where the user has set the two
     * alerts differently, or given the chat settings of its own through "Chat sound" that differ from Direct, its
     * sound waits for the details ([soundLater]).
     */
    private fun showAtOnce(push: PushPayload.Notify) {
        if (loggingOut) return
        val content = describe(push, null, container.session).let {
            it.copy(topicKnown = it.threadId > 0 || !it.aboutChat)
        }
        // A view of this conversation is on screen. Which topic the message is in is not known
        // yet, so whether it is the one being read is decided once the details are in.
        if (content.aboutChat && TalqNotifications.openChat?.token == content.token) return
        // Possibly a muted conversation or topic: nothing is shown until that is known.
        if (content.aboutChat &&
            container.gate.quick(content.token, content.threadId) == NotificationGate.Quick.Wait
        ) {
            return
        }
        try {
            // Alike for THIS chat: a group given settings of its own under Other through "Chat sound" waits too, so that
            // a mention of the user there plays the Direct sound and not the chat's own one.
            val later = !content.kindKnown && !TalqNotifications.messagesAlertAlike(appContext, content)
            TalqNotifications.show(appContext, content, alert = if (later) Alert.Later else Alert.Once)
            if (later) soundLater(content)
        } catch (e: Exception) {
            Log.w(TAG, "notification ${push.nid} could not be shown", e)
        }
    }

    /** Notifications put up without their sound, until it is known which alert they belong to. Main thread only. */
    private val soundPending = HashSet<Long>()

    /** Keeps the phone awake for the few seconds a sound waits: in its sleep no timer runs. */
    private val awake: PowerManager.WakeLock? by lazy {
        appContext.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "talq:alert")?.apply { setReferenceCounted(false) }
    }

    /**
     * The sound of [content], just put up without one: the details make it ([soundNow]), on the alert they say. When
     * they take too long it sounds as what it is for sure, another message, and not a second time after that. Where
     * those make no sound it goes on waiting: the details may still find a mention.
     */
    private fun soundLater(content: NotificationContent) {
        soundPending.add(content.nid)
        awake?.acquire(SOUND_WAIT_MS + 500L)
        container.scope.launch {
            delay(SOUND_WAIT_MS)
            // The chat's own settings where "Chat sound" made them: a group set to Silent goes on waiting for a mention.
            if (content.nid !in soundPending || TalqNotifications.alertState(appContext, content) != AlertState.On) return@launch
            if (!gone(null) && TalqNotifications.isUp(appContext, content.nid)) soundNow(content)
        }
    }

    /** It is known which alert [content] belongs to: the sound that waited for that, if one did. */
    private fun soundNow(content: NotificationContent) {
        if (soundPending.remove(content.nid)) TalqNotifications.show(appContext, content, alert = Alert.Now)
    }

    /**
     * [slot]: the account it is for; it was the one on the screen when it came. [waiting]: no push came, the server's own
     * list has it ([putBackWaiting]); the conversation list is fresh then, and it makes no sound.
     */
    private suspend fun showNotification(push: PushPayload.Notify, slot: String, waiting: Waiting? = null) {
        // Any real notification proves the subscription works.
        if (waiting == null && _status.value != PushStatus.Active && !loggingOut) succeed()

        val session = awaitSession()
        // Another account came on the screen meanwhile: told as that of an account behind it.
        if (slot != container.slot.value) return container.accounts.of(slot)?.let { showOther(it, push, waiting) } ?: Unit
        if (gone(session)) return notNow(push, slot, waiting)
        // Whether an unread message of the conversation names the user already; null = the list is not there yet.
        var namedBefore: Boolean? = null
        // The conversation's newest messages, loaded alongside (one run per room at a time): a tap
        // on this notification then opens on them instead of a spinner. Not for the one on screen.
        if (session != null && waiting == null) {
            val early = describe(push, null, session)
            namedBefore = session.rooms.room(early.token)?.unreadMentionDirect
            if (early.aboutChat && TalqNotifications.openChat?.token != early.token) session.prefetchChat(early.token)
        }
        // The conversation list, reloaded alongside: it says whether the conversation is muted
        // and is what the number on the app icon is counted from.
        val roomsReload = session?.takeIf { waiting == null }?.let { reloadRooms(it) }
        var detail: TalkNotification? = waiting?.detail
        if (session != null && waiting == null) {
            try {
                detail = withTimeoutOrNull(FETCH_TIMEOUT_MS) { session.client.notification(push.nid) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: TalkError.NotFound) {
                // Already read or dismissed elsewhere: nothing to show.
                withTimeoutOrNull(ROOMS_TIMEOUT_MS) { roomsReload?.join() }
                return notNow(push, slot, waiting)
            } catch (e: Exception) {
                Log.w(TAG, "notification ${push.nid} could not be fetched", e)
            }
        }
        if (gone(session)) return notNow(push, slot, waiting)
        // The user's own message or reaction (written on another device of the account) never makes a sound or a
        // card. Talk does not notify an author of their own post; this holds should a server or a bridge ever do.
        if (detail != null && session != null && byTheUser(detail, session)) {
            Log.i(TAG, "notification ${push.nid} not shown: it is about the user's own action")
            withTimeoutOrNull(ROOMS_TIMEOUT_MS) { roomsReload?.join() }
            return notNow(push, slot, waiting)
        }
        // Named or one-to-one is known now; whether it answers the user, only with the message. What was taken down
        // meanwhile (muted elsewhere, read, swiped off) does not come back for its sound.
        if (detail != null && push.nid in soundPending && TalqNotifications.isUp(appContext, push.nid)) {
            val early = describe(push, detail, session)
            if (early.kind == NotificationKind.Direct) soundNow(early.copy(topicKnown = early.threadId > 0 || !early.aboutChat))
        }
        withTimeoutOrNull(ROOMS_TIMEOUT_MS) { roomsReload?.join() }
        var content = describe(push, detail, session)
        // Which topic the message is in: named by the notification, or asked from the message.
        // "In no topic" and "could not be found out" are different answers.
        var topicKnown = content.threadId > 0 || (session != null && !session.supportsTopics)
        var message: ChatMessage? = null
        if (!topicKnown && session != null && content.token.isNotEmpty() && content.messageId > 0) {
            message = messageOf(session, content.token, content.messageId)
            if (message == null && content.aboutChat && !gone(session) &&
                container.gate.hasSilencedTopics(session, content.token)
            ) {
                // It decides whether this may be shown at all: one more go.
                message = messageOf(session, content.token, content.messageId)
            }
            val topicId = message?.topicId
            if (topicId != null) {
                topicKnown = true
                if (topicId > 0) {
                    content = content.copy(
                        threadId = topicId,
                        topicTitle = if (content.sensitive) "" else session.topics(content.token).topic(topicId)?.thread?.title.orEmpty(),
                    )
                }
            }
        }
        // The message itself says whether it answers the user. Where it was not looked at, the conversation's own
        // flag does when it has just come on (it stays on until the message is read).
        val named = namedBefore == false && session?.rooms?.room(content.token)?.unreadMentionDirect == true
        content = content.copy(
            topicKnown = topicKnown || !content.aboutChat,
            kind = kindOf(push, detail, session, content.token, message, named = message == null && named),
        )
        // The requests above take seconds; signing out meanwhile empties the stored levels.
        if (gone(session)) return notNow(push, slot, waiting)
        if (content.aboutChat) {
            // Never means never: a muted conversation or topic shows nothing, whatever this is
            // about (the server still sends reactions for a muted topic).
            if (!topicKnown && container.gate.hasSilencedTopics(session, content.token)) {
                // This conversation has a muted topic and the message may be in it. A muted
                // topic must never fire, so this one is not shown; the icon number still counts it
                // when it is not muted.
                Log.i(TAG, "notification ${push.nid} not shown: its topic could not be found out and the conversation has a muted topic")
                return notNow(push, slot, waiting)
            }
            val verdict = container.gate.check(session, content.token, content.threadId)
            if (verdict.blocked || gone(session)) return notNow(push, slot, waiting)
            val title = verdict.topic?.title.orEmpty()
            if (content.topicTitle.isEmpty() && !content.sensitive) content = content.copy(topicTitle = title)
        }
        soundNow(content)
        // Count first (briefly), so the number this notification carries includes its message.
        if (session != null) withTimeoutOrNull(RECOUNT_TIMEOUT_MS) { container.badge.refreshNow(session) }
        if (gone(session)) return notNow(push, slot, waiting)
        val roomUnread = container.badge.roomCount(content.token)
            ?: session?.rooms?.room(content.token)?.takeIf { it.notificationLevel != NotificationLevel.NEVER }?.unreadMessages
            ?: 0
        if (waiting != null && !comesBack(push.nid, slot)) return
        TalqNotifications.show(
            appContext, content, if (waiting?.newest == false) 0 else roomUnread, container.messageActions.offered(session, content),
            alert = if (waiting != null) Alert.Never else Alert.Once,
        )
        container.badge.request()
    }

    /**
     * The chat notification [detail] names the signed-in user as the one who wrote or reacted: its actor object
     * (`user`) is a user of this server (no `server`: a federated one may share the id) with the session's user id.
     * Guests, bots and bridged actors are other object types and never match, whatever their name.
     */
    private fun byTheUser(detail: TalkNotification, session: TalkSession): Boolean {
        if (!detail.isTalk || detail.objectType != "chat") return false
        val actor = detail.subjectRichParameters["user"] ?: return false
        return actor.type == "user" && actor.raw["server"] == null && session.isMe("users", actor.id)
    }

    /** The account of [push] left the screen while its details were fetched: told as one behind it. Else it is not shown ([dropped]). */
    private suspend fun notNow(push: PushPayload.Notify, slot: String, waiting: Waiting? = null) {
        val account = if (slot == container.slot.value) null else container.accounts.of(slot)
        if (account == null) return dropped(push, slot)
        soundPending.remove(push.nid)
        showOther(account, push, waiting)
    }

    /** Not shown after all: take the first, undetailed version down too, and count. */
    private fun dropped(push: PushPayload.Notify, slot: String) {
        soundPending.remove(push.nid)
        TalqNotifications.cancel(appContext, listOf(push.nid), slot)
        if (!loggingOut) container.badge.request()
    }

    /**
     * The message [messageId] itself, for the topic it is in ([ChatMessage.topicId], 0 = in none): null when that
     * could not be found out (no answer in time, a failed request, the message not in the answer).
     */
    private suspend fun messageOf(session: TalkSession, token: String, messageId: Long): ChatMessage? = try {
        withTimeoutOrNull(TOPIC_LOOKUP_TIMEOUT_MS) {
            session.client.history(token, lastKnownMessageId = messageId, limit = 1, includeLastKnown = true)
                .messages.firstOrNull { it.id == messageId }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "topic of message $messageId could not be looked up", e)
        null
    }

    /**
     * Which alert the notification belongs to; what is not known is another message.
     *
     * - [NotificationKind.Direct]: a message in a one-to-one chat, one that mentions the user by name, or an answer
     *   to a message of the user's. The last two are TalQ for desktop's `mentionsUser` and `isReplyToUser`
     *   (`src/core/ToastGatePolicy.h`), of the first only the name, and what Talk itself calls a direct mention
     *   (`ChatManager::sendMessage`; the list's `unreadMentionDirect`).
     * - [NotificationKind.Other]: everything else: @all, mentioned groups and teams, reactions (in a one-to-one chat
     *   too), and what is not about a chat message (invitations, reminders, other apps of the server).
     *
     * The push holds the object type `chat` and a translated line for all of these, and the notification no subject
     * in a fixed language either: it is told from the objects the line names and from the message. [message]: the
     * message, where it was looked up (for its topic); [named]: the conversation's own flag has just come on.
     */
    private fun kindOf(
        push: PushPayload.Notify,
        detail: TalkNotification?,
        session: TalkSession?,
        token: String,
        message: ChatMessage?,
        named: Boolean,
        account: String = container.gate.account(),
    ): NotificationKind {
        if (push.objectType == "call") return NotificationKind.Call
        if (!push.isTalk || push.objectType != "chat" || token.isEmpty()) return NotificationKind.Other
        val subject = detail?.subjectRichParameters.orEmpty()
        // A reaction is about a message of the user's own, and nobody is notified of a message of his own.
        val reaction = "reaction" in subject || (message != null && session?.isMe(message.actorType, message.actorId) == true)
        if (reaction) return NotificationKind.Other
        val me = session?.user?.userId.orEmpty()
        val callType = subject["call"]?.value("call-type").orEmpty()
        val direct = when {
            // Told by the notification, else by the list; from the push alone by the name on its first line.
            detail == null && message == null -> container.gate.isDirectMessage(token, push.subject, account)
            callType.isNotEmpty() -> callType == "one2one"
            else -> session?.rooms?.room(token)?.isOneToOne == true
        }
        val answer = message?.quoted?.let { session?.isMe(it.actorType, it.actorId) } == true
        return if (direct || answer || named || mentionsByName(detail?.messageRichParameters.orEmpty(), me) ||
            mentionsByName(message?.parameters.orEmpty(), me)
        ) {
            NotificationKind.Direct
        } else {
            NotificationKind.Other
        }
    }

    /**
     * Turn the push (and, when it could be fetched, the full notification) into what to draw.
     * Without [detail] only the server's subject line is known, e.g. "Ana mentioned you in Team".
     */
    private fun describe(push: PushPayload.Notify, detail: TalkNotification?, session: TalkSession?, other: Account? = null): NotificationContent {
        val account = other?.key ?: container.gate.account(session)
        val isTalk = push.isTalk
        // Talk object ids: "{token}/{messageId}" and "/{threadId}" inside a topic.
        val idParts = push.objectId.split('/')
        val conversational = isTalk && push.objectType in setOf("chat", "room", "call", "reminder", "recording")
        val token = when {
            !conversational -> ""
            detail != null && detail.roomToken.isNotEmpty() -> detail.roomToken
            else -> idParts.firstOrNull().orEmpty()
        }
        val link = detail?.link.orEmpty()
        val messageId = detail?.messageId?.takeIf { it > 0 }
            ?: idParts.getOrNull(1)?.toLongOrNull()
            ?: MESSAGE_IN_LINK.find(link)?.groupValues?.get(1)?.toLongOrNull()
            ?: 0L
        val threadId = detail?.threadId?.takeIf { it > 0 }
            ?: idParts.getOrNull(2)?.toLongOrNull()
            ?: THREAD_IN_LINK.find(link)?.groupValues?.get(1)?.toLongOrNull()
            ?: 0L

        val room = if (token.isNotEmpty()) session?.rooms?.room(token) else null
        val subjectObjects = detail?.subjectRichParameters.orEmpty()
        // The server names neither the conversation nor the topic of one marked sensitive (`Notifier::parseChatMessage`).
        val aboutChat = isTalk && push.objectType == "chat" && token.isNotEmpty()
        // Not known (a chat this phone has never listed): as if it were, so no topic name and no shortcut go out.
        val sensitive = container.gate.isSensitive(session, token, account) ?: aboutChat
        val title = subjectObjects["call"]?.name?.takeIf { it.isNotEmpty() }
            ?: room?.displayName?.takeIf { it.isNotEmpty() && !sensitive }
            ?: appDisplayName(appContext)
        val sender = (subjectObjects["user"] ?: subjectObjects["actor"])?.name.orEmpty()
        // A chat message comes as its raw text (markdown and escapes included): show it as the
        // bubble would, unstyled, from the version with placeholders, so a name with "_" or "*"
        // in it (a file, a person) is not read as markdown. Other notifications are plain already.
        val rich = detail?.messageRich.orEmpty()
        val reminder = isTalk && push.objectType == "reminder"
        val quoted = if ((aboutChat || reminder) && rich.isNotEmpty()) plainPreview(rich, detail?.messageRichParameters.orEmpty(), oneLine = false)
        else detail?.message.orEmpty()
        // A reaction's message is the user's OWN message: under the reactor's name it read as if they had written it.
        val reaction = subjectObjects["reaction"]?.name.orEmpty()
        val body = when {
            // The server's line says that it is a reminder, and whose message it is about: without it, it read as a new one.
            reminder && detail != null -> listOf(detail.subject, quoted).filter { it.isNotEmpty() }.joinToString("\n")
            "reaction" !in subjectObjects -> quoted
            reaction.isNotEmpty() && quoted.isNotEmpty() -> "Reacted $reaction to: $quoted"
            else -> "" // the server's line says it whole
        }
        val topicTitle =
            if (threadId > 0 && token.isNotEmpty() && !sensitive) session?.topics(token)?.topic(threadId)?.thread?.title.orEmpty() else ""

        val kind = kindOf(push, detail, session, token, message = null, named = false, account = account)
        val oneToOne = room?.type == RoomType.ONE_TO_ONE || (room == null && sender.isNotEmpty() && sender == title)

        return NotificationContent(
            nid = push.nid,
            kind = kind,
            token = token,
            threadId = threadId,
            messageId = messageId,
            title = title,
            topicTitle = topicTitle,
            // With no message text the subject line already names the sender: show it whole.
            sender = if (body.isNotEmpty() && !reminder) sender else "",
            text = body.ifEmpty { detail?.subject.orEmpty() }.ifEmpty { push.subject }.ifEmpty { "New notification" },
            whenMillis = parseTime(detail?.datetime),
            isGroup = !oneToOne,
            aboutChat = aboutChat,
            reminder = reminder,
            reaction = aboutChat && "reaction" in subjectObjects,
            kindKnown = detail != null || !aboutChat || kind == NotificationKind.Direct,
            sensitive = sensitive,
            slot = other?.slot ?: container.slot.value,
        )
    }

    private fun parseTime(iso: String?): Long {
        if (iso.isNullOrEmpty()) return System.currentTimeMillis()
        return try {
            OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The open session, waiting while stored credentials are still being restored (a push can
     * start the process). Null when nobody is signed in or the server cannot be reached.
     */
    private suspend fun awaitSession(): TalkSession? {
        val state = withTimeoutOrNull(SESSION_TIMEOUT_MS) {
            container.sessionState.first { it !is SessionState.Loading }
        }
        return (state as? SessionState.SignedIn)?.session
    }

    private fun succeed() {
        watchdog?.cancel()
        _status.value = PushStatus.Active
        refreshRoutes()
    }

    private fun fail(status: PushStatus) {
        watchdog?.cancel()
        _status.value = status
    }

    private fun startWatchdog(message: String) {
        watchdog?.cancel()
        watchdog = container.scope.launch {
            delay(ANSWER_TIMEOUT_MS)
            // No answer is most often no connection: tried again when the network is back.
            if (_status.value == PushStatus.Registering) _status.value = PushStatus.Error(message, network = true)
        }
    }

    private fun rejectionMessage(result: WebPushResult.Rejected): String = when (result.reason) {
        "INVALID_ENDPOINT" ->
            if (viaGoogle()) "The server does not accept the $GOOGLE_ROUTE address. Ask the administrator whether it may reach fcm.googleapis.com."
            else "The server does not accept your push app's address. It must be a public https address."
        "INVALID_ACTIVATION_TOKEN" -> "The server did not accept the test push. Try again."
        "NO_PUSH_SUBSCRIPTION" -> "The server lost the push subscription. Try again."
        else -> "The server refused the push subscription (${result.reason.ifEmpty { result.status.toString() }})."
    }

    companion object {
        private const val TAG = "TalqPush"

        /** One account, one registration: the first one's has the name it had when the app knew only one. */
        private const val INSTANCE = "default"

        fun instanceOf(slot: String): String = slot.ifEmpty { INSTANCE }

        fun slotOf(instance: String): String = if (instance == INSTANCE) "" else instance

        /** `talk` also matches the server's `spreed` and `admin_notification_talk` apps. */
        private const val APP_TYPES = "talk"
        private val TALK_APPS = setOf("spreed", "talk", "admin_notification_talk")

        /** Older ones do not come back after a restart. */
        private const val WAITING_MILLIS = 3L * 24 * 60 * 60 * 1000

        private const val SESSION_TIMEOUT_MS = 15_000L
        private const val FETCH_TIMEOUT_MS = 8_000L
        private const val TOPIC_LOOKUP_TIMEOUT_MS = 5_000L
        private const val ROOMS_TIMEOUT_MS = 6_000L
        private const val RECOUNT_TIMEOUT_MS = 2_000L

        /** How long a sound waits for the details that say which alert it is. */
        private const val SOUND_WAIT_MS = 3_000L
        private const val ANSWER_TIMEOUT_MS = 60_000L
        private const val PREFS = "push_route"
        private const val KEY_ROUTE = "route"
        private const val KEY_ROUTE_OWNER = "route_owner"
        private const val KEY_ACCOUNT_ROUTE = "account_route_"
        private const val KEY_ACCOUNT_ROUTE_LABEL = "account_route_label_"
        private const val KEY_ROUTE_LABEL = "route_label"
        private const val KEY_GOOGLE_ANSWER = "google_answer_"
        /** No longer written; still removed at sign-out. */
        private const val KEY_GOOGLE_DIRECT = "google_direct_"
        private val ACCOUNT_PREFIXES = listOf(KEY_ACCOUNT_ROUTE, KEY_ACCOUNT_ROUTE_LABEL, KEY_GOOGLE_ANSWER, KEY_GOOGLE_DIRECT)
        private const val EMBEDDED_FCM_PREFS = "UP-embedded_fcm"
        private const val EMBEDDED_FCM_VAPID_PREFIX = "UP-embedded_fcm:vapid:"

        /** How the built-in route is named in the app. */
        const val GOOGLE_ROUTE = "Google Play services"

        private val MESSAGE_IN_LINK = Regex("#message_(\\d+)")
        private val THREAD_IN_LINK = Regex("[?&]threadId=(\\d+)")
    }
}
