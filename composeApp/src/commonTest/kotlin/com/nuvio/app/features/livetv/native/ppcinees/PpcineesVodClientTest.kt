package com.nuvio.app.features.livetv.native.ppcinees

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The wire side of T3 (S2/S5), driven by the captured bodies through an injected transport: no
 * socket, no token, no live portal.
 *
 * What these tests pin is the SHAPE of the three calls — `init` before the first call, `kw`+`pn`
 * only on the search (a `type_pid` there empties the answer), the `vod/info_new` body whose `sign`
 * a real device has to pass, and the `sys_conf.api_url2` handover that moves every later call to
 * the host the init publishes.
 */
class PpcineesVodClientTest {

    @Test
    fun `search sends only kw and pn and picks the item by year`() = runTest {
        val transport = FakeTransport(
            mapOf(
                "/api/public/init" to INIT_JSON,
                "/api/search/result" to PpcineesFixtures.SEARCH_RESULT_BODY,
            ),
        )

        val item = client(transport).search("Camino hacia el terror", 2003)

        assertEquals(PpcineesFixtures.SEARCH_RESULT_ID, item?.id)
        val search = transport.calls.single { it.url.endsWith("/api/search/result") }
        assertEquals("${PpcineesProtocol.BASE_URL}/api/search/result", search.url)
        // S2: `type_pid` breaks the search (it answers zero items), so it must NEVER be sent.
        assertEquals("kw=Camino+hacia+el+terror&pn=1", search.body)
        assertEquals(DEVICE_ID, search.headers["device_id"])
        assertEquals(NOW_MS.toString(), search.headers["cur_time"])
        assertEquals(PpcineesProtocol.headerSign(DEVICE_ID, NOW_MS.toString()), search.headers["sign"])
        assertEquals(TOKEN, search.headers["token"], "the token init answered travels on every call")
        assertEquals(
            PpcineesProtocol.FORM_CONTENT_TYPE,
            search.headers["Content-Type"],
            "the portal reads a form, not JSON",
        )
    }

    @Test
    fun `resolve signs info_new the way the device does`() = runTest {
        val transport = FakeTransport(
            mapOf(
                "/api/public/init" to INIT_JSON,
                "/api/vod/info_new" to PpcineesFixtures.INFO_NEW_BODY,
            ),
        )

        val info = client(transport).resolve(PpcineesFixtures.SEARCH_RESULT_ID)

        assertEquals(PpcineesFixtures.INFO_NEW_URL, info?.sources?.single()?.url)
        val call = transport.calls.single { it.url.endsWith("/api/vod/info_new") }
        assertEquals("${PpcineesProtocol.BASE_URL}/api/vod/info_new", call.url)
        assertEquals(
            "vod_id=${PpcineesFixtures.SEARCH_RESULT_ID}" +
                "&cur_time=$NOW_MS" +
                "&audio_type=0" +
                "&sign=${PpcineesProtocol.vodSign(DEVICE_ID, PpcineesFixtures.SEARCH_RESULT_ID, NOW_MS.toString())}",
            call.body,
        )
        // The sign is over the SAME cur_time the body carries, or the portal answers `system err-or`.
        assertEquals(NOW_MS.toString(), call.headers["cur_time"])
    }

    @Test
    fun `init publishes the base url every later call uses`() = runTest {
        val transport = FakeTransport(
            mapOf(
                "/api/public/init" to INIT_JSON_WITH_CDN_BASE,
                "/api/search/result" to PpcineesFixtures.SEARCH_RESULT_BODY,
            ),
        )

        client(transport).search("Camino hacia el terror", 2003)

        assertEquals(
            "${PpcineesProtocol.BASE_URL}/api/public/init",
            transport.calls.first().url,
            "the handshake is what asks where to call next, so it goes to the baked base",
        )
        assertEquals(
            "https://surfclick.vd7au6.com/api/search/result",
            transport.calls.last().url,
            "sys_conf.api_url2 replaces the baked base",
        )
    }

    @Test
    fun `searchAll answers every candidate the portal lists, in its own order`() = runTest {
        // A series is published as one entry per season, so the caller needs the whole list to pick
        // the season it wants; `search` is the same call with the movie selection applied to it.
        val transport = FakeTransport(
            mapOf(
                "/api/public/init" to INIT_JSON,
                "/api/search/result" to PpcineesFixtures.TULSA_KING_SEARCH_BODY,
            ),
        )

        val candidates = client(transport).searchAll("Tulsa King")

        assertEquals(
            listOf(
                PpcineesFixtures.TULSA_KING_SEASON_ID,
                PpcineesFixtures.TULSA_KING_SEASON_1_ID,
                PpcineesFixtures.TULSA_KING_SEASON_3_ID,
                PpcineesFixtures.TULSA_KING_SEASON_2_ID,
            ),
            candidates.map { it.id },
        )
        // ONE request, still `kw`+`pn` only.
        assertEquals(listOf("kw=Tulsa+King&pn=1"), transport.calls.filter { it.url.endsWith("/api/search/result") }.map { it.body })
    }

