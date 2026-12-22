package talq.app.settingssync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import talq.app.call.BackgroundMode
import talq.app.call.CallBackgroundChoice
import talq.app.call.CallBackgroundStore
import talq.app.data.AppearanceStore
import talq.app.data.ChatPattern
import talq.app.data.ListSortStore
import talq.app.data.ThemeChoice
import talq.app.sound.Sound
import talq.app.sound.SoundStore
import talq.app.sound.SyncedSound
import talq.app.stickers.StickerStore
import talq.core.model.ListMode
import talq.core.model.RoomFilter
import talq.core.model.RoomSort
import talq.core.model.TopicView
import talq.core.settingssync.ANDROID_OWNED_KEYS
import talq.core.settingssync.SETTING_CALL_BACKGROUND
import talq.core.settingssync.SETTING_CHAT_BACKGROUND
import talq.core.settingssync.SETTING_CHAT_LIST
import talq.core.settingssync.SETTING_TOPIC_VIEW
import talq.core.settingssync.SETTING_LIST_FILTER
import talq.core.settingssync.SETTING_LIST_SORT
import talq.core.settingssync.SETTING_MESSAGE_SOUND
import talq.core.settingssync.SETTING_RINGTONE
import talq.core.settingssync.SETTING_THEME
import talq.core.settingssync.SettingValue
import talq.core.settingssync.WIRE_CUSTOM
import talq.core.settingssync.isStickerKey
import talq.core.settingssync.stickerKey
import talq.core.settingssync.stickerSetOf

/**
 * The phone's own settings as settings sync sees them: the wire value of each key it owns (read from
 * what is STORED, so a default nobody picked is "unset" and makes no claim), the applies through the
 * stores' own setters, the ringtone hold, and the nudges.
 *
 * Wire ids are TalQ for desktop's where desktop has the value: the phone's "Bong" is desktop's "Tone"
 * (the same sound), its "Soft bell" and "Double ring" are desktop's "soft" and "uk"; the phone's own
 * sound is "system"; a sound picked from the phone's own list is "custom", and its address and title
 * never leave the phone. The call background's pictures are the eight both apps ship, named by their file name
 * without its number and extension; the user's own picture is "custom" and never leaves the phone either. A stored
 * id this build does not have reads as what it actually plays or shows.
 *
 * Main thread only.
 */
