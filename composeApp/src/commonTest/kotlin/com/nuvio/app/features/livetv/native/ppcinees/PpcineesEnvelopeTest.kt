package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The response envelope, proven against bodies the SERVER produced: base64 of
 * AES-128-CBC/PKCS5(`0123456789123456`, `2015030120123456`) over the JSON text.
 *
 * A self-made round trip would only prove the client agrees with itself, which is exactly the
 * bug this test exists to catch (a wrong IV or a wrong padding rule still round-trips).
 */
class PpcineesEnvelopeTest {

    @Test
    fun `decrypts the captured info_new body into its json`() {
        val json = PpcineesEnvelope.decrypt(PpcineesFixtures.INFO_NEW_BODY)

        assertTrue(json.trimStart().startsWith("{"), "the plaintext is the JSON object itself")
        assertTrue(json.contains("\"code\": 10000"), "the server's code survives decryption")
        assertTrue(json.contains("Camino hacia el terror"), "the catalogue data survives decryption")
    }

    @Test
    fun `the decrypted info_new exposes the vod_url and the p2p flag`() {
        val json = PpcineesEnvelope.decrypt(PpcineesFixtures.INFO_NEW_BODY)
        val info = PpcineesParser.parseInfo(json)

        assertEquals("Camino hacia el terror", info?.name)
        assertEquals(listOf(PpcineesFixtures.INFO_NEW_URL), info?.sources?.map { it.url })
        assertEquals(listOf(true), info?.sources?.map { it.isP2p })
    }

    @Test
    fun `decrypts the captured search body`() {
        val json = PpcineesEnvelope.decrypt(PpcineesFixtures.SEARCH_RESULT_BODY)

        assertTrue(json.contains("\"code\": 10000"), "the server's code survives decryption")
        assertEquals(3, PpcineesParser.parseSearch(json).size)
    }

    @Test
    fun `tolerates the whitespace and padding the wire sometimes carries`() {
        // The server bodies arrive on one line, but a body read as a chunked response can carry
        // line breaks; base64 padding is sometimes stripped. Both must still decrypt.
        val body = PpcineesFixtures.INFO_NEW_BODY
        val withBreaks = body.chunked(60).joinToString("\n")
        assertEquals(PpcineesEnvelope.decrypt(body), PpcineesEnvelope.decrypt(withBreaks))
        assertEquals(PpcineesEnvelope.decrypt(body), PpcineesEnvelope.decrypt(body.trimEnd('=')))
    }

    @Test
    fun `rejects a body that is not a whole number of AES blocks`() {
        // 3 bytes of ciphertext can never be AES-128: failing loudly beats returning garbage
        // that a parser would then read as an empty catalogue.
        assertFailsWith<IllegalArgumentException> { PpcineesEnvelope.decrypt("QUJD") }
    }

    @Test
    fun `rejects an empty body`() {
        assertFailsWith<IllegalArgumentException> { PpcineesEnvelope.decrypt("") }
    }
}
