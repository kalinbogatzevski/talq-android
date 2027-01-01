package talq.core.sound

// Which message channels a new message sound makes anew, and the versions their ids carry. Android fixes a
// channel's sound when the channel is made, so a new sound means a new channel under a new id, and Android
// brings a deleted id back with the settings it had: an id must never be made twice. Pure, so the vectors of the
// chat sounds design shared with TalQ for desktop can check it offline (:shared:soundCheck). The app
// (talq.app.sound.SoundStore) stores what this decides.

/** What was picked for the two message alerts (Settings > Sounds; settings sync only ever sets [Direct]). */
enum class MessageSoundPick {
    /** A new sound for "Direct messages and mentions". */
    Direct,

    /** A sound of its own for "Group and other messages". */
    GroupOwn,

    /** "Same as direct messages" for "Group and other messages". */
    GroupSame,

    /** Another vibration for both message alerts (Android fixes it with the channel, as it does the sound). */
    Vibration,
}

/**
 * The stored channel versions of the two message alerts. [m] is `message_channel_version`: the Direct
 * channel's, and the Other channel's too while [o] is absent. [o] is `other_channel_version`, null until the
 * Other channel first needs a version of its own, so on a phone that never picked a Group sound every id
 * stays what earlier releases made. Both only ever go up.
 */
data class MessageChannelVersions(val m: Int, val o: Int?) {
    /** The Other channel's version. */
    val other: Int get() = o ?: m
}

/** What a pick does: the versions to store, and which of the two channels are made anew (under new ids). */
data class MessageChannelPlan(
    val versions: MessageChannelVersions,
    val remakeDirect: Boolean,
    val remakeOther: Boolean,
)

/**
 * The plan for [pick], made while the channels stand at [now]; [groupFollows]: the Group sound follows the
 * Direct one now (never picked, "Same as direct messages", or a kind this build does not know).
 *
 * - Direct while the Group sound follows: both channels play the new sound, so both are made anew (m+1,
 *   and o+1 when o is stored; while o is absent the Other id moves with m, as in every earlier release).
 * - Direct while the Group sound has its own: only Direct. o is pinned to the Other channel's version first,
 *   so the Other id does not move with m.
 * - A Group sound of its own, or "Same as direct messages" after one: only Other (o pinned, then +1).
 * - "Same as direct messages" while it already follows: nothing is made anew (the choice is still stored).
 * - Another vibration: both, whether or not the Group sound follows (o moves only when it is stored).
 */
fun planMessageChannels(now: MessageChannelVersions, pick: MessageSoundPick, groupFollows: Boolean): MessageChannelPlan =
    when (pick) {
        MessageSoundPick.Direct ->
            if (groupFollows) {
                MessageChannelPlan(MessageChannelVersions(now.m + 1, now.o?.plus(1)), remakeDirect = true, remakeOther = true)
            } else {
                MessageChannelPlan(MessageChannelVersions(now.m + 1, now.other), remakeDirect = true, remakeOther = false)
            }
        MessageSoundPick.GroupOwn ->
            MessageChannelPlan(MessageChannelVersions(now.m, now.other + 1), remakeDirect = false, remakeOther = true)
        MessageSoundPick.GroupSame ->
            if (groupFollows) {
                MessageChannelPlan(now, remakeDirect = false, remakeOther = false)
            } else {
                MessageChannelPlan(MessageChannelVersions(now.m, now.other + 1), remakeDirect = false, remakeOther = true)
            }
        MessageSoundPick.Vibration ->
            MessageChannelPlan(MessageChannelVersions(now.m + 1, now.o?.plus(1)), remakeDirect = true, remakeOther = true)
    }

/** A channel's id at [version]: version 0 is the bare [base], the id every release before the first pick used. */
fun versionedChannelId(base: String, version: Int): String = if (version == 0) base else "${base}_v$version"
