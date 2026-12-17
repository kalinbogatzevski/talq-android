package talq.core.model

/** A place as Talk writes it: degrees as decimal text, checked by [parseGeo]. Never logged. */
data class GeoPoint(val lat: String, val lon: String) {
    /** The place on OpenStreetMap's own page (as Talk on the web links it). */
    val mapUrl: String get() = "https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon"
}

/**
 * What the server takes as an id (`ChatManager::GEO_LOCATION_VALIDATOR`); it does not check the range. `[0-9]`, not `\d`:
 * Android's `\d` also takes the digits of other scripts, which are no number to [String.toDouble].
 */
private val GEO = Regex(
    """^geo:(-?[0-9]{1,2}(?:\.[0-9]+)?),(-?[0-9]{1,3}(?:\.[0-9]+)?)(?:,-?[0-9]+(?:\.[0-9]+)?)?(?:;crs=wgs84)?(?:;u=[0-9]+(?:\.[0-9]+)?)?$""",
    RegexOption.IGNORE_CASE,
)

/** The place in a shared location's id, "geo:52.545051,13.374146"; null when it is none on this earth. */
fun parseGeo(id: String): GeoPoint? {
    val (lat, lon) = GEO.matchEntire(id)?.destructured ?: return null
    // Anyone can post an id: one that cannot be read must never be more than "no place".
    val north = lat.toDoubleOrNull() ?: return null
    val east = lon.toDoubleOrNull() ?: return null
    if (north !in -90.0..90.0 || east !in -180.0..180.0) return null
    return GeoPoint(lat, lon)
}

/** Where a message says somebody is, or null. Anyone can post any id, so it counts only when it can be read. */
val ChatMessage.place: GeoPoint? get() = location?.let { parseGeo(it.id) }

/** "Copy text": a location is its name and its place on the map. */
val ChatMessage.copiedText: String get() = place?.let { "${location?.name.orEmpty()}\n${it.mapUrl}".trim() } ?: plainText

/** Why a location was not shared, in one line; [status] 0 = no answer. */
fun locationRefusalText(status: Int): String = when (status) {
    // The answer was lost, not necessarily the request.
    0 -> "No answer from the server. Look in the chat before you share your location again."
    403, 412 -> "Your location wasn't shared: you can't write here."
    404 -> "Your location wasn't shared: the conversation is gone."
    else -> "Your location wasn't shared: the server refused it."
}
