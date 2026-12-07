package talq.core.repo

/**
 * Where a room opens when the user taps it in the chat list and some of its unread messages are in topics
 * (#182). The same rule as TalQ for desktop (`core/TopicOpenPolicy.h`).
 *
 * Talk keeps ONE read marker per conversation and none per topic, and the official clients open a conversation
 * on its main chat, where a reply in a topic is easy to miss (nextcloud/spreed#19029). Chat apps that keep a read
 * position per topic commonly open a chat at its first unread message. TalQ shows topics as tabs, so the nearest
 * equivalent of "start at the oldest unread" is: open the tab that holds it.
 *
 * - The tab the room opens on today ([opened]: the remembered one) or General has something unread: stay. Today's
 *   behaviour, and nothing is skipped.
 * - Otherwise the topic holding the OLDEST unread message, i.e. reading order, among [mayPull]: the caller leaves
 *   out a topic on Never (the user does not follow it) and any whose level is not known.
 * - Not known for sure (no scan yet, or the unread reach past what was scanned): stay.
 *
 * When the pull may run at all (a tap in the list, nothing picked or typed since, in time) is the caller's part:
 * `RoomHostViewModel`.
 *
 * @param opened the unread bucket of the tab the room opened on (0 = General, else a topic id)
 * @return the topic to open instead, or null to stay
 */
fun topicToOpen(state: UnreadState, opened: Long, mayPull: Set<Long>): Long? {
    if (!state.loaded || !state.complete) return null
    if (state.of(opened).count > 0 || state.of(0L).count > 0) return null
    var pick: Long? = null
    var from = Long.MAX_VALUE
    for (id in state.byTopic.keys) {
        if (id == 0L || id !in mayPull) continue
        val first = state.oldestUnread(id)
        if (first <= 0L) continue
        // Oldest first; the lower id on a tie, so the same state always gives the same answer.
        if (first < from || (first == from && id < (pick ?: Long.MAX_VALUE))) {
            pick = id
            from = first
        }
    }
    return pick
}

/**
 * How long after the room was opened the first reload may still move it. Later than this the user is reading
 * whatever is on screen, and moving it would take their place away. Desktop: `kPullWindowMs`.
 */
const val TOPIC_PULL_WINDOW_MILLIS = 5_000L
