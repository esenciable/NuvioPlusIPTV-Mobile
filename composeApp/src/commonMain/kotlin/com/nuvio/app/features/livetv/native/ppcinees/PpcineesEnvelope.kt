package com.nuvio.app.features.livetv.native.ppcinees

import com.nuvio.app.features.livetv.native.magis.MagisBase64

/**
 * The answer envelope: `base64(AES-128-CBC/PKCS5(json))` with the protocol's fixed key and IV.
 *
 * The base64 codec is the module's own (`magis/MagisBase64`): it already exists in `commonMain`
 * precisely because `java.util.Base64` is JVM-only and `android.util.Base64` is a stub in unit
 * tests, so a second copy here would only be a second thing to get wrong.
 *
 * Nothing logs the body or the plaintext: the payload is catalogue data, but the envelope is also
 * where the session token would appear if a future call returned one.
 */
internal object PpcineesEnvelope {

    /** The JSON text inside [body]; throws [IllegalArgumentException] when it is not an envelope. */
    fun decrypt(body: String): String {
        val clean = body.filterNot { it == '\n' || it == '\r' || it == ' ' || it == '\t' }.trimEnd('=')
        require(clean.isNotEmpty()) { "empty PPCinees body" }
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        val ciphertext = MagisBase64.decode(padded)
        val plain = PpcineesAes.decryptCbc(
            key = PpcineesProtocol.AES_KEY.encodeToByteArray(),
            iv = PpcineesProtocol.AES_IV.encodeToByteArray(),
            ciphertext = ciphertext,
        )
        return String(unpadPkcs5(plain), Charsets.UTF_8)
    }

    /** PKCS#5/PKCS#7 unpadding: the last byte is the pad length, 1..16, all of them equal. */
    private fun unpadPkcs5(data: ByteArray): ByteArray {
        val pad = data.last().toInt() and 0xff
        require(pad in 1..PpcineesAes.BLOCK_SIZE) { "invalid PKCS5 padding: $pad" }
        require(data.size >= pad) { "invalid PKCS5 padding: $pad > ${data.size}" }
        for (i in data.size - pad until data.size) {
            require((data[i].toInt() and 0xff) == pad) { "invalid PKCS5 padding byte" }
        }
        return data.copyOf(data.size - pad)
    }
}
