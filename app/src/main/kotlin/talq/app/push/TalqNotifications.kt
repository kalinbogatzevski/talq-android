package talq.app.push

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.LocusIdCompat
import talq.app.appContainer
import talq.app.MainActivity
import talq.app.R
import talq.app.nav.DeepLink
import talq.app.share.ChatShortcuts
import talq.app.sound.Sound
import talq.core.model.Room
import talq.core.model.RoomType

/**
 * Which alert (channel) a notification belongs to; the user tunes sound and importance of each in Android's
 * settings. What is what is decided in `UnifiedPushRegistrar.kindOf`.
 */
enum class NotificationKind {
    /** A message in a one-to-one chat, one that mentions the user by name, or an answer to the user. */
    Direct,

    /** Everything else: groups, @all, reactions, invitations, reminders; also what is not known (yet). */
    Other,

    /** Missed calls (ringing has its own channel, see talq.app.call.CallNotifications). */
    Call,
}

/** How a [NotificationKind] alerts on this phone, as the user has set it. */
enum class AlertState { On, Silent, Off }

/** What a notification that is put up does about its sound. */
enum class Alert {
    /** A new one sounds; one that is up already is changed without a sound. */
    Once,

    /** No sound (and no pop-up) yet: it is not known which alert it belongs to. [Now] follows. */
    Later,

    /** It sounds, also when it is up already: the sound [Later] held back. */
    Now,

    /** No sound at all: it was up before the phone or the app started again. */
    Never,
}

/** What [TalqNotifications.openChatSound] did. */
enum class ChatSoundOpen {
    Opened,

    /** The chat has no shortcut Android holds, so Android has no settings for it yet. */
    NoShortcut,

    /** No page of the phone takes the request (or the phone is older than Android 11). */
    NoSettingsPage,
}

/** Everything needed to draw one server notification. */
data class NotificationContent(
    /** The server's notification id; also the Android notification id. */
    val nid: Long,
    val kind: NotificationKind,
    /** Conversation token; empty when the notification is not about a conversation. */
    val token: String,
    /** Topic id, 0 when the message is in no topic (or it is unknown). */
    val threadId: Long,
    /** Message to scroll to, 0 when unknown. */
    val messageId: Long,
    /** Conversation name (or the app name when unknown). */
    val title: String,
    /** Topic title when known, else empty. */
    val topicTitle: String,
    /** Who wrote it; empty when unknown (then [text] is the server's whole subject line). */
    val sender: String,
    val text: String,
    val whenMillis: Long,
    /** More than two people: the sender is worth showing next to the conversation name. */
    val isGroup: Boolean,
    /**
     * About a chat message (a message, mention, reply or reaction): the kind a muted
     * conversation or topic silences. Not a call, an invitation or a reminder the user set.
     */
    val aboutChat: Boolean = false,
    /** The user asked to be reminded of a message. */
    val reminder: Boolean = false,
    /** Somebody reacted to a message of the user's: nothing to read, so the app's icon does not count it. */
    val reaction: Boolean = false,
    /**
     * False while it is not known which topic the message is in (the push does not say, and
     * the message has not been asked yet or could not be): [threadId] 0 then does not mean
     * "in no topic".
     */
    val topicKnown: Boolean = true,
    /** False while [kind] may still turn out to be [NotificationKind.Direct] (the push does not say who is mentioned). */
    val kindKnown: Boolean = true,
    /** Of a conversation marked sensitive: neither its name nor its picture is shown (the server leaves the text out). */
    val sensitive: Boolean = false,
    /** The account it is for (its slot); null: the one on the screen. */
    val slot: String? = null,
)

/**
 * Android notifications for server notifications: one per server notification (so a delete
 * push can remove exactly that one), bundled per conversation under a summary.
 *
 * Two alerts for messages, "Direct messages and mentions" and "Group and other messages" (called "Other
 * messages" before it had a sound of its own): the channels that were "Mentions" and "Messages" until 0.10.0,
 * renamed, so what the user set for them stays. Each plays its own sound (talq.app.sound.SoundStore), and a
 * chat can have settings of its own under the alert its ordinary messages come on ([openChatSound]).
 * Everything here finds its notifications by tag, group and extras, never by channel: a conversation's bundle
 * may hold both.
 */
object TalqNotifications {
    private const val TAG_ITEM = "talq.item"
    private const val TAG_SUMMARY = "talq.summary"
    private const val GROUP_PREFIX = "talq.room."
    private const val GROUP_OTHER = "talq.other"
    private const val ACCENT = 0xFF21E3C8.toInt()

