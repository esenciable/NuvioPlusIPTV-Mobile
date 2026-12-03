package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * S3/S4: only the source CDN's own URLs are signed. Everything else goes to the player untouched —
 * byte for byte — because the resolver sits in the shared player path and a single rewritten foreign
 * URL would break another source.
 */
class PpcineesCdnIsolationTest {

    private val second = 0x6b107cacL
    private val base = "http://79d0c.j5t2n.com/vod/a/0000.ts"

    private fun token(path: String) = PpcineesProtocol.cdnToken(path, second)

    @Test
    fun `query is kept and exactly one token pair is appended`() = assertEquals(
        "$base?sz=1616612&m8=abc&${token("/vod/a/0000.ts")}",
        PpcineesCdn.signedUrl("$base?sz=1616612&m8=abc", second),
    )

    @Test
    fun `fragment survives the rewrite`() = assertEquals(
        "$base?${token("/vod/a/0000.ts")}#t=10",
        PpcineesCdn.signedUrl("$base#t=10", second),
    )

    @Test
    fun `port is preserved and the signature uses the path`() = assertEquals(
        "http://79d0c.j5t2n.com:8080/vod/a/0000.ts?${token("/vod/a/0000.ts")}",
        PpcineesCdn.signedUrl("http://79d0c.j5t2n.com:8080/vod/a/0000.ts", second),
    )

    @Test
    fun `a signed url is replaced never stacked`() {
        val stale = PpcineesCdn.signedUrl(base, second - 1)
        assertEquals("$base?${token("/vod/a/0000.ts")}", PpcineesCdn.signedUrl(stale, second))
    }

    @Test
    fun `foreign urls come back byte identical`() {
        listOf(
            "http://evil.com/?u=http://79d0c.j5t2n.com/x.ts",
            "http://79d0c.j5t2n.com.evil.example/vod/a/0000.ts",
            "http://evilj5t2n.com/vod/a/0000.ts",
            "//79d0c.j5t2n.com/vod/a/0000.ts",
            "https://movievn.z3azky.com/api/search/result",
            "https://surfclick.vd7au6.com/api/public/init",
            "http://192.168.1.10:8080/live/u/p/1.m3u8",
            "http://127.0.0.1:34567/stream.mkv",
            "file:///sdcard/pelicula.mkv",
            "data:text/html,<a href=\"http://79d0c.j5t2n.com/x.ts\">",
            "magnet:?xt=urn:btih:abc",
            "rtsp://1.2.3.4:554/x",
            "no-es-una-url",
            "",
        ).forEach { url -> assertEquals(url, PpcineesCdn.signedUrl(url, second), url) }
    }
}
