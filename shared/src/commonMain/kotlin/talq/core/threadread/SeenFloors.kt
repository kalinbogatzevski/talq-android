package talq.core.threadread

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The pure rules of syncing per-topic "seen" positions through the server app `talq_thread_read` (contract v1).
//
// Talk keeps one read marker per conversation and none per topic. Each device remembers, per conversation, the
// newest message id the user has looked at in each bucket: bucket 0 is General (messages in no topic), any other
// bucket is a topic's id. These maps are called seen floors here. The server app stores them per user, so a topic
// read on one device is read on the others too:
//   GET  .../seen/{token}  -> { "token": "abc", "seen": { "0": 56010, "41263": 56692 } }
//   POST .../seen/{token}     { "seen": { "41263": 56692 } }  -> the merged map, same shape as GET
//   GET  .../seen          -> { "rooms": { "abc": { "0": 1, ... }, ... } }
// Per bucket the server keeps the larger of what it had and what was sent; a position never moves back. The client
// does the same: what the server says is merged into the local floors by max and never lowers a local value.

/** Bucket id -> newest message id seen in it. Bucket 0 = General. */
typealias SeenMap = Map<Long, Long>

/** The server takes at most this many buckets in one POST (more is a 400). */
const val MAX_SEEN_BUCKETS = 500

/**
 * One room's seen map as the server sends it: an object of bucket id (a JSON object key, so a string) to message
 * id. A key that is not a whole number of at least 0, or a value that is not a whole number above 0, is left out.
 * PHP sends an empty map as `[]`: anything that is not an object reads as empty.
 */
fun parseSeenMap(e: JsonElement?): SeenMap {
    val o = e as? JsonObject ?: return emptyMap()
    val out = HashMap<Long, Long>()
    for ((key, value) in o) {
        val bucket = key.trim().toLongOrNull()?.takeIf { it >= 0L } ?: continue
        val id = wholeNumber(value)?.takeIf { it > 0L } ?: continue
        out[bucket] = maxOf(out[bucket] ?: 0L, id)
    }
    return out
}

/** The `ocs.data` of `GET .../seen/{token}` or of the POST: its `seen` map. */
fun parseRoomSeen(data: JsonElement?): SeenMap = parseSeenMap((data as? JsonObject)?.get("seen"))

/** The `ocs.data` of `GET .../seen`: room token -> seen map. Empty tokens and empty maps are left out. */
fun parseAllSeen(data: JsonElement?): Map<String, SeenMap> {
    val rooms = (data as? JsonObject)?.get("rooms") as? JsonObject ?: return emptyMap()
    val out = HashMap<String, SeenMap>()
    for ((token, map) in rooms) {
        if (token.isBlank()) continue
        val seen = parseSeenMap(map)
        if (seen.isNotEmpty()) out[token] = seen
    }
    return out
}

/** The body of the POST: `{ "seen": { "<bucket>": <id>, ... } }`. */
fun seenBody(seen: SeenMap): JsonObject = buildJsonObject {
    put("seen", buildJsonObject { for ((bucket, id) in seen.entries.sortedBy { it.key }) put(bucket.toString(), id) })
}

/** [local] with every bucket of [incoming] raised to the larger of the two. Never lowers a value. */
fun mergeSeenMax(local: SeenMap, incoming: SeenMap): SeenMap {
    if (incoming.isEmpty()) return local
    var out: HashMap<Long, Long>? = null
    for ((bucket, id) in incoming) {
        if (id <= 0L || id <= (local[bucket] ?: 0L)) continue
        val m = out ?: HashMap(local).also { out = it }
        m[bucket] = id
    }
    return out ?: local
}

/**
 * The buckets of [current] that are above what the server is known to hold ([sent]: what it answered or was sent
 * successfully): what the next POST must carry. At most [MAX_SEEN_BUCKETS], the lowest bucket ids first; the rest
 * stays risen and goes with the next one.
 */
fun risenSince(current: SeenMap, sent: SeenMap): SeenMap {
    val risen = current.filter { (bucket, id) -> id > 0L && id > (sent[bucket] ?: 0L) }
    if (risen.size <= MAX_SEEN_BUCKETS) return risen
    return risen.entries.sortedBy { it.key }.take(MAX_SEEN_BUCKETS).associate { it.key to it.value }
}

/**
 * The floors one device has for a room, as the server's buckets: [seen] (per bucket) and [seenAll] (everything up to
 * it was looked at in the view of the whole chat, which a room without topics shows: all of it is General).
 * [seenAll] therefore goes in as bucket 0. Values of 0 or below are left out.
 */
fun localFloors(seen: SeenMap, seenAll: Long): SeenMap {
    val out = seen.filterValues { it > 0L }
    val general = maxOf(out[0L] ?: 0L, seenAll)
    return if (general > 0L && general != out[0L]) out + (0L to general) else out
}

/**
 * [incoming] as far as it may be taken while the read marker was put back on purpose ("Mark as unread", here or on
 * another device) at [unreadFrom]: the server never moves a position back, so a floor above that point would hide
 * again what the user asked to see as unread. Long.MAX_VALUE = nothing put back, all of it counts.
 */
fun cappedForUnread(incoming: SeenMap, unreadFrom: Long): SeenMap =
    if (unreadFrom == Long.MAX_VALUE) incoming else incoming.mapValues { minOf(it.value, unreadFrom) }.filterValues { it > 0L }

private fun wholeNumber(e: JsonElement): Long? {
    val p = e as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return if (p.isString) p.content.trim().toLongOrNull() else p.content.toLongOrNull()
}
