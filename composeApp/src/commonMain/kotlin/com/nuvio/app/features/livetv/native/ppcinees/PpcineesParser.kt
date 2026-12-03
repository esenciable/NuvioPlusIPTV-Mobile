package com.nuvio.app.features.livetv.native.ppcinees

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One item of a `search/result`: the four fields the catalogue needs to recognise a title. */
internal data class PpcineesVodItem(
    val id: String,
    val name: String,
    val year: String,
    val pic: String,
)

/**
 * One playable entry of an `info_new` result. [isP2p] is a hint: the CDN url plays either way.
 *
 * [title] and [collection] are how the portal numbers a `vod_collection` entry: for a series
 * episode, `title` is its number as text (`"7"`) and `collection` is the same number as an int, so
 * the selection reads both. For a movie the collection has one entry and the number means nothing,
 * which is why picking an episode is the mapping layer's job and never the parser's.
 */
internal data class PpcineesVodSource(
    val url: String,
    val isP2p: Boolean,
    val title: String = "",
    val collection: Int? = null,
)

/** The `info_new` answer for one `vod_id`. */
internal data class PpcineesVodInfo(
    val name: String,
    val sources: List<PpcineesVodSource>,
)

/**
 * The two payload shapes the client reads, straight from the DECRYPTED JSON.
 *
 * `search/result` answers `result[]` (`id`, `vod_name`, `vod_year`, `vod_pic`) and `vod/info_new`
 * answers a `result` object whose playable entries live under `vod_collection[]`
 * (`vod_url`, `is_p2p`). The portal is lenient in ways that matter: a key can be missing, an int
 * can arrive as a string, `is_p2p` is an int where 1 means p2p, and an episode's number travels as
 * text in `title` and as an int in `collection`. Everything here tolerates that and returns
 * "nothing" instead of throwing, so a malformed answer never crashes a search.
 *
 * Ordering is preserved: picking the right item by name and year is the mapping layer's job, not
 * the parser's.
 */
internal object PpcineesParser {

    /** `result[]` as items. An answer without `result` (an error code) yields no items. */
    fun parseSearch(json: String): List<PpcineesVodItem> {
        val result = resultOf(json) as? JsonArray ?: return emptyList()
        return result.mapNotNull { element -> (element as? JsonObject)?.let(::itemOf) }
    }

    /** The `info_new` answer, or `null` when the body is not a `result` object. */
    fun parseInfo(json: String): PpcineesVodInfo? {
        val result = resultOf(json) as? JsonObject ?: return null
        val collections = result["vod_collection"] as? JsonArray
        return PpcineesVodInfo(
            name = result.text("vod_name"),
            // An entry the portal lists but does not serve (no `vod_url`) is dropped here: handing
            // back an empty url would turn it into an opaque player error further down.
            sources = collections.orEmpty().mapNotNull { element -> (element as? JsonObject)?.let(::sourceOf) },
        )
    }

    /**
     * ONE `vod_collection` entry as a source, or `null` when it carries no url.
     *
     * Also the shape a caller uses to re-parse a single entry it already holds.
     */
    fun parseSource(json: String): PpcineesVodSource? =
        (elementOf(json) as? JsonObject)?.let(::sourceOf)

    private fun sourceOf(entry: JsonObject): PpcineesVodSource? {
        val url = entry.text("vod_url")
        if (url.isBlank()) return null
        return PpcineesVodSource(
            url = url,
            isP2p = entry.int("is_p2p") == 1,
            title = entry.text("title"),
            collection = entry.int("collection"),
        )
    }

    private fun itemOf(entry: JsonObject): PpcineesVodItem =
        PpcineesVodItem(
            id = entry.text("id"),
            name = entry.text("vod_name"),
            year = entry.text("vod_year"),
            pic = entry.text("vod_pic"),
        )

    /** The `result` member of an envelope, or `null` when the body is not this protocol's JSON. */
    private fun resultOf(json: String): JsonElement? = (elementOf(json) as? JsonObject)?.get("result")

    private fun elementOf(json: String): JsonElement? =
        runCatching { Json.parseToJsonElement(json) }.getOrNull()

    /** A member as text, whatever primitive shape it arrived in: absent or null reads as "". */
    private fun JsonObject.text(key: String): String =
        ((this[key] as? JsonPrimitive)?.contentOrNull ?: "").trim()

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
}