    /** Two servers number their notifications alike, and two people on one server share conversations: each account has its own. */
    private fun itemTag(slot: String) = if (slot.isEmpty()) TAG_ITEM else "$TAG_ITEM@$slot"

    private fun summaryTag(slot: String) = if (slot.isEmpty()) TAG_SUMMARY else "$TAG_SUMMARY@$slot"

    private fun groupPrefix(slot: String) = if (slot.isEmpty()) GROUP_PREFIX else "talq.room@$slot."

    private fun here(context: Context): String = context.appContainer.slot.value

    /** Whose it is, said only on a phone with several accounts. */
    fun accountLine(context: Context, slot: String): String? {
        val accounts = context.appContainer.accounts
        if (accounts.all.value.size < 2) return null
        val account = accounts.of(slot) ?: return null
        // Two accounts of one name are told apart by their server.
        val same = accounts.others(slot).any { it.shownName == account.shownName }
        return if (same) account.shownName + " · " + account.host else account.shownName
    }

    /** The notifications' colour: the organisation's (organisation mode), else the app's teal. */
    fun accentColor(context: Context): Int =
        context.appContainer.organisation.state.value?.let { 0xFF000000.toInt() or it.accent } ?: ACCENT

    /** Missed calls; the message channels' ids come from [talq.app.sound.SoundStore]. */
    private const val CHANNEL_CALLS = "calls"
    private const val EXTRA_TOPIC = "talq.topic"
    private const val EXTRA_REMINDER = "talq.reminder"
    private const val EXTRA_CHAT = "talq.chat"
    private const val EXTRA_REACTION = "talq.reaction"

    /** Xiaomi's launcher ignores the channel's "no badge" and takes the number 0 for "not given", which counts as 1. This one it reads. */
    private const val EXTRA_XIAOMI_COUNT = "miui.messageCount"
    private const val EXTRA_TOPIC_UNKNOWN = "talq.topicUnknown"
    private const val EXTRA_MESSAGE = "talq.message"

    /** On an item that shows the user's own reply on its way (or not sent): the text's outbox key. */
    private const val EXTRA_REPLY = "talq.reply"

    /** On the intent of a tap: which notification it was. */
    private const val EXTRA_TAPPED = "talq.tapped"
    private const val EXTRA_TAPPED_SLOT = "talq.tappedSlot"

    /**
     * The user has opened a notification ([intent] is its tap): it does not come back ([TakenDown]). Any app can start
     * the activity that gets it, so only an intent of ours counts.
     */
    fun tapped(context: Context, intent: Intent) {
        val nid = intent.getLongExtra(EXTRA_TAPPED, 0L)
        val slot = intent.getStringExtra(EXTRA_TAPPED_SLOT).orEmpty()
        if (nid <= 0 || !DeepLink.isOurs(context, intent) || context.appContainer.accounts.of(slot) == null) return
        TakenDown.add(context, slot, listOf(nid))
    }

    /** The message view that is on screen right now. [bucket]: null = whole chat, 0 = General, else a topic id. */
    data class OpenChat(val token: String, val bucket: Long?) {
        /** [topicKnown] false: [threadId] 0 says nothing; only the whole chat shows the message for sure. */
        fun covers(token: String, threadId: Long, topicKnown: Boolean): Boolean =
            token == this.token && (bucket == null || (topicKnown && bucket == threadId))
    }

    /**
     * Set by the chat screen while it is in front. What arrives for that view is not announced
     * (it is already being read), and what was announced for it earlier is taken down.
     */
    @Volatile
    var openChat: OpenChat? = null
        private set

    fun chatOpened(context: Context, token: String, bucket: Long?) {
        val open = OpenChat(token, bucket)
        openChat = open
        val slot = here(context)
        val platform = context.getSystemService(NotificationManager::class.java) ?: return
        val active = try {
            platform.activeNotifications
        } catch (_: RuntimeException) {
            return
        }
        val gone = active.filter {
            // A reminder stays: opening the conversation does not answer it.
            it.tag == itemTag(slot) && it.notification.group == groupPrefix(slot) + token &&
                !it.notification.extras.getBoolean(EXTRA_REMINDER, false) &&
                open.covers(
                    token,
                    it.notification.extras.getLong(EXTRA_TOPIC, 0L),
                    topicKnown = !it.notification.extras.getBoolean(EXTRA_TOPIC_UNKNOWN, false),
                )
        }
        if (gone.isEmpty()) return
        TakenDown.add(context, slot, gone.map { it.id.toLong() })
        gone.forEach { platform.cancel(it.tag, it.id) }
        pruneSummaries(context, gone.map { it.id }.toSet(), slot)
    }

