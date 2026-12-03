package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Standard MD5, because the signs need the real thing and the only MD5 in this module is the
 * TWEAKED one Magis live uses (`magis/TweakedMd5`, which changes round 1's schedule and four K
 * constants). RFC 1321's own vectors, plus the multi-block and non-ASCII cases, pin that this
 * implementation is textbook MD5 and not a copy of the tweaked one.
 */
class PpcineesMd5Test {

    @Test
    fun `matches the RFC 1321 test vectors`() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", PpcineesMd5.hexDigest(""))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", PpcineesMd5.hexDigest("abc"))
        assertEquals("f96b697d7cb7938d525a2f31aaf161d0", PpcineesMd5.hexDigest("message digest"))
        assertEquals(
            "9e107d9d372bb6826bd81d3542a419d6",
            PpcineesMd5.hexDigest("The quick brown fox jumps over the lazy dog"),
        )
        assertEquals(
            "e4d909c290d0fb1ca068ffaddf22cbd0",
            PpcineesMd5.hexDigest("The quick brown fox jumps over the lazy dog."),
        )
    }

    @Test
    fun `matches across the 56 byte padding boundary`() {
        // 80 bytes: MD5 pads at 56 bytes into a block, so this vector crosses the boundary and
        // the length field lands in a second block.
        assertEquals(
            "57edf4a22be3c955ac49da2e2107b67a",
            PpcineesMd5.hexDigest("1234567890".repeat(8)),
        )
    }

    @Test
    fun `hashes utf8 bytes, not chars`() {
        // Spanish titles carry accents, so the signs are over the UTF-8 encoding.
        assertEquals("4a4df8caa8ba182496ddd24128427acc", PpcineesMd5.hexDigest("español ✓ 日本語"))
    }

    @Test
    fun `uppercase hex is the sign form`() {
        assertEquals(
            "900150983CD24FB0D6963F7D28E17F72",
            PpcineesMd5.hexDigest("abc").uppercase(),
        )
    }
}
