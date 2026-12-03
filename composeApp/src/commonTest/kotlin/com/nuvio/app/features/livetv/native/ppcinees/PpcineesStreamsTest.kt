package com.nuvio.app.features.livetv.native.ppcinees

import com.nuvio.app.features.livetv.native.magis.MagisTitleInfo
import com.nuvio.app.features.livetv.native.magis.MagisTitleLookup
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The whole flow of the built-in PPCinees/DramaGo catalogue, driven by the captured bodies through
 * an injected transport and an injected title lookup: no socket, no TMDB, no live portal.
 *
 * Two owner-reported bugs hang on this file:
 *
 *  - WRONG FILM: `tt37287335` (Obsesión 2026) played something else, because the localized search
 *    answers near-matches and the old score accepted them. Now the exact title + exact year decide,
 *    the original title is walked after the localized one, and if neither is the film the source
 *    answers nothing.
 *  - NO SERIES: the source only accepted `type == "movie"`. Now `tv`/`series` with season and
 *    episode search the "<Serie> - Temporada N" entry, ask ITS `info_new` and pick the episode by
 *    its number; an episode the season does not have answers nothing — never episode 1, never
 *    another season.
 */
class PpcineesStreamsTest {

    private class FakeTitleLookup(
        private val info: MagisTitleInfo? = MagisTitleInfo(
            title = "Camino hacia el terror",
            originalTitle = "Wrong Turn",
            year = 2003,
        ),
    ) : MagisTitleLookup {
        /** Every lookup as `id to isSeries`, so a test can prove a series is asked as a series. */
        val lookups = mutableListOf<Pair<String, Boolean>>()

        override suspend fun lookup(id: String, isSeries: Boolean): MagisTitleInfo? {
            lookups += id to isSeries
            return info
        }
    }

    /**
     * The transport: one answer per path suffix, or — when a test needs it — one answer per BODY,
     * which is the only thing that tells `kw=Obsesión` from `kw=Obsession` or `vod_id=…` apart on
     * the same path.
     */
    private class FakeTransport(
        private val answers: Map<String, String> = mapOf(
            "/api/public/init" to INIT_JSON,
            "/api/search/result" to PpcineesFixtures.SEARCH_RESULT_BODY,
            "/api/vod/info_new" to PpcineesFixtures.INFO_NEW_BODY,
        ),
        private val byBody: (String) -> String? = { null },
    ) {
        data class Call(val url: String, val body: String)

        val calls = mutableListOf<Call>()

        suspend fun send(url: String, headers: Map<String, String>, body: String): String {
            calls += Call(url, body)
            return byBody(body)
                ?: answers.entries.firstOrNull { url.endsWith(it.key) }?.value
                ?: error("sin respuesta para $url")
        }

        fun searchBodies(): List<String> =
            calls.filter { it.url.endsWith("/api/search/result") }.map { it.body }

        fun infoBodies(): List<String> =
            calls.filter { it.url.endsWith("/api/vod/info_new") }.map { it.body }
    }

    private fun client(transport: FakeTransport) = PpcineesVodClient(
        send = transport::send,
        decrypt = DECODE,
        nowMs = { NOW_MS },
        deviceId = { DEVICE_ID },
    )

    private fun resolver(
        transport: FakeTransport,
        lookup: FakeTitleLookup = FakeTitleLookup(),
    ) = PpcineesVodResolver(client(transport), lookup)

    // ------------------------------------------------------------------ movie (unchanged behaviour)

    @Test
    fun `a movie resolves into one stream the CDN will accept`() = runTest {
        val transport = FakeTransport()

        val streams = resolver(transport)
            .sources(type = "movie", videoId = "9358", season = null, episode = null)
            .single()
            .load()
            .streams

        assertEquals(1, streams.size)
        assertEquals(PpcineesFixtures.INFO_NEW_URL, streams.single().url)
        // The CDN rejects anything but this agent, and the stream carries it so the playlist's own
        // first request travels with it (the per-segment signature is the player's rewriter).
        assertEquals("Mozi", streams.single().behaviorHints.proxyHeaders?.request?.get("User-Agent"))
        // The localized title is searched first and it matches, so the original is not asked for.
        assertEquals(listOf("kw=Camino+hacia+el+terror&pn=1"), transport.searchBodies())
        assertEquals(
            listOf("vod_id=${PpcineesFixtures.SEARCH_RESULT_ID}"),
            transport.infoBodies().map { it.substringBefore('&') },
        )
    }

