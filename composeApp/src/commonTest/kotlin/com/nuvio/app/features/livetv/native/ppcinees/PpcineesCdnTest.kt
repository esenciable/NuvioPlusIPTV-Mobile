package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The second gate (S3): every media request to the PPCinees CDN is 403 unless it carries
 * `?wsSecret=<md5>&wsTime=<hex(unix_seconds)>` and `User-Agent: Mozi`, and the master playlist
 * hands out its segments RELATIVE and unsigned, so the app has to sign each request as the player
 * makes it. This is the pure URL rewrite that the Android `ResolvingDataSource` calls per `open`.
 *
 * The pinned vectors are the two requests captured from the SDK's own outbound bytes
 * (`odd/scratch/ppcinees-frida/ALGORITHM.md` §3); the signing formula itself is pinned by
 * `PpcineesProtocolTest`, so what is proven here is the URL surgery around it.
 */
class PpcineesCdnTest {

    @Test
    fun `signs a segment that already carries a query`() {
        // The real segment line from the master: `0000.ts?sz=1616612&m8=…` — its existing query has
        // to survive and the token has to be APPENDED with `&`, never `?`.
        assertEquals(
            "$SEGMENT?sz=1&m8=2&wsSecret=1b7e7b48ddcae2e80e0f45c7881e9b8f&wsTime=6b107cac",
            PpcineesCdn.signedUrl("$SEGMENT?sz=1&m8=2", CAPTURED_SECOND),
        )
    }

    @Test
    fun `signs a segment that carries no query`() {
        assertEquals(
            "$SEGMENT?wsSecret=1b7e7b48ddcae2e80e0f45c7881e9b8f&wsTime=6b107cac",
            PpcineesCdn.signedUrl(SEGMENT, CAPTURED_SECOND),
        )
    }

    @Test
    fun `signs the master playlist with the path the server sees`() {
        // "The playlist itself is signed the same way": the token is over the pathname only, so the
        // master gets the same treatment as a segment or a key.
        val master = "http://79d0c.j5t2n.com/vod/1/2024/03/06/67287d7daf3d/index5.m3u8"
        val path = "/vod/1/2024/03/06/67287d7daf3d/index5.m3u8"

        assertEquals(
            "$master?${PpcineesProtocol.cdnToken(path, CAPTURED_SECOND)}",
            PpcineesCdn.signedUrl(master, CAPTURED_SECOND),
        )
    }

    @Test
    fun `a url on another host is left exactly as it was`() {
        // Foreign hosts must not gain params: an addon URL with a signed querystring of its own
        // would be rejected the moment a stray `wsTime` showed up in it.
        assertEquals(FOREIGN, PpcineesCdn.signedUrl(FOREIGN, CAPTURED_SECOND))
        // The portal's API host is NOT the CDN: only media on the CDN hosts is gated.
        assertEquals(
            "https://movievn.z3azky.com/api/search/result",
            PpcineesCdn.signedUrl("https://movievn.z3azky.com/api/search/result", CAPTURED_SECOND),
        )
    }

    @Test
    fun `anything that is not http is left exactly as it was`() {
        listOf("file:///sdcard/pelicula.mkv", "data:text/plain,hola", "no-es-una-url", "").forEach { url ->
            assertEquals(url, PpcineesCdn.signedUrl(url, CAPTURED_SECOND))
            assertFalse(PpcineesCdn.isCdnUrl(url), "$url is not a CDN url")
        }
    }

    @Test
    fun `the same second signs to the same bytes`() {
        // ExoPlayer opens the same spec more than once (seek, retry, buffered re-open); a rewrite
        // that stacked a second pair of params would grow the URL on every attempt.
        val once = PpcineesCdn.signedUrl("$SEGMENT?sz=1", CAPTURED_SECOND)

        assertEquals(once, PpcineesCdn.signedUrl(once, CAPTURED_SECOND))
    }

    @Test
    fun `a stale token is replaced, never stacked`() {
        // A second pass one second later has to answer a token the CDN accepts — the fresh one.
        val stale = PpcineesCdn.signedUrl(SEGMENT, CAPTURED_SECOND - 1)
        val fresh = PpcineesCdn.signedUrl(stale, CAPTURED_SECOND)

        assertEquals(
            "$SEGMENT?wsSecret=1b7e7b48ddcae2e80e0f45c7881e9b8f&wsTime=6b107cac",
            fresh,
        )
        assertEquals(1, Regex("wsSecret=").findAll(fresh).count(), "exactly one token pair")
        assertEquals(1, Regex("wsTime=").findAll(fresh).count(), "exactly one token pair")
    }

    @Test
    fun `recognises the cdn hosts the portal answers with`() {
        assertTrue(PpcineesCdn.isCdnUrl(SEGMENT))
        assertTrue(PpcineesCdn.isCdnUrl("https://79d0c.j5t2n.com/img/vod_pic/20231102/c17177919bf4.jpg"))
        assertTrue(PpcineesCdn.isCdnUrl("http://k7x2a.j5t2n.com/vod/9/2025/01/01/aa/index5.m3u8"))
        assertFalse(PpcineesCdn.isCdnUrl(FOREIGN))
        // A lookalike suffix is a different host, not a subdomain of the CDN.
        assertFalse(PpcineesCdn.isCdnUrl("http://79d0c.j5t2n.com.evil.example/vod/a/0000.ts"))
    }

    private companion object {
        /** `wsTime` of the captured segment request: unix seconds 0x6b107cac. */
        const val CAPTURED_SECOND = 0x6b107cacL

        const val SEGMENT = "http://79d0c.j5t2n.com/vod/1/2026/09/21/e3fcc321252d/0010.ts"

        const val FOREIGN = "https://cdn.example.com/vod/1/a/0000.ts?sz=1&m8=2"
    }
}
