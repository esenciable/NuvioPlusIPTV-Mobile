package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The two payload shapes the client has to read, against the captured answers.
 *
 * `search/result` answers `result[]` with `id`, `vod_name`, `vod_year`, `vod_pic`; `vod/info_new`
 * answers `result` with the playable entries under `vod_collection[]`, each one carrying
 * `vod_url` and `is_p2p`. Both are read from the DECRYPTED text, so no network is involved.
 */
class PpcineesParserTest {

    @Test
    fun `parses the captured search into its three items`() {
        val json = PpcineesEnvelope.decrypt(PpcineesFixtures.SEARCH_RESULT_BODY)
        val items = PpcineesParser.parseSearch(json)

        assertEquals(3, items.size)
        // The search is returned in the portal's own relevance order, not ours: the mapping layer
        // (T3) is what picks by name and year, so the parser must not reorder anything.
        assertEquals(
            listOf("2030712594", "1880371151", "843444357"),
            items.map { it.id },
        )
    }

    @Test
    fun `the exact-title item keeps its id, name, year and poster`() {
        val json = PpcineesEnvelope.decrypt(PpcineesFixtures.SEARCH_RESULT_BODY)
        val item = PpcineesParser.parseSearch(json).single { it.name == PpcineesFixtures.SEARCH_RESULT_NAME }

        assertEquals(PpcineesFixtures.SEARCH_RESULT_ID, item.id)
        assertEquals(PpcineesFixtures.SEARCH_RESULT_YEAR, item.year)
        assertEquals(PpcineesFixtures.SEARCH_RESULT_PIC, item.pic)
    }

    @Test
    fun `parses the captured info_new into its vod_url and p2p flag`() {
        val json = PpcineesEnvelope.decrypt(PpcineesFixtures.INFO_NEW_BODY)
        val source = PpcineesParser.parseInfo(json)?.sources?.single()

        assertEquals(PpcineesFixtures.INFO_NEW_URL, source?.url)
        assertEquals(true, source?.isP2p)
    }

    @Test
    fun `an entry without a url parses to null`() {
        // `vod_url` empty or absent is a real shape (an entry the portal lists but does not
        // serve). Handing back a source with an empty url would make the player fail later with
        // an opaque error instead of simply moving on to the next source.
        assertNull(PpcineesParser.parseSource("""{"id":1,"vod_url":"","is_p2p":1}"""))
        assertNull(PpcineesParser.parseSource("""{"id":1,"is_p2p":1}"""))
        assertNull(PpcineesParser.parseSource("""{"id":1,"vod_url":"   ","is_p2p":0}"""))
    }

    @Test
    fun `an entry with a url parses to a source and reads is_p2p as a flag`() {
        assertEquals(
            PpcineesVodSource("http://host/vod/1/a/index5.m3u8", isP2p = true),
            PpcineesParser.parseSource("""{"id":1,"vod_url":"http://host/vod/1/a/index5.m3u8","is_p2p":1}"""),
        )
        // `is_p2p` is an int on the wire; anything but 1 is "not p2p".
        assertEquals(
            PpcineesVodSource("http://host/vod/1/a/index5.m3u8", isP2p = false),
            PpcineesParser.parseSource("""{"id":1,"vod_url":"http://host/vod/1/a/index5.m3u8","is_p2p":0}"""),
        )
    }

    @Test
    fun `an episode entry carries its number in title and collection`() {
        // The portal numbers a series episode twice: `title` is the number as text ("7") and
        // `collection` is the same number as an int. The selection reads both.
        val entry = PpcineesParser.parseSource(
            """{"id":1,"title":"7","collection":7,"vod_url":"http://host/vod/1/a/index5.m3u8","is_p2p":1}""",
        )

        assertEquals("7", entry?.title)
        assertEquals(7, entry?.collection)
    }

    @Test
    fun `a movie entry without a number keeps the defaults`() {
        // A film's collection has ONE entry and the number means nothing, so an answer without
        // `title`/`collection` still parses — `title` empty and `collection` null.
        val entry = PpcineesParser.parseSource(
            """{"id":1,"vod_url":"http://host/vod/1/a/index5.m3u8","is_p2p":0}""",
        )

        assertEquals("", entry?.title)
        assertNull(entry?.collection)
    }

    @Test
    fun `the captured season lists its episodes by number`() {
        val entries = PpcineesParser.parseInfo(PpcineesFixtures.TULSA_KING_S4_INFO_BODY)?.sources.orEmpty()

        assertEquals((1..PpcineesFixtures.TULSA_KING_EPISODE_COUNT).toList(), entries.map { it.collection })
        assertEquals((1..PpcineesFixtures.TULSA_KING_EPISODE_COUNT).map(Int::toString), entries.map { it.title })
    }

    @Test
    fun `info_new skips the url-less entries instead of failing the whole call`() {
        val json = """
            {"code":10000,"message":"exito","result":{"vod_name":"X","vod_collection":[
              {"id":1,"vod_url":"","is_p2p":1},
              {"id":2,"vod_url":"http://host/vod/1/b/index5.m3u8","is_p2p":0}
            ]}}
        """.trimIndent()

        val info = PpcineesParser.parseInfo(json)

        assertEquals("X", info?.name)
        assertEquals(listOf("http://host/vod/1/b/index5.m3u8"), info?.sources?.map { it.url })
    }

    @Test
    fun `a response without result parses to nothing`() {
        // `system err-or` answers arrive as a plain string body, not as this JSON: the code is
        // never 10000 and there is no `result` to read.
        assertTrue(PpcineesParser.parseSearch("""{"code":0,"message":"error"}""").isEmpty())
        assertNull(PpcineesParser.parseInfo("""{"code":0,"message":"error"}"""))
        assertNull(PpcineesParser.parseInfo("no es json"))
        assertTrue(PpcineesParser.parseSearch("no es json").isEmpty())
    }
}