class SettingsNative(
    private val appearance: AppearanceStore,
    private val listSort: ListSortStore,
    private val sounds: SoundStore,
    private val callBackgrounds: CallBackgroundStore,
    private val stickers: StickerStore,
    /** A call rings or runs: remaking the ringing channel now would end the ringing notification. */
    private val callActive: () -> Boolean,
) {
    val owned: Set<String> = ANDROID_OWNED_KEYS

    /** The list's order is read from its file at start: until then "not read yet" must not pass for "never picked". */
    val ready: StateFlow<Boolean> get() = listSort.known

    fun read(): Map<String, SettingValue> {
        val out = LinkedHashMap<String, SettingValue>()
        appearance.picked.value?.let { out[SETTING_THEME] = SettingValue.Token(it.id) }
        appearance.storedChatPattern?.let { out[SETTING_CHAT_BACKGROUND] = SettingValue.Token(it.id) }
        listSort.storedSort?.let { out[SETTING_LIST_SORT] = SettingValue.Token(sortWire(it)) }
        listSort.storedFilter?.let { out[SETTING_LIST_FILTER] = SettingValue.Token(filterWire(it)) }
        if (sounds.messageStored) out[SETTING_MESSAGE_SOUND] = SettingValue.Token(messageWire(sounds.message.value))
        if (sounds.ringStored) out[SETTING_RINGTONE] = SettingValue.Token(ringWire(sounds.ring.value))
        callBackgrounds.storedChoice?.let { out[SETTING_CALL_BACKGROUND] = SettingValue.Token(backgroundWire(it)) }
        appearance.storedListMode?.let { out[SETTING_CHAT_LIST] = SettingValue.Token(it.id) }
        appearance.storedTopicView?.let { out[SETTING_TOPIC_VIEW] = SettingValue.Token(it.id) }
        // A set neither added nor removed here is unset.
        for (set in stickers.storedRemoved) out[stickerKey(set)] = SettingValue.Flag(false)
        for (set in stickers.storedAdded) out[stickerKey(set)] = SettingValue.Flag(true)
        return out
    }

    fun applyHeld(key: String): Boolean = key == SETTING_RINGTONE && callActive()

    /**
     * A value the merge found showable (androidCanShow), through the same setter a pick uses. A synced
     * theme overrides an organisation's default theme, as a pick does. [NativeApply.Stored] once it is
     * stored; otherwise held, and tried again at the next cycle:
     *  - the list's order and filter are written to their file before they count as applied, and a
     *    failed write is no apply;
     *  - the sounds are stored even when equal, without making their channels anew; a real difference
     *    makes them anew keeping the person's Android settings for them, waits while notifications are
     *    up on them, and is not taken while the person's own channel settings cannot be carried
     *    ([NativeApply.KeptPhoneSettings], see SoundStore.storeMessage).
     */
    suspend fun apply(key: String, value: SettingValue): NativeApply {
        if (value is SettingValue.Flag && isStickerKey(key)) {
            if (value.on) stickers.add(stickerSetOf(key)) else stickers.remove(stickerSetOf(key))
            return NativeApply.Stored
        }
        val id = (value as? SettingValue.Token)?.text ?: return NativeApply.NotNow
        return when (key) {
            SETTING_THEME -> stored(ThemeChoice.entries.firstOrNull { it.id == id }?.let { appearance.setTheme(it); true } ?: false)
            SETTING_CHAT_BACKGROUND -> stored(ChatPattern.entries.firstOrNull { it.id == id }?.let { appearance.setChatPattern(it); true } ?: false)
            SETTING_LIST_SORT -> stored(sortFromWire(id)?.let { listSort.storeSort(it) } ?: false)
            SETTING_LIST_FILTER -> stored(filterFromWire(id)?.let { listSort.storeFilter(it) } ?: false)
            SETTING_MESSAGE_SOUND -> messageFromWire(id)?.let { soundApplied(sounds.storeMessage(it)) } ?: NativeApply.NotNow
            SETTING_RINGTONE -> ringFromWire(id)?.let { soundApplied(sounds.storeRing(it)) } ?: NativeApply.NotNow
            // No hold during a call: the call already changes its background live when it is picked.
            SETTING_CALL_BACKGROUND -> stored(backgroundFromWire(id)?.let { callBackgrounds.storeSynced(it.first, it.second) } ?: false)
            SETTING_CHAT_LIST -> stored(ListMode.fromId(id)?.let { appearance.setListMode(it); true } ?: false)
            SETTING_TOPIC_VIEW -> stored(TopicView.fromId(id)?.let { appearance.setTopicView(it); true } ?: false)
            else -> NativeApply.NotNow
        }
    }

    /**
     * [key] already shows [value] (the user picked exactly it during the cycle), so it counts as applied,
     * but only once it is stored as durably as an apply, before the sidecar says "this phone holds it". A
     * pick writes the list's order and filter to their file in the background, so the same value is written
     * again here and AWAITED: false (held) when that write fails or meets another pick. Without it a process
     * death could leave the old value on disk under a sidecar naming the new one, and the old value would
     * then read as a change made here and be sent over the newer one. The other settings are
     * SharedPreferences, whose pick was queued ahead of the sidecar's write already.
     */
    suspend fun keepStored(key: String, value: SettingValue): Boolean {
        val id = (value as? SettingValue.Token)?.text
        return when (key) {
            SETTING_LIST_SORT -> id?.let { sortFromWire(it) }?.let { listSort.storeSort(it) } ?: false
            SETTING_LIST_FILTER -> id?.let { filterFromWire(it) }?.let { listSort.storeFilter(it) } ?: false
            else -> true
        }
    }

    private fun stored(ok: Boolean): NativeApply = if (ok) NativeApply.Stored else NativeApply.NotNow

    private fun soundApplied(result: SyncedSound): NativeApply = when (result) {
        SyncedSound.Stored -> NativeApply.Stored
        SyncedSound.Waiting -> NativeApply.NotNow
        SyncedSound.KeptPhoneSettings -> NativeApply.KeptPhoneSettings
    }

    /**
     * [changed] with the key whenever one of the settings changes, for the whole process. Only a nudge:
     * it arms the sync's debounce and notes the time of the change; what changed is found by comparing
     * with the sidecar. The current values are skipped, and the list's order only once it is read (its
     * first reading is no change).
     */
    fun collectChanges(scope: CoroutineScope, changed: (String) -> Unit) {
        scope.launch { appearance.picked.drop(1).collect { changed(SETTING_THEME) } }
        scope.launch { appearance.chatPattern.drop(1).collect { changed(SETTING_CHAT_BACKGROUND) } }
        scope.launch {
            listSort.known.first { it }
            launch { listSort.sort.drop(1).collect { changed(SETTING_LIST_SORT) } }
            listSort.filter.drop(1).collect { changed(SETTING_LIST_FILTER) }
        }
        scope.launch { sounds.message.drop(1).collect { changed(SETTING_MESSAGE_SOUND) } }
        scope.launch { sounds.ring.drop(1).collect { changed(SETTING_RINGTONE) } }
        scope.launch { callBackgrounds.choice.drop(1).collect { changed(SETTING_CALL_BACKGROUND) } }
        scope.launch { appearance.listMode.drop(1).collect { changed(SETTING_CHAT_LIST) } }
        scope.launch { appearance.topicView.drop(1).collect { changed(SETTING_TOPIC_VIEW) } }
        stickers.onAddedChanged = { set -> changed(stickerKey(set)) }
    }
}

