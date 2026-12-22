package talq.core.model

import kotlin.random.Random
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Stickers, as TalQ for desktop has them (its `StickerStore`): a sticker is an ordinary message whose text is one
 * emoji, with `talq-st/<d|a>/<set>/<sticker>/<random hex>` in its referenceId. Any other app shows the emoji. TalQ
 * draws the picture, but only when the text is that sticker's own emoji: a message can never say one thing and show
 * another.
 */
data class Sticker(val id: String, val emoji: String, val name: String)

data class StickerSet(val id: String, val name: String, val stickers: List<Sticker>, val author: String = "")

/** A set of the public collection as its `index.json` tells of it; [show] are a few of its stickers' ids to look at. */
data class StickerOffer(val id: String, val name: String, val author: String, val count: Int, val rev: Int, val show: List<String>)

/** The name a sticker goes by: its set and its own id. */
data class StickerKey(val set: String, val sticker: String) {
    override fun toString(): String = "$set/$sticker"

    companion object {
        fun parse(text: String): StickerKey? {
            val parts = text.split('/')
            if (parts.size != 2 || !isStickerId(parts[0], MAX_SET_ID) || !isStickerId(parts[1], MAX_STICKER_ID)) return null
            return StickerKey(parts[0], parts[1])
        }
    }
}

private const val MAX_SET_ID = 16
private const val MAX_STICKER_ID = 20
private const val MAX_STICKERS = 60
private const val MAX_OFFERED = 12
private const val MAX_COLLECTION = 60
private const val MAX_SHOWN = 4

private val ID = Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?")
private val REFERENCE = Regex("talq-st/[da]/([a-z0-9-]{2,16})/([a-z0-9-]{1,20})/[0-9a-f]{8,}")
private val LENIENT = Json { ignoreUnknownKeys = true }

fun isStickerId(id: String, max: Int = MAX_SET_ID): Boolean = id.length <= max && ID.matches(id)

/** The sticker a referenceId names, or null. */
fun stickerOf(referenceId: String): StickerKey? {
    if (!referenceId.startsWith("talq-st/")) return null
    val m = REFERENCE.matchEntire(referenceId) ?: return null
    return StickerKey(m.groupValues[1], m.groupValues[2]).takeIf { isStickerId(it.set, MAX_SET_ID) && isStickerId(it.sticker, MAX_STICKER_ID) }
}

/** A referenceId of its own for one sending of [key]. 64 characters at most, Talk's limit. */
fun stickerReference(key: StickerKey): String {
    val hex = "0123456789abcdef"
    return "talq-st/a/$key/" + buildString(16) { repeat(16) { append(hex[Random.nextInt(16)]) } }
}

/** An emoji with and without its variation selector is the same one. */
fun sameEmoji(a: String, b: String): Boolean = a.replace("\uFE0F", "").trim() == b.replace("\uFE0F", "").trim()

private fun element(json: String): JsonObject? = try {
    LENIENT.parseToJsonElement(json) as? JsonObject
} catch (_: IllegalArgumentException) {
    null
}

private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
private fun JsonElement?.number(): Int? = (this as? JsonPrimitive)?.intOrNull

/** A `set.json`, or null when any part of it is not as it should be. */
fun parseStickerSet(json: String): StickerSet? {
    val o = element(json) ?: return null
    val id = o["id"].text()
    val name = o["name"].text().take(40)
    if (o["v"].number() != 1 || id.length < 2 || !isStickerId(id) || name.isBlank()) return null
    val stickers = (o["stickers"] as? JsonArray).orEmpty().map { e ->
        val s = e as? JsonObject ?: return null
        Sticker(s["id"].text(), s["emoji"].text(), s["name"].text().take(60))
    }
    if (stickers.isEmpty() || stickers.size > MAX_STICKERS) return null
    if (stickers.any { !isStickerId(it.id, MAX_STICKER_ID) || it.emoji.isBlank() || it.emoji.length > 16 }) return null
    if (stickers.distinctBy { it.id }.size != stickers.size) return null
    return StickerSet(id, name, stickers, o["author"].text().take(60))
}

/** A server's `index.json`: the sets it offers with their revision. Null when it is none (what is here then stays). */
fun parseStickerIndex(json: String): Map<String, Int>? {
    val o = element(json) ?: return null
    if (o["v"].number() != 1) return null
    return (o["sets"] as? JsonArray).orEmpty().mapNotNull { e ->
        val s = e as? JsonObject ?: return@mapNotNull null
        s["id"].text().takeIf { it.length >= 2 && isStickerId(it) }?.let { it to (s["rev"].number() ?: 0) }
    }.take(MAX_OFFERED).toMap()
}

/** The public collection's `index.json`; entries that are not as they should be are left out. Null when it is none. */
fun parseStickerOffers(json: String): List<StickerOffer>? {
    val o = element(json) ?: return null
    if (o["v"].number() != 1) return null
    return (o["sets"] as? JsonArray).orEmpty().mapNotNull { e ->
        val s = e as? JsonObject ?: return@mapNotNull null
        val id = s["id"].text()
        val name = s["name"].text().take(40)
        if (id.length < 2 || !isStickerId(id) || name.isBlank()) return@mapNotNull null
        val show = (s["show"] as? JsonArray).orEmpty().map { it.text() }.filter { isStickerId(it, MAX_STICKER_ID) }.take(MAX_SHOWN)
        StickerOffer(id, name, s["author"].text().take(60), s["count"].number() ?: 0, s["rev"].number() ?: 0, show)
    }.take(MAX_COLLECTION)
}