    /**
     * Take down every notification about a chat message that [muted] says yes to;
     * it is asked with the conversation token, the topic id (0 = no topic) and whether the
     * topic is known at all.
     */
    fun cancelWhere(context: Context, muted: (token: String, topicId: Long, topicKnown: Boolean) -> Boolean) {
        val platform = context.getSystemService(NotificationManager::class.java) ?: return
        val active = try {
            platform.activeNotifications
        } catch (_: RuntimeException) {
            return
        }
        val slot = here(context)
        val gone = active.filter {
            val group = it.notification.group.orEmpty()
            it.tag == itemTag(slot) && group.startsWith(groupPrefix(slot)) &&
                it.notification.extras.getBoolean(EXTRA_CHAT, false) &&
                muted(
                    group.removePrefix(groupPrefix(slot)),
                    it.notification.extras.getLong(EXTRA_TOPIC, 0L),
                    !it.notification.extras.getBoolean(EXTRA_TOPIC_UNKNOWN, false),
                )
        }
        if (gone.isEmpty()) return
        gone.forEach { platform.cancel(it.tag, it.id) }
        pruneSummaries(context, gone.map { it.id }.toSet(), slot)
    }

    fun chatClosed(token: String, bucket: Long?) {
        if (openChat == OpenChat(token, bucket)) openChat = null
    }

    /**
     * The channel a kind of notification goes to now: the message channels get a new id when
     * the user picks another message sound (see [talq.app.sound.SoundStore]).
     */
    fun channelId(context: Context, kind: NotificationKind): String {
        val sounds = context.appContainer.sounds
        return when (kind) {
            NotificationKind.Direct -> sounds.directChannel
            NotificationKind.Other -> sounds.otherChannel
            NotificationKind.Call -> CHANNEL_CALLS
        }
    }

    /** How [kind] alerts on this phone now: the app's notifications as a whole, then its channel (the alert itself). */
    fun alertState(context: Context, kind: NotificationKind): AlertState = alertState(context, kind, shortcut = null)

    /**
     * How [content] alerts on this phone now: through the channel it reaches ([carryingChannel]), so a chat given
     * settings of its own through "Chat sound" is judged by them, not by the alert they hang under.
     */
    fun alertState(context: Context, content: NotificationContent): AlertState =
        alertState(context, content.kind, shortcutOf(context, content))

    private fun alertState(context: Context, kind: NotificationKind, shortcut: String?): AlertState {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return AlertState.Off
        // A sound picked a moment ago has given it a new channel that nothing has used yet.
        ensureChannels(context)
        val channel = carryingChannel(context, kind, shortcut) ?: return AlertState.On
        return when {
            channel.importance == NotificationManagerCompat.IMPORTANCE_NONE -> AlertState.Off
            channel.importance < NotificationManagerCompat.IMPORTANCE_DEFAULT -> AlertState.Silent
            channel.sound == null && !channel.shouldVibrate() -> AlertState.Silent
            else -> AlertState.On
        }
    }

    /**
     * The two message alerts sound and pop up alike, so it does not matter on which one a message alerts.
     * They do until the user sets one of them differently. With [content], for that chat: each alert as the channel
     * its message would reach ([carryingChannel]). A group given settings of its own under Other through "Chat sound"
     * then differs from Direct, so its first card waits for its kind like any group's where the two alerts differ: a
     * mention of the user must play the Direct sound, never the chat's own one (or nothing, for a chat set to Silent),
     * and a card that sounded on Other first would not sound again on Direct. A chat whose channel Android made itself
     * (before "Chat sound", from a notification's menu) is judged by the alerts as it always was.
     */
    fun messagesAlertAlike(context: Context, content: NotificationContent? = null): Boolean {
        ensureChannels(context)
        val shortcut = content?.let { shortcutOf(context, it) }
        val direct = carryingChannel(context, NotificationKind.Direct, shortcut) ?: return true
        val other = carryingChannel(context, NotificationKind.Other, shortcut) ?: return true
        return direct.importance == other.importance && direct.sound == other.sound &&
            direct.shouldVibrate() == other.shouldVibrate() &&
            direct.vibrationPattern.contentEquals(other.vibrationPattern) &&
            // One of them may get through Do not disturb.
            direct.canBypassDnd() == other.canBypassDnd()
    }

    /**
     * The shortcut a notification of [content] carries ([show]): about a chat Android holds a shortcut of, never one
     * marked sensitive. Null for anything else, and below Android 11.
     */
    private fun shortcutOf(context: Context, content: NotificationContent): String? =
        // Only the chats of the account on the screen have shortcuts.
        if (content.aboutChat && !content.sensitive && (content.slot == null || content.slot == here(context))) ChatShortcuts.heldId(context, context.appContainer.gate.account(), content.token) else null

