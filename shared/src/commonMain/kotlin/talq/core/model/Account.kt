package talq.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import talq.core.net.asText
import talq.core.net.bool
import talq.core.net.int
import talq.core.net.long
import talq.core.net.obj
import talq.core.net.str
import talq.core.net.strings

/** What Login Flow v2 hands back, and what the app must persist to stay signed in. */
@Serializable
data class Credentials(
    val server: String,
    val loginName: String,
    val appPassword: String,
) {
    override fun toString(): String = "Credentials(server=$server, loginName=$loginName, appPassword=***)"
}

/** Implemented by the app (Android Keystore backed). The core never stores credentials itself. */
interface CredentialStore {
    suspend fun load(): Credentials?
    suspend fun save(credentials: Credentials)
    suspend fun clear()
}

data class UserInfo(
    /** The account id. This, not the login name, is the `actorId` on the user's messages. */
    val userId: String,
    val displayName: String,
)

/** The parts of `/cloud/capabilities` the client acts on. */
data class TalkCapabilities(
    /** `spreed.features` */
    val features: Set<String>,
    /** `spreed.features-local`: not available in federated conversations. */
    val featuresLocal: Set<String>,
    /** `spreed.version`, e.g. "25.0.7". Empty when Talk is not installed. */
    val talkVersion: String,
    /** Nextcloud version string, e.g. "34.0.3". */
    val serverVersion: String,
    val serverMajor: Int,
    /** `spreed.config.chat.max-length` */
    val maxMessageLength: Int,
    /** `notifications.ocs-endpoints` */
    val notificationFeatures: Set<String>,
    /** `notifications.push` */
    val notificationPush: Set<String>,
    val raw: JsonObject,
) {
    fun has(feature: String): Boolean = feature in features

    val hasTalk: Boolean get() = features.isNotEmpty()

    /** Topics ("threads") are available. Gate every topic surface on this. */
    val threads: Boolean get() = has("threads")
    val reactions: Boolean get() = has("reactions")
    val readMarker: Boolean get() = has("chat-read-marker")

    /** A chat can be marked read without a message id: up to the conversation's last one. */
    val readLast: Boolean get() = has("chat-read-last")

    /** A chat can be marked unread (`DELETE chat/{token}/read`). */
    val markUnread: Boolean get() = has("chat-unread")

    val referenceId: Boolean get() = has("chat-reference-id")
    val keepNotifications: Boolean get() = has("chat-keep-notifications")

    /** A file share can carry a caption (`talkMetaData.caption`). */
    val mediaCaption: Boolean get() = has("media-caption")

    /**
     * Own messages can show whether everyone has read them: the server exposes the last message
     * read by every participant who shares their read status (`lastCommonReadMessage`,
     * `X-Chat-Last-Common-Read`).
     */
    val readStatus: Boolean get() = has("chat-read-status")

    /**
     * The user shares their own read status (`config.chat.read-privacy` 0). Only then does the
     * server tell them how far the others have read; shown only when both hold.
     */
    val sharesReadStatus: Boolean
        get() = (raw.obj("capabilities")?.obj("spreed")?.obj("config")?.obj("chat")?.int("read-privacy") ?: 0) == 0

    /** A ringing phone can ask whether to keep ringing (`GET call/{token}/notification-state`). */
    val callNotificationState: Boolean get() = has("call-notification-state-api")

    /**
     * `config.call.recording-consent`: 0 never asked, 1 always required, 2 per conversation.
     * When required, joining a call without consent answers 400.
     */
    val recordingConsent: Int
        get() = raw.obj("capabilities")?.obj("spreed")?.obj("config")?.obj("call")?.int("recording-consent") ?: 0

    /** `config.call.enabled`: calls are switched on for this user (true when the server says nothing). */
    val callsEnabled: Boolean
        get() = raw.obj("capabilities")?.obj("spreed")?.obj("config")?.obj("call")?.bool("enabled", true) ?: true

    /** The shared-items endpoints (`/chat/{token}/share...`) exist. */
    val sharedItems: Boolean get() = has("rich-object-list-media")

    /** The messages around one can be read, however far back it is (see `TalkClient.newer`). */
    val messageContext: Boolean get() = has("chat-get-context")

    /** A chat message can be sent without notifying anyone (`silent` on the send). */
    val silentSend: Boolean get() = has("silent-send")

    /** Conversations can be favourites, pinned to the top of the list. */
    val favorites: Boolean get() = has("favorites")

    /** The user can choose what a conversation notifies them of ([NotificationLevel]). */
    val notificationLevels: Boolean get() = has("notification-levels")

    /** Ringing for calls is a switch of its own per conversation. */
    val notificationCalls: Boolean get() = has("notification-calls")

    /** Conversations can be archived: out of the list, kept with their history. */
    val archivedConversations: Boolean get() = has("archived-conversations-v2")

    /** Conversations can be marked as important (they notify also where others are held back). */
    val importantConversations: Boolean get() = has("important-conversations")

    /** The user's own "Note to self" conversation can be asked for (`GET room/note-to-self` makes it). */
    val noteToSelf: Boolean get() = has("note-to-self")

    /** A location can be shared (not into a federated conversation). */
    val locations: Boolean get() = has("geo-location-sharing")

    /** Messages can be pinned, and the pinned ones listed. */
    val pinnedMessages: Boolean get() = has("pinned-messages") && sharedItems

    /** A reminder can be set on a message (not for a federated conversation). */
    val remindLater: Boolean get() = has("remind-me-later")

    /** The reminders still to come can be listed. */
    val upcomingReminders: Boolean get() = has("upcoming-reminders")

    /** Messages can be searched, in one conversation and in all of them. */
    val messageSearch: Boolean get() = has("unified-search")

    /** Polls in group conversations can be read, voted in, ended and created. */
    val polls: Boolean get() = has("talk-polls")

    /** The `/chat/{token}/schedule` family (list, schedule, edit, delete) exists; not for a federated conversation. */
    val scheduledMessages: Boolean get() = has("scheduled-messages")

    /** Bots can be enabled per conversation (`bot/{token}` lists them). */
    val bots: Boolean get() = has("bots-v1")

    /**
     * A shared file can be flagged as a voice message (`talkMetaData.messageType` =
     * `voice-message`); the server keeps the flag only for audio/mpeg and audio/wav.
     */
    val voiceMessages: Boolean get() = has("voice-message-sharing")

    private val threadReadCaps: JsonObject? get() = raw.obj("capabilities")?.obj("talq_thread_read")

    /**
     * The server app `talq_thread_read` (version 1 or later) keeps the user's per-topic "seen" positions, so they
     * can be shared between the user's devices (`TalkClient.topicSeen` and the others). Absent: they stay per device.
     */
    val threadRead: Boolean get() = (threadReadCaps?.long("version") ?: 0L) >= 1L

    /** `talq_thread_read.push`: the app pushes `talq_thread_read {"token":...}` over notify_push when a position changes. */
    val threadReadPush: Boolean get() = threadRead && (threadReadCaps?.bool("push") ?: false)

    private val userStatusCaps: JsonObject? get() = raw.obj("capabilities")?.obj("user_status")

    /**
     * The user status app is on (its `user_status` capabilities are there), so the own status can be
     * read and set. `enabled` only counts when it says false.
     */
    val userStatus: Boolean get() = userStatusCaps?.bool("enabled", true) ?: false

    /** `user_status.supports_busy`: "busy" may be set as a status type. */
    val userStatusBusy: Boolean get() = userStatusCaps?.bool("supports_busy") ?: false

    /** `user_status.supports_emoji`: a custom message may carry an emoji (true when the server says nothing). */
    val userStatusEmoji: Boolean get() = userStatusCaps?.bool("supports_emoji", true) ?: true

    /** `spreed.config.attachments`: whether and where this user may upload files for a chat. */
    val attachments: AttachmentConfig
        get() {
            val a = raw.obj("capabilities")?.obj("spreed")?.obj("config")?.obj("attachments")
            return AttachmentConfig(
                allowed = a?.bool("allowed", true) ?: true,
                folder = a?.str("folder").orEmpty().trim('/').ifEmpty { "Talk" },
                conversationSubfolders = a?.bool("conversation-subfolders") ?: false,
            )
        }

    /**
     * The notifications app knows the web push endpoints at all. Whether the admin has enabled
     * it is only learnt by trying to register ([talq.core.WebPushResult.Disabled]).
     */
    val webPushKnown: Boolean get() = notificationFeatures.any { it.contains("webpush", ignoreCase = true) } ||
        notificationPush.any { it.contains("webpush", ignoreCase = true) }

    companion object {
        fun fromOcsData(data: JsonObject): TalkCapabilities {
            val caps = data.obj("capabilities") ?: JsonObject(emptyMap())
            val spreed = caps.obj("spreed")
            val notifications = caps.obj("notifications")
            val version = data.obj("version")
            return TalkCapabilities(
                features = spreed?.strings("features")?.toSet() ?: emptySet(),
                featuresLocal = spreed?.strings("features-local")?.toSet() ?: emptySet(),
                talkVersion = spreed?.str("version") ?: "",
                serverVersion = version?.str("string") ?: "",
                serverMajor = version?.int("major") ?: 0,
                maxMessageLength = spreed?.obj("config")?.obj("chat")?.int("max-length", 32000) ?: 32000,
                notificationFeatures = notifications?.strings("ocs-endpoints")?.toSet() ?: emptySet(),
                notificationPush = notifications?.strings("push")?.toSet() ?: emptySet(),
                raw = data,
            )
        }
    }
}

