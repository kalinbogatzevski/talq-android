package talq.app.sound

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.annotation.RawRes
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import talq.app.R
import talq.core.sound.MessageChannelPlan
import talq.core.sound.MessageChannelVersions
import talq.core.sound.MessageSoundPick
import talq.core.sound.planMessageChannels
import talq.core.sound.versionedChannelId

/** What plays for a kind of notification. */
sealed interface Sound {
    /** The phone's own default notification sound or ringtone (what the app did before). */
    data object PhoneDefault : Sound

    data object Silent : Sound

    /** One of the app's own tones ([Tones]). */
    data class Bundled(val id: String) : Sound

    /** A sound picked from the phone's own list. */
    data class Picked(val uri: String, val title: String) : Sound
}

/**
 * How the phone vibrates for a kind of notification. [pattern]: pause, buzz, pause, buzz in milliseconds; null = the app
 * asks for none. Android still gives a short buzz of its own then when the phone is set to vibrate and the alert has a
 * sound, so "never" is not something an app can promise.
 */
enum class Vibration(val label: String, val pattern: LongArray?) {
    PhoneOnly("Only when the phone is set to vibrate", null),
    Short("Short", longArrayOf(0, 400)),
    Long("Long", longArrayOf(0, 700, 300, 700)),

    /** Incoming calls: over and over, as the ringtone, until the call is answered or stops. */
    Ring("On", longArrayOf(0, 800, 600, 800, 600)),
    ;

    companion object {
        val messages = listOf(PhoneOnly, Short, Long)
        val calls = listOf(Ring, PhoneOnly)
    }
}

/** What a sound from settings sync did here ([SoundStore.storeMessage], [SoundStore.storeRing]). */
enum class SyncedSound {
    /** Stored; when it differs, its channels were made anew with it. */
    Stored,

    /** Not now: a notification is up on its channel. Tried again at a later cycle, once the shade is clear. */
    Waiting,

    /**
     * Not taken, so that the person's own settings for its channels stay: a channel that overrides Do not
     * disturb or has its own lock-screen visibility, or a chat with its own settings under it. Lasts as long
     * as those settings do, so settings sync's status line says so.
     */
    KeptPhoneSettings,
}

/** One of the app's own tones, the same ones TalQ for desktop plays. */
data class Tone(val id: String, val label: String, @RawRes val res: Int)

/**
 * The bundled tones. The message tones are CC0 (Kenney's Interface Sounds), the bells CC0 and the
 * phone rings synthesised for TalQ (see THIRD-PARTY-NOTICES.md).
 */
object Tones {
    val messages = listOf(
        Tone("chime", "Chime", R.raw.tone_chime),
        Tone("pop", "Pop", R.raw.tone_pop),
        Tone("ding", "Ding", R.raw.tone_ding),
        Tone("notify", "Notify", R.raw.tone_notify),
        Tone("soft", "Soft", R.raw.tone_soft),
        Tone("bong", "Bong", R.raw.tone_bong),
    )
    val rings = listOf(
        Tone("classic", "Classic bell", R.raw.ring_classic),
        Tone("bright", "Bright bell", R.raw.ring_bright),
        Tone("softbell", "Soft bell", R.raw.ring_soft),
        Tone("landline", "Landline", R.raw.ring_landline),
        Tone("double", "Double ring", R.raw.ring_uk),
        Tone("oldphone", "Old phone", R.raw.ring_oldphone),
        Tone("trill", "Trill", R.raw.ring_trill),
    )
}

/**
 * The message sounds and the ringtone, on this phone (not per account). Two message sounds: the Direct
 * sound ([message], "Direct messages and mentions", on the Direct channel; the one sound earlier versions
 * had) and the Group sound ([group], "Group and other messages", on the Other channel), which follows the
 * Direct one until a sound of its own is picked for it. With "Keep my settings in sync" on, the Direct sound
 * and the ringtone follow the account's settings file (a sound picked from the phone's own list is not copied
 * to the other devices, and a sound chosen on another device replaces it here, unless that would undo
 * the person's own settings for its channels, see [storeMessage]); the Group sound stays on this phone. Android fixes a
 * notification channel's sound when the channel is made, so a change gives the channel a new id
 * (the old one is deleted): version 0 keeps the ids every earlier version used, so nothing
 * changes for anyone who never picks a sound. The cost of a pick made here: Android's own settings
 * for that channel (importance, vibration) start again from the app's defaults. A sound that comes
 * from settings sync keeps them instead ([storeMessage]), and so does another vibration ([setMessageVibration]),
 * which is fixed with the channel too and stays on this phone.
 */
class SoundStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("sounds", Context.MODE_PRIVATE)
    private val _message = MutableStateFlow(read(KEY_MESSAGE))
    private val _ring = MutableStateFlow(read(KEY_RING))
    private val _group = MutableStateFlow(readGroup())
    private val _messageVibration = MutableStateFlow(readMessageVibration())
    private val _ringVibration = MutableStateFlow(
        if (prefs.getString(KEY_RING_VIBRATION, null) == Vibration.PhoneOnly.name) Vibration.PhoneOnly else Vibration.Ring,
    )

    /**
     * "Chat sound" ([makeChatChannel]) and the resume sweep ([dropUnchangedChatChannels]) take turns on this lock. The
     * sweep runs in the background, so it may come after a tap on "Chat sound" in the same resume: [chatOpenedThisResume]
     * is the shortcut id of the chat whose page was asked for since the newest resume began ([resumed] empties it), and
     * that resume's sweep leaves its channel alone. Android's page for it may be opening, and without the chat's channel
     * that page shows, and changes, the whole alert. The next resume's sweep judges it. The naming pass
     * ([nameChatChannels]) and every deletion of a chat channel take it too, so none is made again after it went.
     */
    private val chatChannels = Any()
    @Volatile private var chatOpenedThisResume: String? = null

    val message: StateFlow<Sound> = _message.asStateFlow()
    val ring: StateFlow<Sound> = _ring.asStateFlow()

    /** The Group sound; null = "Same as direct messages" (never picked, picked, or a kind this build does not know). */
    val group: StateFlow<Sound?> = _group.asStateFlow()

    /** How both message alerts vibrate (one of [Vibration.messages]), and how a call does ([Vibration.calls]). */
    val messageVibration: StateFlow<Vibration> = _messageVibration.asStateFlow()
    val ringVibration: StateFlow<Vibration> = _ringVibration.asStateFlow()

    /** The Group sound follows the Direct one. */
    val groupFollows: Boolean get() = _group.value == null

    /** What the Other channel plays: the Group sound, or the Direct one while it follows. */
    val otherSound: Sound get() = _group.value ?: _message.value

    /**
     * The channel ids for direct messages and mentions, for other messages, and for ringing as they stand now.
     * The first two are the channels earlier versions had for mentions and for all messages (see [directBase]).
     * The Other channel has a version of its own once a Group sound was picked ([planMessageChannels]); until then
     * it shares the Direct one's, so its id is what every earlier release made.
     */
    val directChannel: String get() = versioned(directBase, versions().m)
    val otherChannel: String get() = versioned(BASE_OTHER, versions().other)
    val ringChannel: String get() = versioned(BASE_RING, prefs.getInt(KEY_RING_VERSION, 0))

    /**
     * The channel for reactions: the Other alert without a number on the app's icon, which Android decides per channel.
     * It shares the Other channel's version and is made anew with it, so its id is never used twice either.
     */
    val reactionChannel: String get() = versioned(BASE_REACTIONS, versions().other)

    /**
     * Makes [reactionChannel] when it is not there, as the Other channel is at that moment (its sound, importance and
     * vibration), so reactions go on as they were. From then on it has settings of its own on Android's page.
     * Call it after the Other channel was made.
     */
    fun ensureReactionChannel() {
        val manager = NotificationManagerCompat.from(app)
        val id = reactionChannel
        if (manager.getNotificationChannelCompat(id) != null) return
        val other = manager.getNotificationChannelCompat(otherChannel) ?: return
        manager.createNotificationChannel(
            copyOf(other, id)
                .setName("Reactions")
                .setDescription("Somebody reacted to your message. Not counted on the app's icon.")
                .setShowBadge(false)
                // The pattern first: setting one switches vibration on, and the person may have turned it off.
                .setVibrationPattern(other.vibrationPattern)
                .setVibrationEnabled(other.shouldVibrate())
                .setSound(other.sound, other.audioAttributes)
                .build(),
        )
    }

    /**
     * Whether reactions may leave the Other alert for [reactionChannel]. Not while the person has chosen what the lock
     * screen shows of Other and not for the reactions' own: a reaction quotes the user's message, and no app can copy that
     * choice to a channel it makes. A choice made for the reactions' own always counts. False when it cannot be known.
     */
    fun reactionsOnTheirOwn(): Boolean {
        val manager = NotificationManagerCompat.from(app)
        val other = manager.getNotificationChannelCompat(otherChannel) ?: return false
        val own = manager.getNotificationChannelCompat(reactionChannel) ?: return false
        val none = NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE
        return own.lockscreenVisibility != none || other.lockscreenVisibility == none
    }

    /** A Direct sound was picked: the Direct channel carries it. Before that it has the phone's default. */
    val messagePicked: Boolean get() = prefs.getInt(KEY_MESSAGE_VERSION, 0) > 0

    /** The Other channel carries a sound of the app's ([otherSound]); at version 0 it has the phone's default. */
    val otherPicked: Boolean get() = versions().other > 0

    private fun versions() = MessageChannelVersions(
        prefs.getInt(KEY_MESSAGE_VERSION, 0),
        if (prefs.contains(KEY_OTHER_VERSION)) prefs.getInt(KEY_OTHER_VERSION, 0) else null,
    )

    /** Stores what a pick decided; the sound itself is written first (settings sync reads it on the flow's change). */
    private fun storeVersions(v: MessageChannelVersions) {
        val edit = prefs.edit().putInt(KEY_MESSAGE_VERSION, v.m)
        v.o?.let { edit.putInt(KEY_OTHER_VERSION, it) }
        edit.apply()
    }

    /** The ids [plan] makes anew, as they stand before it is stored; [newChannels] has the new ones in the same order. */
    private fun oldChannels(plan: MessageChannelPlan): List<String> = listOfNotNull(
        directChannel.takeIf { plan.remakeDirect },
        otherChannel.takeIf { plan.remakeOther },
        reactionChannel.takeIf { plan.remakeOther },
    )

    private fun newChannels(plan: MessageChannelPlan): List<String> = listOfNotNull(
        versioned(directBase, plan.versions.m).takeIf { plan.remakeDirect },
        versioned(BASE_OTHER, plan.versions.other).takeIf { plan.remakeOther },
        versioned(BASE_REACTIONS, plan.versions.other).takeIf { plan.remakeOther },
    )

    /**
     * Whether a message sound / ringtone is STORED (picked here, or taken from settings sync). Until then
     * the phone's default plays, and settings sync sends nothing for it: a default is nobody's choice.
     */
    val messageStored: Boolean get() = prefs.contains("${KEY_MESSAGE}_kind")
    val ringStored: Boolean get() = prefs.contains("${KEY_RING}_kind")

    /**
     * The direct channel is the old "Mentions" one, with the settings the user gave it, except on a phone where
     * it had been turned down below "Messages": one-to-one messages came on "Messages" until 0.10.0 and must not
     * go quiet with it. There the direct channel is a new one, and the old one is left alone. Decided once.
     */
    private val directBase: String by lazy {
        prefs.getString(KEY_DIRECT_BASE, null) ?: run {
            val manager = NotificationManagerCompat.from(app)
            val versions = versions()
            val messages = manager.getNotificationChannelCompat(versioned(BASE_OTHER, versions.other))
            val mentions = manager.getNotificationChannelCompat(versioned(BASE_MENTIONS, versions.m))
            val turnedDown = messages != null && mentions != null &&
                (mentions.importance < messages.importance || (mentions.sound == null && messages.sound != null))
            (if (turnedDown) BASE_DIRECT else BASE_MENTIONS).also { prefs.edit().putString(KEY_DIRECT_BASE, it).apply() }
        }
    }

    /**
     * Picks the Direct sound. Its channel is made anew with it, and so is the Other one while the Group sound
     * follows ([planMessageChannels]); Android's settings for what is made anew start again from the app's defaults.
     */
    fun setMessage(sound: Sound) {
        if (sound == _message.value) return
        val plan = planMessageChannels(versions(), MessageSoundPick.Direct, groupFollows)
        val old = oldChannels(plan)
        write(KEY_MESSAGE, sound)
        storeVersions(plan.versions)
        _message.value = sound
        delete(old)
    }

    /**
     * Picks the Group sound; null = "Same as direct messages". Only the Other channel is made anew, and not even
     * that when the Group sound follows already: the choice is still stored, so that a later version can tell
     * "picked" from "never picked". Not synced: nothing here nudges settings sync.
     */
    fun setGroup(sound: Sound?) {
        if (sound != null && sound == _group.value) return
        val pick = if (sound == null) MessageSoundPick.GroupSame else MessageSoundPick.GroupOwn
        val plan = planMessageChannels(versions(), pick, groupFollows)
        val old = oldChannels(plan)
        writeGroup(sound)
        storeVersions(plan.versions)
        _group.value = sound
        delete(old)
    }

    /** Picks the ringtone: the ringing channel is made anew with it. */
    fun setRing(sound: Sound) {
        if (sound == _ring.value) return
        val old = listOf(ringChannel)
        write(KEY_RING, sound)
        prefs.edit().putInt(KEY_RING_VERSION, prefs.getInt(KEY_RING_VERSION, 0) + 1).apply()
        _ring.value = sound
        delete(old)
    }

    /**
     * Picks the vibration of both message alerts: their channels are made anew with it and with everything else the
     * person set for them, but for what Android lets no app carry over ([losesOnVibration]).
     */
    fun setMessageVibration(vibration: Vibration) {
        if (!remakes(vibration, ring = false)) return
        val plan = planMessageChannels(versions(), MessageSoundPick.Vibration, groupFollows)
        val old = oldChannels(plan)
        copyChannels(old, newChannels(plan), vibration)
        prefs.edit().putString(KEY_MESSAGE_VIBRATION, vibration.name).apply()
        storeVersions(plan.versions)
        _messageVibration.value = vibration
        delete(old)
    }

    /** [setMessageVibration] for incoming calls. */
    fun setRingVibration(vibration: Vibration) {
        if (!remakes(vibration, ring = true)) return
        val version = prefs.getInt(KEY_RING_VERSION, 0) + 1
        val old = listOf(ringChannel)
        copyChannels(old, listOf(versioned(BASE_RING, version)), vibration)
        prefs.edit().putString(KEY_RING_VIBRATION, vibration.name).putInt(KEY_RING_VERSION, version).apply()
        _ringVibration.value = vibration
        delete(old)
    }

    /** Whether "Use" on [vibration] makes these alerts anew: another one, or the same after it was switched off in Android. */
    fun remakes(vibration: Vibration, ring: Boolean): Boolean =
        vibration != (if (ring) _ringVibration.value else _messageVibration.value) || turnedOffInAndroid(ring)

    /** The app asks for a vibration, and the person switched it off on Android's own page for (one of) these alerts. */
    fun turnedOffInAndroid(ring: Boolean): Boolean {
        if ((if (ring) _ringVibration.value else _messageVibration.value).pattern == null) return false
        val manager = NotificationManagerCompat.from(app)
        return (if (ring) listOf(ringChannel) else listOf(directChannel, otherChannel))
            .any { manager.getNotificationChannelCompat(it)?.shouldVibrate() == false }
    }

    /** What another vibration cannot carry over for these alerts, as one line; null = nothing is lost. */
    fun losesOnVibration(ring: Boolean): String? {
        val ids = if (ring) listOf(ringChannel) else listOf(directChannel, otherChannel, reactionChannel)
        val manager = NotificationManagerCompat.from(app)
        val phoneOnly = ids.mapNotNull { manager.getNotificationChannelCompat(it) }.any {
            it.canBypassDnd() || it.lockscreenVisibility != NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE
        }
        val lines = listOfNotNull(
            "What the lock screen shows, and Do not disturb, start again from the phone's defaults for this.".takeIf { phoneOnly },
            "Chats lose their own settings.".takeIf { !ring && anyConversationUnder(manager, ids) },
        )
        return lines.joinToString(" ").ifEmpty { null }
    }

    /** Makes channels [new] (pairwise for [old]) as the old ones are, with [vibration]. One never made is made when first needed. */
    private fun copyChannels(old: List<String>, new: List<String>, vibration: Vibration) {
        val manager = NotificationManagerCompat.from(app)
        for ((from, id) in old.zip(new)) {
            val channel = manager.getNotificationChannelCompat(from) ?: continue
            manager.createNotificationChannel(
                copyOf(channel, id)
                    .setVibrationPattern(vibration.pattern)
                    .setVibrationEnabled(vibration.pattern != null)
                    .setSound(channel.sound, channel.audioAttributes)
                    .build(),
            )
        }
    }

    /** A new channel [id] with [channel]'s name, importance, badge and lights. */
    private fun copyOf(channel: NotificationChannelCompat, id: String) =
        NotificationChannelCompat.Builder(id, channel.importance)
            // Android refuses a channel without a name; the app's own code renames it when it next makes it.
            .setName(channel.name?.takeIf { it.isNotEmpty() } ?: id)
            .setDescription(channel.description)
            .setShowBadge(channel.canShowBadge())
            .setLightsEnabled(channel.shouldShowLights())
            .setLightColor(channel.lightColor)

    /**
     * Settings sync's setter. A sound equal to the one in effect is still STORED (left unset, the sync
     * would find the same "change" at every cycle), without making the channels anew.
     *
     * A different sound comes from another device, not from a pick made here, so it must not undo what
     * the person set for these channels in Android's settings, nor take their notifications out of the
     * shade (deleting a channel cancels what is posted on it). The new channels are made at once with
     * the old ones' settings ([remakeChannels]). Nothing changes while that cannot be done: settings sync
     * then holds the sound and tries again at a later cycle ([SyncedSound.Waiting] until the shade is
     * clear, [SyncedSound.KeptPhoneSettings] for as long as the person's own channel settings last).
     */
    fun storeMessage(sound: Sound): SyncedSound {
        if (sound == _message.value) {
            write(KEY_MESSAGE, sound)
            return SyncedSound.Stored
        }
        // The same channels a pick here makes anew: Other too only while the Group sound follows, and the
        // holds are judged on those alone.
        val plan = planMessageChannels(versions(), MessageSoundPick.Direct, groupFollows)
        val old = oldChannels(plan)
        val made = remakeChannels(old, newChannels(plan), uriOf(sound, ring = false), uriOf(_message.value, ring = false), ring = false)
        if (made != SyncedSound.Stored) return made
        write(KEY_MESSAGE, sound)
        storeVersions(plan.versions)
        _message.value = sound
        delete(old)
        return SyncedSound.Stored
    }

    /** [storeMessage] for the ringtone. */
    fun storeRing(sound: Sound): SyncedSound {
        if (sound == _ring.value) {
            write(KEY_RING, sound)
            return SyncedSound.Stored
        }
        val version = prefs.getInt(KEY_RING_VERSION, 0) + 1
        val old = listOf(ringChannel)
        val new = listOf(versioned(BASE_RING, version))
        val made = remakeChannels(old, new, uriOf(sound, ring = true), uriOf(_ring.value, ring = true), ring = true)
        if (made != SyncedSound.Stored) return made
        write(KEY_RING, sound)
        prefs.edit().putInt(KEY_RING_VERSION, version).apply()
        _ring.value = sound
        delete(old)
        return SyncedSound.Stored
    }

    /**
     * Makes channels [new] (pairwise for [old]) play [sound], with the Android settings the person gave
     * the old ones. Made here and now, before the app's own code can make them with its defaults, which
     * Android would then keep. Carried: the importance (a channel turned off or made silent stays so),
     * vibration, lights, the badge, and a sound the person turned off ([before] is the sound the app gave
     * the old channels: null on a channel that had one means the person turned it off). An old channel
     * never made has nothing to carry; it is made with the defaults when it is first needed.
     *
     * Nothing is made while an old channel lets notifications through Do not disturb or has a lock-screen
     * visibility of its own (Android lets only the person set those two, never an app making a channel, so
     * a new channel would lose them), or while a chat has a channel of its own under an old one
     * ([anyConversationUnder]): [SyncedSound.KeptPhoneSettings]. Nor while a notification is up on an old
     * channel: [SyncedSound.Waiting].
     */
    private fun remakeChannels(old: List<String>, new: List<String>, sound: Uri?, before: Uri?, ring: Boolean): SyncedSound {
        val manager = NotificationManagerCompat.from(app)
        val channels = old.map { manager.getNotificationChannelCompat(it) }
        // The person's own settings are judged before the shade: a hold that lasts (the sync's status line
        // names it) must not pass for a short wait just because a notification is up as well.
        val kept = when {
            channels.any { it != null && it.canBypassDnd() } -> "its channel is set to override Do not disturb"
            channels.any { it != null && it.lockscreenVisibility != NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE } ->
                "its channel has its own lock-screen visibility"
            anyConversationUnder(manager, old) -> "a chat has settings of its own under its channel"
            else -> null
        }
        if (kept != null) {
            Log.i(SYNC_TAG, "SettingsSync: sound held: $kept")
            return SyncedSound.KeptPhoneSettings
        }
        if (anyPostedOn(old)) {
            Log.i(SYNC_TAG, "SettingsSync: sound held: a notification is up on its channel")
            return SyncedSound.Waiting
        }
        for ((channel, id) in channels.zip(new)) {
            if (channel == null) continue
            val builder = copyOf(channel, id)
                // The pattern first: setting one switches vibration on, and the person may have turned it off.
                .setVibrationPattern(channel.vibrationPattern)
                .setVibrationEnabled(channel.shouldVibrate())
                .setSound(if (channel.sound == null && before != null) null else sound, attributes(ring))
            manager.createNotificationChannel(builder.build())
        }
        return SyncedSound.Stored
    }

    /**
     * Whether a chat has a channel of its own under one of [parents]. A message notification carries the
     * chat's shortcut and a MessagingStyle, so on Android 11 and later a chat the person sets to Priority or
     * Silent (or gives a sound of its own) gets a conversation channel, made by Android as a child of the
     * channel its notifications came on and found again through that parent's id. Channels made anew under
     * new ids would leave those choices behind. True when that cannot be known.
     */
    private fun anyConversationUnder(manager: NotificationManagerCompat, parents: List<String>): Boolean = try {
        manager.notificationChannelsCompat.any { channel ->
            val parent = channel.parentChannelId
            parent != null && parent in parents && channel.conversationId != null
        }
    } catch (_: RuntimeException) {
        true
    }

    /** The message channels a new Group sound ([group]) or Direct sound would make anew, as they stand now. */
    fun channelsRemadeBy(group: Boolean): List<String> = when {
        group -> listOf(otherChannel, reactionChannel)
        groupFollows -> listOf(directChannel, otherChannel, reactionChannel)
        else -> listOf(directChannel)
    }

    /**
     * Whether a chat has settings of its own under one of [parents] (true when that cannot be known): a new sound
     * picked here makes those alerts anew, and the chats' own settings stay behind on the old ids, so the picker
     * says so first.
     */
    fun chatsWithOwnSettings(parents: List<String>): Boolean = anyConversationUnder(NotificationManagerCompat.from(app), parents)

    /**
     * A channel of its own for the chat with shortcut [shortcutId], under [parent] (Android 11 and later), so that
     * Android's page for the chat shows the chat and not the whole alert. Made as a copy of [parent], named [name], so
     * it changes nothing until the person changes it there. Returns the id made here; null when the chat has a channel
     * already (Android's own, or an earlier one of this app's that the person changed) or [parent] is not there.
     * A NEW id every time: Android brings a deleted id back with the settings it had. [CHAT_MARK] in the id is what
     * marks a channel this app made ([dropUnchangedChatChannels]), so nothing has to be remembered elsewhere.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun makeChatChannel(parent: String, shortcutId: String, name: String): String? {
        synchronized(chatChannels) {
            // Before anything can return: a copy the chat has already is the one Android's page is about to show too.
            chatOpenedThisResume = shortcutId
            val manager = app.getSystemService(NotificationManager::class.java) ?: return null
            val channels = manager.notificationChannels
            if (channels.any { it.parentChannelId == parent && it.conversationId == shortcutId }) return null
            val from = channels.firstOrNull { it.id == parent } ?: return null
            val id = parent + CHAT_MARK + System.currentTimeMillis()
            val copy = NotificationChannel(id, name.ifBlank { from.name.toString() }, from.importance).apply {
                description = from.description
                setSound(from.sound, from.audioAttributes)
                enableLights(from.shouldShowLights())
                lightColor = from.lightColor
                // The pattern first: setting one switches vibration on, and the parent may have it off.
                vibrationPattern = from.vibrationPattern
                enableVibration(from.shouldVibrate())
                setShowBadge(from.canShowBadge())
                setConversationId(parent, shortcutId)
            }
            manager.createNotificationChannel(copy)
            return id
        }
    }

    /**
     * Whether [channelId] is a chat's channel this app made ([makeChatChannel]). Only those are read as the chat's own
     * alert when a notification is judged (TalqNotifications.carryingChannel): a channel Android made itself before
     * "Chat sound" existed must keep working as it did, so the app goes on reading the alert above it.
     */
    fun isChatCopy(channelId: String): Boolean = CHAT_MARK in channelId

    /**
     * Whether the chat with shortcut [shortcutId] has a channel of its own under [parent] (Android's own or this app's).
     * False when that cannot be read: Android's page is then not opened, because without such a channel it would show,
     * and change, the whole alert.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun hasChatChannel(parent: String, shortcutId: String): Boolean = try {
        app.getSystemService(NotificationManager::class.java)?.notificationChannels.orEmpty()
            .any { it.parentChannelId == parent && it.conversationId == shortcutId }
    } catch (_: RuntimeException) {
        false
    }

    /** Deletes the chat channel [id] that [makeChatChannel] made a moment ago, when Android's page could not be opened. */
    fun dropChatChannel(id: String) {
        // Under the lock: the naming pass ([nameChatChannels]) must not make it again after it went.
        synchronized(chatChannels) { NotificationManagerCompat.from(app).deleteNotificationChannel(id) }
    }

    /**
     * Gives the chats' own channels this app made ([makeChatChannel]) the name they should show in Android's settings:
     * the chat's name as it is now from [names] (by shortcut id: every conversation of the list that is not marked
     * sensitive), so a renamed chat is followed, and [PRIVATE_NAME] for any other: a chat marked sensitive, whose name
     * must not stay in Android's settings, and one no longer in the list (left, gone, another account's), as ChatShortcuts
     * blanks such a shortcut on the home screen. A copy nobody changed goes at the next resume anyway
     * ([dropUnchangedChatChannels]); a changed one is never swept, so without this it kept the room's name for good. It
     * keeps its settings under the neutral name, and has the chat's name again once the chat is listed unmarked. A chat
     * listed with a blank name keeps what its channel has. Only the name changes: Android keeps every other setting of a
     * channel made again under its id, and the importance passed is the channel's own, so it is not lowered. Channels
     * Android made itself are left alone. Off the main thread.
     */
    fun nameChatChannels(names: Map<String, String>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) nameChatChannelsNow(names)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun nameChatChannelsNow(names: Map<String, String>) {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        // Under the chat channels' lock: a channel read here and deleted before the call below would come back.
        synchronized(chatChannels) {
            try {
                for (chat in manager.notificationChannels) {
                    if (CHAT_MARK !in chat.id) continue
                    val conversation = chat.conversationId ?: continue
                    val wanted = when (val name = names[conversation]) {
                        null -> PRIVATE_NAME
                        else -> name.takeIf { it.isNotBlank() } ?: continue
                    }
                    if (chat.name?.toString() == wanted) continue
                    manager.createNotificationChannel(
                        NotificationChannel(chat.id, wanted, chat.importance).apply { description = chat.description },
                    )
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "the chats' own channels could not be named (${e::class.simpleName})")
            }
        }
    }

    /**
     * Deletes every chat channel this app made ([CHAT_MARK]) that is still an untouched copy of its parent and has no
     * notification up. Run at every resume of the app: a copy made for a look at Android's page that changed nothing
     * must not stay, or it would hold settings sync's Direct sound for good ([anyConversationUnder]). A copy the person
     * changed is that chat's own setting and stays; channels Android made itself are never touched. A copy whose parent
     * is gone goes whatever it holds: a new sound picked here made the alert anew under a new id that is never used
     * again, so no notification reaches the copy any more, and it would only show the chat twice in Android's list.
     * Never the channel of a chat whose page "Chat sound" asked for in this resume ([chatOpenedThisResume]): call
     * [resumed] first, on the main thread.
     */
    fun dropUnchangedChatChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) dropUnchangedChatChannelsNow()
    }

    /**
     * A new resume of the app has begun (main thread, before its [dropUnchangedChatChannels]): the chat whose page was
     * asked for in the resume before is the sweep's again.
     */
    fun resumed() {
        chatOpenedThisResume = null
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun dropUnchangedChatChannelsNow() {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        synchronized(chatChannels) { dropUnchangedChatChannelsLocked(manager) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun dropUnchangedChatChannelsLocked(manager: NotificationManager) {
        try {
            val channels = manager.notificationChannels
            val ours = channels.filter { CHAT_MARK in it.id }
            if (ours.isEmpty()) return
            val active = manager.activeNotifications
            val opened = chatOpenedThisResume
            for (chat in ours) {
                // Android's page for it may be opening now: the next resume judges it.
                if (opened != null && chat.conversationId == opened) continue
                val parent = channels.firstOrNull { it.id == chat.parentChannelId }
                if (parent == null) {
                    manager.deleteNotificationChannel(chat.id)
                    continue
                }
                // A message of the chat is posted on the parent's id with the chat's shortcut, and shows through the
                // chat's channel: deleting that channel would take it out of the shade.
                val up = active.any { posted ->
                    val n = posted.notification
                    n.channelId == chat.id || (n.channelId == parent.id && n.shortcutId != null && n.shortcutId == chat.conversationId)
                }
                if (!up && isUntouchedCopy(chat, parent)) manager.deleteNotificationChannel(chat.id)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "the chats' own channels could not be read (${e::class.simpleName})")
        }
    }

    /**
     * [chat] still has what [makeChatChannel] gave it from [parent]. An app cannot set "override Do not disturb" or a
     * lock-screen visibility on a channel it makes, so a copy starts without them whatever the parent has: those two are
     * judged against what the app made, not against the parent. "Priority", and on Android 12 and later "not a
     * conversation", make it the person's too. Judged by values only, as the design has it, and against the parent as it
     * is NOW: a copy whose parent was changed after it was made no longer matches and stays, as if it were the chat's own
     * setting (it then keeps the values it was made with).
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun isUntouchedCopy(chat: NotificationChannel, parent: NotificationChannel): Boolean =
        chat.importance == parent.importance &&
            chat.sound == parent.sound &&
            chat.shouldVibrate() == parent.shouldVibrate() &&
            chat.vibrationPattern.contentEquals(parent.vibrationPattern) &&
            chat.shouldShowLights() == parent.shouldShowLights() &&
            chat.lightColor == parent.lightColor &&
            chat.canShowBadge() == parent.canShowBadge() &&
            !chat.canBypassDnd() &&
            chat.lockscreenVisibility == NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE &&
            !chat.isImportantConversation &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !chat.isDemoted)

    /** Whether any of this app's notifications is up on one of [ids]; true when that cannot be known. */
    private fun anyPostedOn(ids: List<String>): Boolean {
        val active = try {
            app.getSystemService(NotificationManager::class.java)?.activeNotifications ?: return true
        } catch (_: RuntimeException) {
            return true
        }
        return active.any { posted ->
            val id = NotificationCompat.getChannelId(posted.notification)
            id != null && id in ids
        }
    }

    /** The address Android plays for [sound]; null for [Sound.Silent]. */
    fun uriOf(sound: Sound, ring: Boolean): Uri? = when (sound) {
        Sound.Silent -> null
        Sound.PhoneDefault -> RingtoneManager.getDefaultUri(if (ring) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION)
        // By name, not by number: Android keeps a channel's sound for good, and a later build may
        // number the resources differently.
        is Sound.Bundled -> (if (ring) Tones.rings else Tones.messages).firstOrNull { it.id == sound.id }
            ?.let { Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${app.packageName}/raw/${app.resources.getResourceEntryName(it.res)}") }
            ?: RingtoneManager.getDefaultUri(if (ring) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION)
        is Sound.Picked -> Uri.parse(sound.uri)
    }

    /** A name for [sound] in the settings. */
    fun labelOf(sound: Sound, ring: Boolean): String = when (sound) {
        Sound.Silent -> "Silent"
        Sound.PhoneDefault -> if (ring) "Phone's ringtone" else "Phone's notification sound"
        is Sound.Bundled -> (if (ring) Tones.rings else Tones.messages).firstOrNull { it.id == sound.id }?.label ?: "Phone's default"
        is Sound.Picked -> sound.title.ifBlank { "From the phone" }
    }

    /** Audio attributes for a channel of this kind. */
    fun attributes(ring: Boolean): AudioAttributes = AudioAttributes.Builder()
        .setUsage(if (ring) AudioAttributes.USAGE_NOTIFICATION_RINGTONE else AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private fun delete(ids: List<String>) {
        val manager = NotificationManagerCompat.from(app)
        // The chats' channels this app made under them go too: nothing reaches them under a gone alert, and left there
        // a later "Chat sound" would list the chat twice. Android's own children are left to Android. Missed ones
        // (the list could not be read) go at the next resume ([dropUnchangedChatChannels]). Under the chat channels'
        // lock: the naming pass ([nameChatChannels]) must not make one of them again after it went.
        synchronized(chatChannels) {
            val copies = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    manager.notificationChannelsCompat.filter { channel ->
                        val parent = channel.parentChannelId
                        CHAT_MARK in channel.id && parent != null && parent in ids
                    }.map { it.id }
                } catch (_: RuntimeException) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            copies.forEach { manager.deleteNotificationChannel(it) }
            ids.forEach { manager.deleteNotificationChannel(it) }
        }
    }

    /**
     * Until one is picked: [Vibration.Short] on a phone the app is new on, and what it always was where an earlier version
     * made its channels already. Decided once, before this start makes any channel, and stored.
     */
    private fun readMessageVibration(): Vibration {
        val stored = prefs.getString(KEY_MESSAGE_VIBRATION, null)
        Vibration.messages.firstOrNull { it.name == stored }?.let { return it }
        val new = try {
            NotificationManagerCompat.from(app).notificationChannelsCompat.isEmpty()
        } catch (_: RuntimeException) {
            false
        }
        return (if (new) Vibration.Short else Vibration.PhoneOnly)
            .also { prefs.edit().putString(KEY_MESSAGE_VIBRATION, it.name).apply() }
    }

    private fun read(key: String): Sound {
        val kind = prefs.getString("${key}_kind", null)
        val value = prefs.getString("${key}_value", null).orEmpty()
        return when (kind) {
            "silent" -> Sound.Silent
            "bundled" -> Sound.Bundled(value)
            "picked" -> Sound.Picked(value, prefs.getString("${key}_title", null).orEmpty())
            else -> Sound.PhoneDefault
        }
    }

    /**
     * The Group sound as stored. Absent (never picked), `same`, and a kind this build does not know all read as
     * "follows the Direct sound" (null), never as the phone's default as [read] has it for the others, and nothing
     * rewrites what is stored: until a pick here, every message plays what it played before.
     */
    private fun readGroup(): Sound? {
        val value = prefs.getString("${KEY_GROUP}_value", null).orEmpty()
        return when (prefs.getString("${KEY_GROUP}_kind", null)) {
            "default" -> Sound.PhoneDefault
            "silent" -> Sound.Silent
            "bundled" -> Sound.Bundled(value)
            "picked" -> Sound.Picked(value, prefs.getString("${KEY_GROUP}_title", null).orEmpty())
            else -> null
        }
    }

    /** Stores the Group sound; null is stored as `same` (picked), never removed (never picked). */
    private fun writeGroup(sound: Sound?) {
        if (sound != null) return write(KEY_GROUP, sound)
        prefs.edit().putString("${KEY_GROUP}_kind", GROUP_SAME).remove("${KEY_GROUP}_value").remove("${KEY_GROUP}_title").apply()
    }

    private fun write(key: String, sound: Sound) {
        val edit = prefs.edit()
        when (sound) {
            Sound.PhoneDefault -> edit.putString("${key}_kind", "default").remove("${key}_value")
            Sound.Silent -> edit.putString("${key}_kind", "silent").remove("${key}_value")
            is Sound.Bundled -> edit.putString("${key}_kind", "bundled").putString("${key}_value", sound.id)
            is Sound.Picked -> edit.putString("${key}_kind", "picked").putString("${key}_value", sound.uri).putString("${key}_title", sound.title)
        }
        edit.apply()
    }

    private fun versioned(base: String, version: Int) = versionedChannelId(base, version)

    private companion object {
        const val KEY_MESSAGE = "message"
        const val KEY_RING = "ring"
        const val KEY_GROUP = "group"
        const val GROUP_SAME = "same"
        const val KEY_MESSAGE_VERSION = "message_channel_version"

        /** The Other channel's own version; absent until a Group sound is first picked (then the Direct one's is shared). */
        const val KEY_OTHER_VERSION = "other_channel_version"
        const val KEY_RING_VERSION = "ring_channel_version"
        const val KEY_DIRECT_BASE = "direct_channel"
        const val KEY_MESSAGE_VIBRATION = "message_vibration"
        const val KEY_RING_VIBRATION = "ring_vibration"
        const val BASE_OTHER = "messages"
        const val BASE_REACTIONS = "reactions"
        const val BASE_MENTIONS = "mentions"
        const val BASE_DIRECT = "direct"
        const val BASE_RING = "call_ring"

        /** Settings sync's log tag: a held sound shows beside the sync's own cycle lines. */
        const val SYNC_TAG = "SettingsSync"
        const val TAG = "TalqSounds"

        /** In the id of a chat's channel this app made ([makeChatChannel]); never in Android's own (`parent : id`). */
        const val CHAT_MARK = ":chat:"

        /** The name of a chat's own channel while the chat is marked sensitive or not in the list ([nameChatChannels]). */
        const val PRIVATE_NAME = "Private conversation"
    }
}

/** One round of [vibration] for the picker's preview; the phone's own vibration settings still decide whether it is felt. */
fun previewVibration(context: Context, vibration: Vibration, store: SoundStore, ring: Boolean) {
    val vibrator = context.getSystemService(Vibrator::class.java) ?: return
    vibrator.cancel()
    val pattern = vibration.pattern ?: return
    @Suppress("DEPRECATION") // its successor needs Android 13
    vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1), store.attributes(ring))
}

/** Plays one sound at a time for the picker's preview. */
class SoundPreview(private val context: Context) {
    private var playing: Ringtone? = null

    fun play(uri: Uri?, ring: Boolean, store: SoundStore) {
        stop()
        if (uri == null) return
        playing = RingtoneManager.getRingtone(context, uri)?.apply {
            audioAttributes = store.attributes(ring)
            play()
        }
    }

    fun stop() {
        playing?.stop()
        playing = null
    }
}