    /**
     * The channel a notification of [kind] carrying [shortcut] goes through. A notification always names the alert's
     * own channel, but where the chat has a channel of its own under that alert (Android 11+: a conversation channel)
     * Android sounds and shows it through that one, so that is the one whose settings count. Found as Android finds it:
     * by parent id and conversation id. Only a channel this app made through "Chat sound" counts here: one Android made
     * itself existed before, and the app went by the alert then, so a chat set apart that way behaves as it always did
     * (whether its cards show, and whether its first card waits for its kind).
     */
    private fun carryingChannel(context: Context, kind: NotificationKind, shortcut: String?): NotificationChannelCompat? {
        val manager = NotificationManagerCompat.from(context)
        val sounds = context.appContainer.sounds
        val parent = channelId(context, kind)
        if (shortcut != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val own = try {
                manager.notificationChannelsCompat.firstOrNull {
                    it.parentChannelId == parent && it.conversationId == shortcut && sounds.isChatCopy(it.id)
                }
            } catch (_: RuntimeException) {
                null
            }
            if (own != null) return own
        }
        return manager.getNotificationChannelCompat(parent)
    }

    /** The chat with [shortcut] has a channel of its own under [kind]'s alert, made through "Chat sound" or by Android itself. */
    private fun setApart(context: Context, kind: NotificationKind, shortcut: String?): Boolean =
        shortcut != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            context.appContainer.sounds.hasChatChannel(channelId(context, kind), shortcut)