    @Test
    fun `the real Obsession case resolves to the film the original title names`() = runTest {
        // tt37287335 = Obsesión (2026). The localized keyword answers near-matches only, so the
        // original one is what finds the film; asking info_new for 1546596398 is the whole fix.
        val transport = FakeTransport(
            answers = mapOf("/api/public/init" to INIT_JSON),
            byBody = { body ->
                when {
                    body.startsWith("kw=Obsession") -> PpcineesFixtures.OBSESSION_SEARCH_BODY
                    body.startsWith("kw=Obsesi") -> PpcineesFixtures.OBSESION_SEARCH_BODY
                    body.startsWith("vod_id=") -> PpcineesFixtures.INFO_NEW_BODY
                    else -> null
                }
            },
        )
        val lookup = FakeTitleLookup(MagisTitleInfo("Obsesión", "Obsession", 2026))

        val streams = resolver(transport, lookup)
            .sources(type = "movie", videoId = "tt37287335", season = null, episode = null)
            .single()
            .load()
            .streams

        assertEquals(1, streams.size)
        // The localized pass comes back empty and the original one goes out, in that order.
        assertEquals(
            listOf("kw=Obsesi%C3%B3n&pn=1", "kw=Obsession&pn=1"),
            transport.searchBodies(),
        )
        // …and the id it resolves is the film's, not "Prohibida Obsesión - Temporada 1" (2026).
        assertEquals(
            listOf("vod_id=${PpcineesFixtures.OBSESSION_ID}"),
            transport.infoBodies().map { it.substringBefore('&') },
        )
        assertEquals(listOf("tt37287335" to false), lookup.lookups)
    }

    @Test
    fun `a title the portal does not have resolves to nothing`() = runTest {
        val transport = FakeTransport()
        val lookup = FakeTitleLookup(MagisTitleInfo("El orfanato", "The Orphanage", 2007))

        val sources = resolver(transport, lookup)
            .sources(type = "movie", videoId = "6537", season = null, episode = null)

        assertTrue(sources.single().load().streams.isEmpty())
        assertTrue(transport.infoBodies().isEmpty(), "nothing to resolve means no info_new call")
    }

    // ------------------------------------------------------------------------------- series

    @Test
    fun `Tulsa King season 4 episode 7 resolves to that season entry and that episode`() = runTest {
        val transport = seriesTransport()
        val lookup = FakeTitleLookup(MagisTitleInfo("Tulsa King", "Tulsa King", 2026))

        val streams = resolver(transport, lookup)
            .sources(type = "tv", videoId = "1399", season = 4, episode = 7)
            .single()
            .load()
            .streams

        assertEquals(1, streams.size)
        assertEquals(PpcineesFixtures.TULSA_KING_EPISODE_7_URL, streams.single().url)
        assertEquals("Mozi", streams.single().behaviorHints.proxyHeaders?.request?.get("User-Agent"))
        // A series is looked up as a series (TMDB `tv`, not `movie`).
        assertEquals(listOf("1399" to true), lookup.lookups)
        // The season is the one its own name announces, and the ONE search the answer needs is the
        // series title: the season number is what the answer is read for.
        assertEquals(listOf("kw=Tulsa+King&pn=1"), transport.searchBodies())
        assertEquals(
            listOf("vod_id=${PpcineesFixtures.TULSA_KING_SEASON_ID}"),
            transport.infoBodies().map { it.substringBefore('&') },
        )
    }

    @Test
    fun `a series asked as series also resolves`() = runTest {
        val streams = resolver(seriesTransport(), FakeTitleLookup(MagisTitleInfo("Tulsa King", "Tulsa King", 2026)))
            .sources(type = "series", videoId = "1399", season = 4, episode = 7)
            .single()
            .load()
            .streams

        assertEquals(PpcineesFixtures.TULSA_KING_EPISODE_7_URL, streams.single().url)
    }

    @Test
    fun `an episode the season does not have resolves to nothing, never the first one`() = runTest {
        val transport = seriesTransport()

        val sources = resolver(transport, FakeTitleLookup(MagisTitleInfo("Tulsa King", "Tulsa King", 2026)))
            .sources(type = "tv", videoId = "1399", season = 4, episode = 99)

        assertTrue(sources.single().load().streams.isEmpty())
        // The season WAS found (one info_new call) and the answer simply has no episode 99: the
        // source must not fall back to episode 1.
        assertEquals(
            listOf("vod_id=${PpcineesFixtures.TULSA_KING_SEASON_ID}"),
            transport.infoBodies().map { it.substringBefore('&') },
        )
    }

