package com.nuvio.app.features.livetv.native.ppcinees

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The portal's three calls (S2), on top of the recovered protocol: `init` mints the anonymous
 * token and publishes the base to use, `search/result` finds a `vod_id` by title and `vod/info_new`
 * turns that id into the playable m3u8.
 *
 * Written like [com.nuvio.app.features.livetv.native.magis.MagisVodClient]: the transport is a
 * lambda (`send`), so the whole wire is testable without a socket, and every failure is a `null`
 * answer instead of an exception — a source that cannot resolve is an empty stream group, never a
 * crash of the stream screen.
 *
 * Nothing here logs a body, a token or a sign: the log lines carry the path and whether it worked,
 * which is what tells "the portal refused us" apart from "the CDN refused the media" (S6).
 */
internal class PpcineesVodClient(
    /** The transport: one POST, form body in, raw (still encrypted) body out. */
    private val send: suspend (url: String, headers: Map<String, String>, body: String) -> String = ::ppcineesPost,
    /** The envelope: base64 + AES-128-CBC over the answer's JSON. Injectable so tests can read plain text. */
    private val decrypt: (String) -> String = PpcineesEnvelope::decrypt,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val deviceId: () -> String = { PpcineesDevice.deviceId() },
) {

    private var token: String = ""
    private var baseUrl: String = PpcineesProtocol.BASE_URL
    private var initialization: Initialization = Initialization.PENDING

    /**
     * `POST /api/public/init` with `invited_by=&is_install=0`: stores the `token` every later call
     * carries as a header and, when the answer publishes `sys_conf.api_url2`, moves the base there.
     *
     * Attempted ONCE per client: a portal that answers nothing must not be hammered by every
     * search of the session, and the next process (or the next `PpcineesVodClient`) retries.
     */
    suspend fun initialize(): Boolean {
        when (initialization) {
            Initialization.READY -> return true
            // A failed handshake is not retried: the anonymous token is required by every call, so
            // asking again in the same session only costs time against a portal that just said no.
            Initialization.FAILED -> return false
            Initialization.PENDING -> Unit
        }
        val result = request(INIT_PATH, INIT_BODY)?.let(::resultObject)
        if (result == null) {
            initialization = Initialization.FAILED
            return false
        }
        token = result.child("user_info")?.text("token").orEmpty()
        val published = result.child("sys_conf")?.text("api_url2").orEmpty().trimEnd('/')
        if (published.startsWith("http://") || published.startsWith("https://")) baseUrl = published
        initialization = Initialization.READY
        ppcineesLog("api: init ok token=${token.isNotEmpty()} base=${baseUrl.substringAfter("://").substringBefore('/')}")
        return true
    }

    /**
     * `POST /api/search/result` with **only** `kw` and `pn=1` — a `type_pid` here makes the portal
     * answer zero items (S2) — and the item the exact title/year rules of [ppcineesSelectItem] pick.
     *
     * `null` when the search fails, when the answer is empty and when nothing is exactly that title.
     */
    suspend fun search(title: String, year: Int? = null): PpcineesVodItem? {
        val keyword = title.trim()
        if (keyword.isEmpty()) return null
        val item = ppcineesSelectItem(searchAll(keyword), listOf(keyword), year)
        ppcineesLog("api: search \"$keyword\" ($year) -> ${item?.id ?: "sin candidato"}")
        return item
    }

    /**
     * EVERY candidate `search/result` answers for [title], in the portal's order.
     *
     * A series is published as one entry per season (`"<Serie> - Temporada N"`), so the caller needs
     * the whole list to keep the requested season ([ppcineesSelectSeasonItem]); the movie uses
     * [search], which picks from this same list.
     *
     * Empty when the search fails: a dead portal and a title that does not exist are the same
     * "nothing to play" for the caller.
     */
    suspend fun searchAll(title: String): List<PpcineesVodItem> {
        val keyword = title.trim()
        if (keyword.isEmpty()) return emptyList()
        if (!ensureInitialized()) return emptyList()
        val body = "kw=${formEncode(keyword)}&pn=1"
        val json = request(SEARCH_PATH, body)
            // The portal can publish an api_url2 whose search endpoint is broken while the baked
            // base serves every call (surfclick.vd7au6.com answered `error1` to search, Dec 2026):
            // one retry against the baked base, without moving the published base — init and
            // info_new still work there and every later search does not pay the round trip twice.
            ?: bakedBaseRequest(SEARCH_PATH, body)
            ?: return emptyList()
        return PpcineesParser.parseSearch(json)
    }

    /**
     * `POST /api/vod/info_new` for [vodId], signed with `PpcineesProtocol.vodSign` over the SAME
     * `cur_time` the body carries (a sign minted for another millisecond is `system err-or`).
     *
     * [deviceId] is a parameter because the sign is over the install's id; the default is this
     * install's.
     */
    suspend fun resolve(vodId: String, deviceId: String = this.deviceId()): PpcineesVodInfo? {
        val id = vodId.trim()
        if (id.isEmpty()) return null
        if (!ensureInitialized()) return null
        val curTime = nowMs().toString()
        val body = buildString {
            append("vod_id=").append(formEncode(id))
            append("&cur_time=").append(curTime)
            append("&audio_type=0")
            append("&sign=").append(PpcineesProtocol.vodSign(deviceId, id, curTime))
        }
        val json = request(INFO_PATH, body, curTime) ?: return null
        val info = PpcineesParser.parseInfo(json)
        ppcineesLog("api: resolve $id -> ${info?.sources?.size ?: 0} fuente(s)")
        return info
    }

    private suspend fun ensureInitialized(): Boolean = when (initialization) {
        Initialization.READY -> true
        Initialization.FAILED -> false
        Initialization.PENDING -> initialize()
    }

    /**
     * The same request against the protocol's baked base, without changing [baseUrl]: the search
     * retry when the published base answers badly. `null` when the baked base IS the published
     * base (nothing to retry).
     */
    private suspend fun bakedBaseRequest(path: String, body: String, curTime: String = nowMs().toString()): String? {
        if (baseUrl == PpcineesProtocol.BASE_URL) return null
        return requestOn(PpcineesProtocol.BASE_URL, path, body, curTime)
    }

    /**
     * One signed POST. [curTime] is the value that travels BOTH as the `cur_time` header and, when
     * the caller signs a body, inside that body — one clock read per call.
     */
    private suspend fun request(path: String, body: String, curTime: String = nowMs().toString()): String? =
        requestOn(baseUrl, path, body, curTime)

    private suspend fun requestOn(host: String, path: String, body: String, curTime: String): String? {
        val headers = PpcineesProtocol.headers(deviceId(), curTime, token)
        val url = host + path
        return try {
            val plain = decrypt(send(url, headers, body))
            // The body and the token never reach the log: only the path and whether it answered.
            if (plain.isBlank()) {
                ppcineesLog("api: POST $path empty")
                null
            } else {
                plain
            }
        } catch (error: Throwable) {
            if (error is CancellationException) currentCoroutineContext().ensureActive()
            ppcineesLog("api: POST $path failed ${error::class.simpleName}: ${error.message?.take(80)}")
            null
        }
    }

    private enum class Initialization { PENDING, READY, FAILED }

    private companion object {
        const val INIT_PATH = "/api/public/init"
        const val SEARCH_PATH = "/api/search/result"
        const val INFO_PATH = "/api/vod/info_new"

        /** The reference request body of the handshake, verbatim. */
        const val INIT_BODY = "invited_by=&is_install=0"
    }
}

/** The `result` object of an answer, or `null` when the body is not this protocol's JSON. */
private fun resultObject(plain: String): JsonObject? =
    runCatching { (Json.parseToJsonElement(plain) as? JsonObject)?.get("result") as? JsonObject }.getOrNull()

private fun JsonObject.child(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.text(key: String): String =
    ((this[key] as? JsonPrimitive)?.contentOrNull ?: "").trim()

/**
 * `application/x-www-form-urlencoded` encoding of one value, by hand: `URLEncoder` is JVM-only and
 * this lives in `commonMain`. Spaces become `+` (the form convention the reference sends) and
 * everything outside the unreserved set is percent-encoded as UTF-8, so the portal receives
 * `kw=Camino+hacia+el+terror&pn=1` — a title with an accent travels as its UTF-8 bytes.
 */
private fun formEncode(value: String): String = buildString(value.length) {
    value.encodeToByteArray().forEach { byte ->
        val unsigned = byte.toInt() and 0xff
        val char = unsigned.toChar()
        when {
            char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' -> append(char)
            char == '-' || char == '_' || char == '.' || char == '~' -> append(char)
            char == ' ' -> append('+')
            else -> append('%').append(HEX[unsigned ushr 4]).append(HEX[unsigned and 0x0f])
        }
    }
}

private const val HEX = "0123456789ABCDEF"

/** One client per process: the token it mints is what makes the next call cheap. */
private val ppcineesHttpClient: HttpClient by lazy { com.nuvio.app.core.network.createApiHttpClient() }

/**
 * The Ktor transport. The `Content-Type` of the header map is replaced (not added) so the request
 * carries the form type exactly once; every other protocol header travels as it came.
 */
private suspend fun ppcineesPost(url: String, headers: Map<String, String>, body: String): String =
    ppcineesHttpClient.post(url) {
        headers
            .filterKeys { !it.equals("Content-Type", ignoreCase = true) }
            .forEach { (name, value) -> header(name, value) }
        contentType(ContentType.Application.FormUrlEncoded)
        setBody(body)
    }.bodyAsText()
