package talq.core

import kotlin.random.Random

/**
 * The app that sent a chat message. TalQ puts "talq-android/<version>/<random hex>" (TalQ for desktop:
 * "talq-desktop/...") in a message's referenceId: Talk keeps up to 64 characters of it and hands it to
 * every client with the message. Other apps put a random hex string there, or nothing, so those read as
 * "another app". It stays a unique key for the outboxes, as the random hex it replaces was.
 */
object ClientRef {
    private val SENT_WITH = Regex("^talq-(desktop|android)/([0-9A-Za-z.+-]{1,20})/[0-9a-f]{8,}$")

    fun make(app: String = "android", version: String = TalqCore.version): String {
        val prefix = "talq-$app/${version.take(20)}/"
        val n = maxOf(16, 64 - prefix.length)
        val hex = "0123456789abcdef"
        return (prefix + buildString(n) { repeat(n) { append(hex[Random.nextInt(16)]) } }).take(64)
    }

    /** "TalQ desktop 1.0.3" / "TalQ Android 0.13.1", or null when the message does not say. */
    fun label(referenceId: String): String? {
        // TalQ for desktop's automatic "on another call" reply.
        if (referenceId == talq.core.call.BusyReply.REFERENCE) return "TalQ (automatic reply)"
        if (talq.core.model.stickerOf(referenceId) != null) return if (referenceId.startsWith("talq-st/a/")) "TalQ Android" else "TalQ desktop"
        val m = SENT_WITH.matchEntire(referenceId) ?: return null
        val app = if (m.groupValues[1] == "android") "TalQ Android" else "TalQ desktop"
        return "$app ${m.groupValues[2]}"
    }
}
