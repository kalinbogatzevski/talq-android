package talq.core.org

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

// The issuing side of the brand file format (BrandFile.kt), for the owner's tool and the offline
// checks only: the phone never writes a brand file.

/** At most this many signaling servers in [DesktopKeys.hpb]. */
internal const val DESKTOP_HPB_MAX = 16

/**
 * Optional payload keys that only TalQ for desktop reads: the organisation's call service (`"cti"`),
 * its signaling servers (`"hpb"`, at most [DESKTOP_HPB_MAX]) and its update manifest (`"updates"`).
 * The app's parser ignores them, as it ignores every key it does not know, and they are never
 * named in `"crit"`: a reader that does not know them must still open the file. The issuing tool
 * checks their values; this side only writes them.
 */
internal class DesktopKeys(val cti: String? = null, val hpb: List<String> = emptyList(), val updates: String? = null) {
    /** Never the addresses themselves: one may carry a token. */
    override fun toString(): String = "DesktopKeys(cti=${cti != null}, hpb=${hpb.size}, updates=${updates != null})"
}

/**
 * The payload's bytes, padded to exactly [PAYLOAD_SIZE] with a trailing `"pad"` of zeros, so every
 * brand's file has the same size. Throws when the payload is too large to fit (a logo too big).
 * [desktop]'s keys and the payload's `entries`, `logTo` and `logRoom` are written only when set (an empty list writes
 * nothing), so a brand without them gets the very bytes it got before they existed.
 */
internal fun encodePayload(p: BrandPayload, desktop: DesktopKeys? = null): ByteArray {
    val json = buildJsonObject {
        put("v", 1)
        put("id", p.id)
        put("issued", p.issued)
        put("name", p.name)
        p.welcome?.let { put("welcome", it) }
        put("server", p.server)
        p.erp?.let { put("erp", it) }
        // Only when there are some, so a brand without entries keeps the very bytes it had before the key.
        p.entries.takeIf { it.isNotEmpty() }?.let { list -> put("entries", JsonArray(list.map { JsonPrimitive(it) })) }
        // The debug-log keys likewise: only when the brand has them.
        p.logTo.takeIf { it.isNotEmpty() }?.let { list -> put("logTo", JsonArray(list.map { JsonPrimitive(it) })) }
        p.logRoom?.let { put("logRoom", it) }
        put("accent", "#" + p.accent.toString(16).padStart(6, '0').uppercase())
        p.theme?.let { put("theme", it) }
        desktop?.cti?.let { put("cti", it) }
        desktop?.hpb?.takeIf { it.isNotEmpty() }?.let { list -> put("hpb", JsonArray(list.map { JsonPrimitive(it) })) }
        desktop?.updates?.let { put("updates", it) }
        put("logo", Base64.Default.encode(p.logoPng))
    }.toString()
    val bytes = json.encodeToByteArray()
    val padding = PAYLOAD_SIZE - bytes.size - ""","pad":""""".length
    require(padding >= 0) { "the brand does not fit (${bytes.size} bytes before padding)" }
    val padded = json.dropLast(1) + ""","pad":"""" + "0".repeat(padding) + "\"}"
    return padded.encodeToByteArray().also { check(it.size == PAYLOAD_SIZE) }
}

/**
 * A brand file for the code behind [derived], signed with [seed]. [nonce] (12 bytes) must be fresh
 * for every file written under the same code: the tool draws it from a strong random source.
 * [desktop]: the desktop-only keys to carry too (see [encodePayload]).
 */
internal fun writeBrandFile(payload: BrandPayload, derived: Derived, seed: ByteArray, nonce: ByteArray, desktop: DesktopKeys? = null): ByteArray {
    require(nonce.size == 12)
    val payloadBytes = encodePayload(payload, desktop)
    val keyId = keyIdOf(ed25519PublicKey(seed))
    val sig = ed25519Sign(seed, signedMessage(keyId, derived.fileId, payloadBytes))
    val envelope = """{"v":1,"key":"$keyId","payload":"${Base64.Default.encode(payloadBytes)}","sig":"${Base64.Default.encode(sig)}"}"""
        .encodeToByteArray()
    check(envelope.size == ENVELOPE_SIZE)
    val sealed = aesGcmSeal(derived.aesKey, nonce, brandAad(derived.fileId), envelope)
    return (BRAND_MAGIC.encodeToByteArray() + nonce + sealed).also { check(it.size == BRAND_FILE_SIZE) }
}