/** What [SettingsNative.apply] did with a synced value. */
enum class NativeApply {
    /** Stored, no later than the sidecar that follows. */
    Stored,

    /** Not now (a write that failed, a pick made while it was written, a notification up on a sound's channel): held. */
    NotNow,

    /**
     * A sound not taken so that this phone keeps the person's own settings for its notification channels:
     * held for as long as those settings last, and the status line under the switch says so.
     */
    KeptPhoneSettings,
}

// ---------------------------------------------------------------------------------------------
// Wire ids <-> the phone's own (the table "The keys" of the settings sync spec).

internal fun sortWire(s: RoomSort): String = when (s) {
    RoomSort.Recent -> "recent"
    RoomSort.Unread -> "unread"
    RoomSort.Name -> "name"
}

internal fun sortFromWire(id: String): RoomSort? = RoomSort.entries.firstOrNull { sortWire(it) == id }

internal fun filterWire(f: RoomFilter): String = when (f) {
    RoomFilter.All -> "all"
    RoomFilter.Unread -> "unread"
    RoomFilter.Favorites -> "favorites"
    RoomFilter.Direct -> "direct"
    RoomFilter.Groups -> "groups"
    RoomFilter.Archived -> "archived"
}

internal fun filterFromWire(id: String): RoomFilter? = RoomFilter.entries.firstOrNull { filterWire(it) == id }

/** The message tones whose id is the same on both apps. */
private val SAME_MESSAGE_TONES = setOf("chime", "pop", "ding", "notify", "soft")

/** The ring tones whose id is the same on both apps. */
private val SAME_RING_TONES = setOf("classic", "bright", "landline", "oldphone", "trill")

internal fun messageWire(s: Sound): String = when (s) {
    Sound.Silent -> "none"
    Sound.PhoneDefault -> "system"
    is Sound.Bundled -> when (s.id) {
        in SAME_MESSAGE_TONES -> s.id
        "bong" -> "tone"
        else -> "system"   // a tone this build does not have plays the phone's default
    }
    is Sound.Picked -> WIRE_CUSTOM
}

internal fun messageFromWire(id: String): Sound? = when (id) {
    "none" -> Sound.Silent
    "system" -> Sound.PhoneDefault
    "tone" -> Sound.Bundled("bong")
    in SAME_MESSAGE_TONES -> Sound.Bundled(id)
    else -> null
}

internal fun ringWire(s: Sound): String = when (s) {
    Sound.Silent -> "none"
    Sound.PhoneDefault -> "system"
    is Sound.Bundled -> when (s.id) {
        in SAME_RING_TONES -> s.id
        "softbell" -> "soft"
        "double" -> "uk"
        else -> "system"   // a tone this build does not have plays the phone's ringtone
    }
    is Sound.Picked -> WIRE_CUSTOM
}

internal fun ringFromWire(id: String): Sound? = when (id) {
    "none" -> Sound.Silent
    "system" -> Sound.PhoneDefault
    "soft" -> Sound.Bundled("softbell")
    "uk" -> Sound.Bundled("double")
    in SAME_RING_TONES -> Sound.Bundled(id)
    else -> null
}

/** A bundled picture's wire id: its file name without the number and the extension (`8_space_station.jpg` = `space_station`). */
private fun pictureWire(key: String): String = key.substringAfter('_').removeSuffix(".jpg")

/**
 * The call background as the file names it. Off keeps a type and picture underneath, but sends only "off". The
 * store resolves the picture to one that exists (a bundled one, or the user's own), so Image is a bundled id or
 * "custom" (the user's own picture: the file never leaves the phone).
 */
internal fun backgroundWire(c: CallBackgroundChoice): String = when (c.mode) {
    BackgroundMode.Off -> "off"
    BackgroundMode.Blur -> "blur"
    BackgroundMode.Image -> if (CallBackgroundStore.isOwn(c.picture)) WIRE_CUSTOM else pictureWire(c.picture)
}

/** The mode and, for a picture, its bundled key; null for an id this build cannot show ("custom", a future picture). */
internal fun backgroundFromWire(id: String): Pair<BackgroundMode, String?>? = when (id) {
    "off" -> BackgroundMode.Off to null
    "blur" -> BackgroundMode.Blur to null
    else -> CallBackgroundStore.bundled.firstOrNull { pictureWire(it.key) == id }?.let { BackgroundMode.Image to it.key }
}