    @Test
    fun `searchAll on a blank title or a dead portal answers nothing`() = runTest {
        val transport = FakeTransport(
            mapOf(
                "/api/public/init" to INIT_JSON,
                "/api/search/result" to PpcineesFixtures.TULSA_KING_SEARCH_BODY,
            ),
        )

        assertEquals(emptyList(), client(transport).searchAll("   "))
        // A dead portal and a title that does not exist are the same "nothing to play".
        assertEquals(
            emptyList(),
            PpcineesVodClient(
                send = { _, _, _ -> throw IllegalStateException("sin red") },
                decrypt = DECODE,
                nowMs = { NOW_MS },
                deviceId = { DEVICE_ID },
            ).searchAll("Tulsa King"),
        )
    }

    @Test
    fun `a search with no reasonable match resolves to nothing`() = runTest {
        val transport = FakeTransport(
            mapOf(
                "/api/public/init" to INIT_JSON,
                "/api/search/result" to PpcineesFixtures.SEARCH_RESULT_BODY,
            ),
        )

        assertNull(client(transport).search("Interestelar", 2014))
    }

    @Test
    fun `a failing transport is a missing answer, never a crash`() = runTest {
        var attempts = 0
        val client = PpcineesVodClient(
            send = { _, _, _ ->
                attempts++
                throw IllegalStateException("sin red")
            },
            decrypt = DECODE,
            nowMs = { NOW_MS },
            deviceId = { DEVICE_ID },
        )

        assertNull(client.search("Camino hacia el terror", 2003))
        assertNull(client.resolve(PpcineesFixtures.SEARCH_RESULT_ID))
        // The init is attempted once per client, not once per call: a dead portal is not hammered.
        assertEquals(1, attempts)
    }

    @Test
    fun `a search the published base cannot answer retries once on the baked base`() = runTest {
        // The portal publishes api_url2, but that host can answer `error1` to search
        // (surfclick.vd7au6.com, Dec 2026) while the baked base serves every call.
        val searchOn = mutableMapOf<String, Int>()
        val client = PpcineesVodClient(
            send = { url, _, _ ->
                val host = url.substringAfter("https://").substringBefore('/')
                if (url.endsWith("/api/search/result")) searchOn[host] = (searchOn[host] ?: 0) + 1
                when {
                    url.endsWith("/api/public/init") -> INIT_JSON_WITH_CDN_BASE
                    host == "surfclick.vd7au6.com" -> "error1"
                    else -> PpcineesFixtures.SEARCH_RESULT_BODY
                }
            },
            decrypt = DECODE,
            nowMs = { NOW_MS },
            deviceId = { DEVICE_ID },
        )

        val item = client.search("Camino hacia el terror", 2003)

        assertEquals(PpcineesFixtures.SEARCH_RESULT_ID, item?.id)
        // One retry on the baked base, not a loop.
        assertEquals(
            1,
            searchOn[PpcineesProtocol.BASE_URL.substringAfter("https://").substringBefore('/')],
        )
    }

    private fun client(transport: FakeTransport) = PpcineesVodClient(
        send = transport::send,
        decrypt = DECODE,
        nowMs = { NOW_MS },
        deviceId = { DEVICE_ID },
    )

    /**
     * The transport seam: a `Map` of path suffix → body, plus the exact requests made. It answers
     * the captured bodies verbatim and the init with a plaintext answer, which [DECODE] passes
     * through (the init body cannot be re-encrypted here: this client only decrypts).
     */
    private class FakeTransport(private val answers: Map<String, String>) {
        data class Call(val url: String, val headers: Map<String, String>, val body: String)

        val calls = mutableListOf<Call>()

        suspend fun send(url: String, headers: Map<String, String>, body: String): String {
            calls += Call(url, headers, body)
            val match = answers.entries.firstOrNull { url.endsWith(it.key) } ?: error("sin respuesta para $url")
            return match.value
        }
    }

    private companion object {
        const val DEVICE_ID = "5e4b9bf89adc7600"
        const val NOW_MS = 1796240724291L
        const val TOKEN = "tok-1"

        const val INIT_JSON =
            """{"code":10000,"message":"exito","result":{"user_info":{"token":"tok-1"},"sys_conf":{"api_url2":""}}}"""

        const val INIT_JSON_WITH_CDN_BASE =
            """{"code":10000,"message":"exito","result":{"user_info":{"token":"tok-1"},"sys_conf":{"api_url2":"https://surfclick.vd7au6.com"}}}"""

        /** Plain text passes through; everything else is the real envelope (the captured bodies). */
        val DECODE: (String) -> String = { body -> if (body.startsWith("{")) body else PpcineesEnvelope.decrypt(body) }
    }
}