    @Test
    fun `a season the portal does not list resolves to nothing`() = runTest {
        val transport = seriesTransport()

        val sources = resolver(transport, FakeTitleLookup(MagisTitleInfo("Tulsa King", "Tulsa King", 2026)))
            .sources(type = "tv", videoId = "1399", season = 5, episode = 1)

        assertTrue(sources.single().load().streams.isEmpty())
        assertTrue(transport.infoBodies().isEmpty(), "nothing to resolve means no info_new call")
    }

    @Test
    fun `a series without season and episode costs no call`() = runTest {
        val transport = FakeTransport()
        val lookup = FakeTitleLookup()
        val resolver = resolver(transport, lookup)

        assertTrue(resolver.sources("tv", "1399", season = null, episode = null).isEmpty())
        assertTrue(resolver.sources("tv", "1399", season = 4, episode = null).isEmpty())
        assertTrue(resolver.sources("tv", "1399", season = null, episode = 7).isEmpty())
        assertTrue(transport.calls.isEmpty(), "a series with no episode to pick costs no portal call")
        assertTrue(lookup.lookups.isEmpty(), "…and no TMDB lookup either")
    }

    @Test
    fun `a season entry whose name announces no season is not guessed`() = runTest {
        // The portal sometimes lists a title with no " - Temporada N", which is what the captured
        // seasons 1-3 of Tulsa King look like: with only ONE year per series from TMDB, season 4
        // cannot be corroborated, so answering nothing is the honest answer.
        val transport = seriesTransport(
            searchBody = """
                {"code":10000,"message":"exito","result":[
                  {"id":1252273993,"vod_name":"Tulsa King","vod_pic":"","type_pid":2,"vod_year":"2022"}
                ]}
            """.trimIndent(),
        )

        val sources = resolver(transport, FakeTitleLookup(MagisTitleInfo("Tulsa King", "Tulsa King", 2026)))
            .sources(type = "tv", videoId = "1399", season = 4, episode = 7)

        assertTrue(sources.single().load().streams.isEmpty())
        assertTrue(transport.infoBodies().isEmpty())
    }

    private fun seriesTransport(
        searchBody: String = PpcineesFixtures.TULSA_KING_SEARCH_BODY,
        infoBody: String = PpcineesFixtures.TULSA_KING_S4_INFO_BODY,
    ) = FakeTransport(
        answers = mapOf("/api/public/init" to INIT_JSON),
        byBody = { body ->
            when {
                body.startsWith("kw=") -> searchBody
                body.startsWith("vod_id=") -> infoBody
                else -> null
            }
        },
    )

    // --------------------------------------------------------------------------- always the same

    @Test
    fun `an id that is not a catalogue id costs no call`() = runTest {
        val transport = FakeTransport()
        val lookup = FakeTitleLookup()
        val resolver = resolver(transport, lookup)

        assertTrue(resolver.sources("movie", "live:magis:code1", season = null, episode = null).isEmpty())
        assertTrue(resolver.sources("movie", "", season = null, episode = null).isEmpty())
        assertTrue(resolver.sources("channel", "9358", season = null, episode = null).isEmpty())
        assertTrue(transport.calls.isEmpty())
        assertTrue(lookup.lookups.isEmpty())
    }

    @Test
    fun `a dead portal is an empty group, never a throw`() = runTest {
        val resolver = PpcineesVodResolver(
            PpcineesVodClient(
                send = { _, _, _ -> throw IllegalStateException("sin red") },
                decrypt = DECODE,
                nowMs = { NOW_MS },
                deviceId = { DEVICE_ID },
            ),
            FakeTitleLookup(),
        )

        assertTrue(resolver.sources("movie", "9358", null, null).single().load().streams.isEmpty())
        assertTrue(resolver.sources("tv", "1399", 4, 7).single().load().streams.isEmpty())
    }

    @Test
    fun `a lookup that answers nothing resolves to nothing`() = runTest {
        val transport = FakeTransport()

        val sources = resolver(transport, FakeTitleLookup(info = null))
            .sources(type = "movie", videoId = "9358", season = null, episode = null)

        assertTrue(sources.single().load().streams.isEmpty())
        assertTrue(transport.calls.isEmpty())
    }

    private companion object {
        const val DEVICE_ID = "5e4b9bf89adc7600"
        const val NOW_MS = 1796240724291L

        const val INIT_JSON =
            """{"code":10000,"message":"exito","result":{"user_info":{"token":"tok-1"},"sys_conf":{"api_url2":""}}}"""

        /** Plain text passes through; everything else is the real envelope (the captured bodies). */
        val DECODE: (String) -> String = { body -> if (body.startsWith("{")) body else PpcineesEnvelope.decrypt(body) }
    }
}