    /** Idempotent; cheap enough to call before every notification. */
    fun ensureChannels(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        val sounds = context.appContainer.sounds
        // [sound] null: the phone's default, untouched (a channel at version 0, made before any sound was picked for it).
        // [vibration] null: not asked for.
        fun channel(id: String, name: String, description: String, sound: Sound?, vibration: LongArray?) {
            val builder = NotificationChannelCompat.Builder(id, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(name)
                .setDescription(description)
                // The launcher may show a dot or a count for these (its choice).
                .setShowBadge(true)
            if (sound != null) builder.setSound(sounds.uriOf(sound, ring = false), sounds.attributes(ring = false))
            if (vibration != null) builder.setVibrationPattern(vibration).setVibrationEnabled(true)
            manager.createNotificationChannel(builder.build())
        }
        val vibration = sounds.messageVibration.value.pattern
        // Both as loud as messages always were. Never a lower importance here: Android takes it over for a
        // channel the user has not touched, and a direct message must not stop popping up with an update.
        channel(
            sounds.directChannel, "Direct messages and mentions", "One-to-one chats, your name, and answers to you",
            sounds.message.value.takeIf { sounds.messagePicked }, vibration,
        )
        // Renaming an existing channel keeps what the person set for it; only its sound is fixed at creation.
        channel(
            sounds.otherChannel, "Group and other messages", "Group chats, @all, invitations and reminders",
            sounds.otherSound.takeIf { sounds.otherPicked }, vibration,
        )
        sounds.ensureReactionChannel()
        channel(CHANNEL_CALLS, "Missed calls", "Calls you did not answer, and calls that came while you were in another call", null, null)
    }

    /**
     * Whether "Chat sound" is offered for [room] (the conversation menu): Android 11 and later (settings per
     * conversation), a one-to-one, group or public chat (nobody else writes in the other kinds), and not marked
     * sensitive (such a chat has no shortcut, and its name must not appear in Android's settings). With
     * [chatSoundAvailable], the one switch for the row.
     */
    fun chatSoundOffered(room: Room): Boolean =
        chatSoundAvailable && !room.isSensitive && room.type in RoomType.ONE_TO_ONE..RoomType.PUBLIC

    /**
     * Whether this phone offers chats' own settings at all: also the switch for the hint under Settings > Sounds, so
     * that turning the row off here takes the words that point to it away too.
     */
    val chatSoundAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * Opens Android's settings of [room]'s own notifications (Android 11 and later), for [account]
     * (`NotificationGate.accountKey`). They hang on the chat's shortcut, so a chat Android holds no shortcut of (one
     * that has never notified on this phone and is not among the newest) has none yet. They hang under ONE alert, the
     * one the chat's ordinary messages come on: Direct for a one-to-one chat, Other for any other; a mention or an
     * answer in a group comes on Direct and keeps that alert's sound (its first card waits for its kind where the chat's
     * own settings differ from Direct: [messagesAlertAlike]). Where the chat has no channel of its own yet a
     * copy of that alert is made first (SoundStore.makeChatChannel): Android's page would otherwise show, and change,
     * the whole alert. A copy nobody changed goes again at the next resume (SoundStore.dropUnchangedChatChannels).
     */
    fun openChatSound(context: Context, account: String, room: Room): ChatSoundOpen {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ChatSoundOpen.NoSettingsPage
        val shortcut = ChatShortcuts.heldId(context, account, room.token) ?: return ChatSoundOpen.NoShortcut
        ensureChannels(context)
        val sounds = context.appContainer.sounds
        val parent = if (room.isOneToOne) sounds.directChannel else sounds.otherChannel
        val made = try {
            sounds.makeChatChannel(parent, shortcut, room.displayName)
        } catch (_: RuntimeException) {
            null
        }
        // Without a channel of the chat's own (the copy failed, and Android has none) the page would show, and change,
        // the whole alert: every group would get the tone picked for this one.
        if (made == null && !sounds.hasChatChannel(parent, shortcut)) return ChatSoundOpen.NoSettingsPage
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, parent)
            .putExtra(Settings.EXTRA_CONVERSATION_ID, shortcut)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            ChatSoundOpen.Opened
        } catch (_: RuntimeException) {
            // No page takes it (ActivityNotFoundException), or the phone refuses it: the copy made for it goes again.
            made?.let { sounds.dropChatChannel(it) }
            ChatSoundOpen.NoSettingsPage
        }
    }

    /** [buttons]: what its "Reply" and "Mark as read" act on; null = it has none (see [MessageActions.offered]). */
    // The permission is checked through areNotificationsEnabled(), which lint cannot see.
    @SuppressLint("MissingPermission")
    fun show(
        context: Context,
        content: NotificationContent,
        roomUnread: Int = 0,
        buttons: MessageTarget? = null,
        alert: Alert = Alert.Once,
    ) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        // Only what is about a message: a reminder or an invitation is not read there.
        val slot = content.slot ?: here(context)
        if (content.aboutChat && slot == here(context) && openChat?.covers(content.token, content.threadId, content.topicKnown) == true) {
            // Being read right now. Also takes down the first, undetailed version of it.
            TakenDown.add(context, slot, listOf(content.nid))
            cancel(context, listOf(content.nid), slot)
            return
        }
        // Android 11+: among the phone's conversations, with the picture of its shortcut, where it has one. Also what
        // decides the channel it really goes through: the chat's own one, where "Chat sound" made one under this alert.
        val shortcut = shortcutOf(context, content)
        if (alertState(context, content.kind, shortcut) == AlertState.Off) {
            // Switched off by the user (the alert, or this chat's own settings made through "Chat sound"). Its first
            // version may be up on the other alert: that one goes too. A chat turned on that way under an alert that is
            // off still shows (its bundle header is then on that alert and does not show: not checked on a phone).
            cancel(context, listOf(content.nid), slot)
            return
        }

        // A reaction is judged as any other message above; what it then goes through is the alert the icon does not count.
        // Not in a chat with settings of its own under the Other alert (made here or by Android): they are found through
        // that alert, and such a chat would lose them for reactions (one set to Silent would make a sound). Nor while the
        // Other alert hides its text on the lock screen and the reactions' own does not (reactionsOnTheirOwn).
        val sounds = context.appContainer.sounds
        val asReaction = content.reaction && content.kind == NotificationKind.Other && !setApart(context, NotificationKind.Other, shortcut)
        val reaction = asReaction && sounds.reactionsOnTheirOwn()
        val channel = if (reaction) sounds.reactionChannel else channelId(context, content.kind)
        val reactionLevel = if (asReaction) manager.getNotificationChannelCompat(sounds.reactionChannel)?.importance else null
        if (reactionLevel == NotificationManagerCompat.IMPORTANCE_NONE) {
            // Reactions alone are switched off. Its first version, not known to be one yet, may be up on the other alert.
            cancel(context, listOf(content.nid), slot)
            return
        }
        // Silent when either of the two alerts is: the Other one turned down after the reactions' own was made, or the
        // reactions' own while they go through the Other one.
        val quiet = asReaction && ((reactionLevel != null && reactionLevel < NotificationManagerCompat.IMPORTANCE_DEFAULT) ||
            alertState(context, content.kind, shortcut) == AlertState.Silent)
        val group = if (content.token.isEmpty()) (if (slot.isEmpty()) GROUP_OTHER else "$GROUP_OTHER@$slot") else groupPrefix(slot) + content.token
        val open = openIntent(context, content.token, content.threadId, content.messageId, slot)
            .putExtra(EXTRA_TAPPED, content.nid).putExtra(EXTRA_TAPPED_SLOT, slot)
            .let { DeepLink.sign(context, it) }
        val tap = PendingIntent.getActivity(
            context, requestCode(content.nid), open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // For an account that is not on the screen the name says whose it is: many phones leave the line above it out.
        val whose = if (slot == here(context)) "" else accountLine(context, slot)?.let { " → $it" }.orEmpty()
        val conversation = when {
            content.topicTitle.isNotEmpty() -> "${content.title} · ${content.topicTitle}"
            else -> content.title
        } + whose
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_talq)
            .setColor(accentColor(context))
            .setContentTitle(conversation)
            .setContentText(if (content.sender.isNotEmpty() && content.isGroup) "${content.sender}: ${content.text}" else content.text)
            .setWhen(content.whenMillis)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(alert != Alert.Now)
            .setSilent(alert == Alert.Later || alert == Alert.Never || quiet)
            .setContentIntent(tap)
            .setDeleteIntent(WaitingReceiver.swiped(context, content.nid, slot))
            .setSubText(accountLine(context, slot).takeIf { whose.isEmpty() })
            .setGroup(group)
            .setCategory(if (content.kind == NotificationKind.Call) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setNumber(if (content.reaction) 0 else badgeNumber(context, slot, group, content.nid.toInt(), roomUnread))
            .addExtras(
                Bundle().apply {
                    putLong(EXTRA_TOPIC, content.threadId)
                    putBoolean(EXTRA_CHAT, content.aboutChat)
                    putBoolean(EXTRA_REACTION, content.reaction)
                    if (content.reaction) putInt(EXTRA_XIAOMI_COUNT, 0)
                    putBoolean(EXTRA_REMINDER, content.reminder)
                    putBoolean(EXTRA_TOPIC_UNKNOWN, !content.topicKnown)
                    putLong(EXTRA_MESSAGE, content.messageId)
                },
            )
        if (buttons != null) builder.addButtons(context, buttons)
        if (shortcut != null) builder.setShortcutId(shortcut).setLocusId(LocusIdCompat(shortcut))

        if (content.sender.isNotEmpty()) {
            // A conversation-shaped notification: sender as a person, room (and topic) as title.
            val me = Person.Builder().setName("You").build()
            // The shortcut of a one-to-one chat names that person by its own id.
            val key = shortcut?.takeIf { !content.isGroup } ?: content.sender
            val sender = Person.Builder().setName(if (content.isGroup) content.sender else content.sender + whose).setKey(key).build()
            val style = NotificationCompat.MessagingStyle(me)
                .setGroupConversation(content.isGroup)
                .addMessage(content.text, content.whenMillis, sender)
            if (content.isGroup) style.setConversationTitle(conversation)
            builder.setStyle(style)
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(content.text))
        }
        manager.notify(itemTag(slot), content.nid.toInt(), builder.build())

        // The bundle header for this conversation. It never makes a sound of its own.
        val summaryTap = PendingIntent.getActivity(
            context, group.hashCode(), openIntent(context, content.token, 0L, 0L, slot),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val under = items(context, slot).filter { it.notification.group == group && it.id != content.nid.toInt() }
        val summary = NotificationCompat.Builder(context, headerChannel(context, under, channel))
            .setSmallIcon(R.drawable.ic_stat_talq)
            .setColor(accentColor(context))
            .setContentTitle(content.title)
            .setSubText(accountLine(context, slot))
            .setStyle(NotificationCompat.InboxStyle().setSummaryText(content.title))
            .setGroup(group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setContentIntent(summaryTap)
            .build()
        manager.notify(summaryTag(slot), group.hashCode(), summary)
    }

    /**
     * The channel of a bundle's header: the loudest one of the items [under] it ([own]: of the one being put
     * up). On a quieter one the header would take a direct message down among the silent ones, and on one that
     * is switched off it would not be there at all.
     */
    private fun headerChannel(context: Context, under: List<StatusBarNotification>, own: String? = null): String {
        val manager = NotificationManagerCompat.from(context)
        val direct = channelId(context, NotificationKind.Direct)
        val ids = under.mapNotNull { NotificationCompat.getChannelId(it.notification) } + listOfNotNull(own)
        return ids.distinct().maxWithOrNull(
            compareBy(
                { manager.getNotificationChannelCompat(it)?.importance ?: NotificationManagerCompat.IMPORTANCE_NONE },
                { it == direct },
            ),
        ) ?: direct
    }

    /**
     * The number this notification carries for launchers that add up the numbers of an app's
     * notifications: what brings the conversation's notifications together to [roomUnread],
     * its unread messages. At least 1; 1 when the unread number is not known.
     */
    private fun badgeNumber(context: Context, slot: String, group: String, id: Int, roomUnread: Int): Int {
        if (roomUnread <= 1) return 1
        val others = try {
            context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
                .filter {
                    it.tag == itemTag(slot) && it.id != id && it.notification.group == group &&
                        !it.notification.extras.getBoolean(EXTRA_REACTION, false)
                }
                .sumOf { maxOf(1, it.notification.number) }
        } catch (_: RuntimeException) {
            0
        }
        return (roomUnread - others).coerceAtLeast(1)
    }

    // ------------------------------------------------------------------ the buttons (see MessageActions)

    private fun NotificationCompat.Builder.addButtons(context: Context, target: MessageTarget) {
        if (target.canReply) {
            addAction(
                // No authentication asked for: whether a locked phone takes a reply is the phone's own setting.
                NotificationCompat.Action.Builder(0, "Reply", MessageActionReceiver.reply(context, target))
                    .addRemoteInput(RemoteInput.Builder(MessageActionReceiver.KEY_TEXT).setLabel("Reply").build())
                    // Only what the user types: no suggested answer that one stray tap would send.
                    .setAllowGeneratedReplies(false)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setShowsUserInterface(false)
                    .build(),
            )
        }
        if (target.canMarkRead) {
            addAction(
                NotificationCompat.Action.Builder(0, "Mark as read", MessageActionReceiver.markRead(context, target))
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    .setShowsUserInterface(false)
                    .build(),
            )
        }
    }

    /** A button's work runs: [line] beside the app's name, and no buttons (a second tap has nothing to hit). */
    fun working(context: Context, target: MessageTarget, line: String) {
        repost(context, target.nid, target.slot) {
            clearActions()
            setSubText(line)
        }
    }

    /** The work is over and the message still there: its buttons are back, [line] says why (null = nothing to say). */
    fun ready(context: Context, target: MessageTarget, line: String?) {
        repost(context, target.nid, target.slot) {
            clearActions()
            addButtons(context, target)
            setSubText(line)
        }
    }

    /**
     * The user's reply [text] under the message, with [line] on how it stands. [ref]: its outbox key; null =
     * it could not be kept anywhere (then the buttons stay, and the text can at least still be read here).
     */
    fun replying(context: Context, target: MessageTarget, ref: String?, text: String, line: String) {
        repost(context, target.nid, target.slot) { old ->
            clearActions()
            if (ref == null) addButtons(context, target) else addExtras(Bundle().apply { putString(EXTRA_REPLY, ref) })
            setSubText(line)
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(old)
            if (style != null) setStyle(style.addMessage(text, System.currentTimeMillis(), null as Person?))
            else setRemoteInputHistory(arrayOf<CharSequence>(text))
        }
    }

    /** How the reply [ref] stands, while its item is up. */
    fun replyLine(context: Context, nid: Long, ref: String, line: String) {
        if (replyOn(shown(context, nid)) == ref) repost(context, nid, here(context)) { setSubText(line) }
    }

    /** The reply [ref] is not on its way any more: its item goes. */
    fun replyGone(context: Context, nid: Long, ref: String) {
        if (replyOn(shown(context, nid)) == ref) cancel(context, listOf(nid))
    }

    /**
     * The reply [ref] is in [token]: its item goes, with the older ones of its topic, as "Mark as read" does it. Not what
     * came since, nor another topic's: nobody has read those.
     */
    fun replied(context: Context, token: String, nid: Long, ref: String) {
        val extras = shown(context, nid)?.takeIf { replyOn(it) == ref }?.extras ?: return
        // In one go: what was just cancelled may still be listed, and would keep the bundle header up.
        cancelRead(context, token, extras.getLong(EXTRA_TOPIC, 0L), extras.getLong(EXTRA_MESSAGE, 0L), nid)
    }

    /**
     * Take down the messages of [token] that are read now: those up to message [upTo], of topic [topicId]
     * (null = of any), and item [nid] itself. A reply on its way, or not sent, stays.
     */
    fun cancelRead(context: Context, token: String, topicId: Long?, upTo: Long, nid: Long = 0L, slot: String = here(context)) {
        val read = items(context, slot).filter {
            val extras = it.notification.extras
            it.id == nid.toInt() || (
                it.notification.group == groupPrefix(slot) + token && extras.getBoolean(EXTRA_CHAT, false) &&
                    replyOn(it.notification) == null && extras.getLong(EXTRA_MESSAGE, 0L) in 1..upTo &&
                    (topicId == null || (!extras.getBoolean(EXTRA_TOPIC_UNKNOWN, false) && extras.getLong(EXTRA_TOPIC, 0L) == topicId))
                )
        }
        TakenDown.add(context, slot, read.map { it.id.toLong() })
        val manager = NotificationManagerCompat.from(context)
        read.forEach { manager.cancel(it.tag, it.id) }
        pruneSummaries(context, read.map { it.id }.toSet(), slot)
    }

    private fun items(context: Context, slot: String): List<StatusBarNotification> = try {
        context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty().filter { it.tag == itemTag(slot) }
    } catch (_: RuntimeException) {
        emptyList()
    }

    /** Whether the notification [nid] is up: not read elsewhere, swiped off or taken down meanwhile. */
    fun isUp(context: Context, nid: Long, slot: String = here(context)): Boolean = shown(context, nid, slot) != null

    private fun shown(context: Context, nid: Long, slot: String = here(context)): Notification? = items(context, slot).firstOrNull { it.id == nid.toInt() }?.notification

    private fun replyOn(shown: Notification?): String? = shown?.extras?.getString(EXTRA_REPLY)

    /**
     * Put item [nid] up again, changed and without a sound. One that is not up (any more) stays away: read
     * elsewhere or swiped off, it must not come back.
     */
    @SuppressLint("MissingPermission")
    private fun repost(context: Context, nid: Long, slot: String, change: NotificationCompat.Builder.(Notification) -> Unit) {
        val old = shown(context, nid, slot) ?: return
        val builder = NotificationCompat.Builder(context, old).setOnlyAlertOnce(true).setSilent(true)
        old.extras.getCharSequenceArray(NotificationCompat.EXTRA_REMOTE_INPUT_HISTORY)?.let { builder.setRemoteInputHistory(it) }
        builder.change(old)
        NotificationManagerCompat.from(context).notify(itemTag(slot), nid.toInt(), builder.build())
    }

    /** A delete push: the server notification is gone (read elsewhere, or dismissed). */
    fun cancel(context: Context, nids: List<Long>, slot: String = here(context)) {
        val manager = NotificationManagerCompat.from(context)
        val gone = nids.map { it.toInt() }.toSet()
        gone.forEach { manager.cancel(itemTag(slot), it) }
        pruneSummaries(context, gone, slot)
    }

    /** Everything of the account in [slot]; with one account on the phone everything of the app, as ever. */
    fun cancelAll(context: Context, slot: String) {
        TakenDown.clear(context, slot)
        val manager = NotificationManagerCompat.from(context)
        if (context.appContainer.accounts.others(slot).isEmpty()) return manager.cancelAll()
        val active = try {
            context.getSystemService(NotificationManager::class.java)?.activeNotifications.orEmpty()
        } catch (_: RuntimeException) {
            return
        }
        active.filter { it.tag != null && (if (slot.isEmpty()) '@' !in it.tag else it.tag.endsWith("@$slot")) }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    /**
     * Remove bundle headers that have no notification left under them; a header whose loudest notification
     * has just gone moves to the channel of what is left.
     */
    @SuppressLint("MissingPermission")
    private fun pruneSummaries(context: Context, justCancelled: Set<Int>, slot: String) {
        val platform = context.getSystemService(NotificationManager::class.java) ?: return
        val active = try {
            platform.activeNotifications
        } catch (_: RuntimeException) {
            return
        }
        // Cancelling is asynchronous: what was just cancelled may still be listed.
        val live = active.filter { it.tag == itemTag(slot) && it.id !in justCancelled }.groupBy { it.notification.group.orEmpty() }
        for (header in active) {
            if (header.tag != summaryTag(slot)) continue
            val under = live[header.notification.group.orEmpty()]
            if (under == null) {
                platform.cancel(header.tag, header.id)
                continue
            }
            val channel = headerChannel(context, under)
            if (channel == NotificationCompat.getChannelId(header.notification)) continue
            NotificationManagerCompat.from(context).notify(
                header.tag, header.id,
                NotificationCompat.Builder(context, header.notification).setChannelId(channel).setSilent(true).build(),
            )
        }
    }

    private fun openIntent(context: Context, token: String, threadId: Long, messageId: Long, slot: String): Intent =
        if (token.isEmpty()) {
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } else {
            DeepLink(token, threadId.takeIf { it > 0 }, messageId.takeIf { it > 0 }, slot).toIntent(context)
        }

    private fun requestCode(nid: Long): Int = nid.toInt()
}