/** Where uploads for a chat go (`spreed.config.attachments`). */
data class AttachmentConfig(
    /** False: the user may not upload into chats at all (no quota, guest, admin setting). */
    val allowed: Boolean = true,
    /** The user's attachment folder relative to their root, no slashes around it ("Talk"). */
    val folder: String = "Talk",
    /**
     * The server files uploads per conversation itself: the client asks it for a draft folder,
     * uploads there and posts the file with the attachment endpoint, instead of uploading into
     * [folder] and creating a share.
     */
    val conversationSubfolders: Boolean = false,
)

/** One entry of the notifications app (API v2). */
data class TalkNotification(
    val id: Long,
    /** `spreed` for Talk. */
    val app: String,
    val user: String,
    /** ISO 8601. */
    val datetime: String,
    /** For Talk: `chat`, `room`, `call`, ... */
    val objectType: String,
    /** For Talk chat notifications: `{roomToken}/{messageId}` (plus `/{threadId}` inside a topic). */
    val objectId: String,
    val subject: String,
    val message: String,
    val link: String,
    val subjectRich: String,
    val subjectRichParameters: Map<String, RichObject>,
    val messageRich: String,
    val messageRichParameters: Map<String, RichObject>,
    val icon: String,
    val raw: JsonObject,
) {
    val isTalk: Boolean get() = app == "spreed" || app == "talk"

    /** Room token for Talk notifications, else empty. */
    val roomToken: String get() = if (isTalk) objectId.substringBefore('/') else ""

    /** Message id for Talk chat notifications, else 0. */
    val messageId: Long get() = if (isTalk) objectId.split('/').getOrNull(1)?.toLongOrNull() ?: 0L else 0L

    /** Topic id when the object id carries one, else 0. */
    val threadId: Long get() = if (isTalk) objectId.split('/').getOrNull(2)?.toLongOrNull() ?: 0L else 0L

    companion object {
        private fun rich(o: JsonObject?): Map<String, RichObject> =
            o?.mapNotNull { (k, v) -> (v as? JsonObject)?.let { k to RichObject(k, it) } }?.toMap() ?: emptyMap()

        fun fromJson(o: JsonObject): TalkNotification = TalkNotification(
            id = o.long("notification_id"),
            app = o.str("app"),
            user = o.str("user"),
            datetime = o.str("datetime"),
            objectType = o.str("object_type"),
            objectId = o["object_id"].asText() ?: "",
            subject = o.str("subject"),
            message = o.str("message"),
            link = o.str("link"),
            subjectRich = o.str("subjectRich"),
            subjectRichParameters = rich(o.obj("subjectRichParameters")),
            messageRich = o.str("messageRich"),
            messageRichParameters = rich(o.obj("messageRichParameters")),
            icon = o.str("icon"),
            raw = o,
        )
    }
}
