package com.nuvio.app.features.livetv.native.ppcinees

/**
 * Textbook MD5 (RFC 1321), in Kotlin, because every call of this protocol is signed with it and
 * the only MD5 in this module is Magis live's *modified* one (`magis/TweakedMd5`, which changes
 * round 1's message schedule and four K constants — its digests are not MD5 digests).
 *
 * Same struct as the tweaked version: little-endian words, MD5's IV, the standard F/G/H/I and
 * rotation tables, then feed-forward. `PpcineesMd5Test` pins it against RFC 1321's vectors, so a
 * copy-paste accident from the tweaked file cannot pass unnoticed.
 */
internal object PpcineesMd5 {

    private val K = intArrayOf(
        -0x28955b88, -0x173848aa, 0x242070db, -0x3e423112,
        -0x0a83f051, 0x4787c62a, -0x57cfb9ed, -0x02b96aff,
        0x698098d8, -0x74bb0851, -0x0000a44f, -0x76a32842,
        0x6b901122, -0x02678e6d, -0x5986bc72, 0x49b40821,
        -0x09e1da9e, -0x3fbf4cc0, 0x265e5a51, -0x16493856,
        -0x29d0efa3, 0x02441453, -0x275e197f, -0x182c0438,
        0x21e1cde6, -0x3cc8f82a, -0x0b2af279, 0x455a14ed,
        -0x561c16fb, -0x03105c08, 0x676f02d9, -0x72d5b376,
        -0x0005c6be, -0x788e097f, 0x6d9d6122, -0x021ac7f4,
        -0x5b4115bc, 0x4bdecfa9, -0x0944b4a0, -0x41404390,
        0x289b7ec6, -0x155ed806, -0x2b10cf7b, 0x04881d05,
        -0x262b2fc7, -0x1924661b, 0x1fa27cf8, -0x3b53a99b,
        -0x0bd6ddbc, 0x432aff97, -0x546bdc59, -0x036c5fc7,
        0x655b59c3, -0x70f3336e, -0x00100b83, -0x7a7ba22f,
        0x6fa87e4f, -0x01d31920, -0x5cfebcec, 0x4e0811a1,
        -0x08ac817e, -0x42c50dcb, 0x2ad7d2bb, -0x14792c6f,
    )

    private val S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )

    /** The message index each of the 64 steps reads: MD5's own `g` function. */
    private val G = IntArray(64) { i ->
        when {
            i < 16 -> i
            i < 32 -> (5 * i + 1) % 16
            i < 48 -> (3 * i + 5) % 16
            else -> (7 * i) % 16
        }
    }

    /** Lowercase hex of `MD5(data)` — the form `wsSecret` and the device seed are built from. */
    fun hexDigest(data: ByteArray): String {
        // MD5's IV: 67452301 efcdab89 98badcfe 10325476, read little-endian.
        val state = intArrayOf(0x67452301, -0x10325477, -0x67452302, 0x10325476)

        val blocks = (data.size + 8) / 64 + 1
        val padded = ByteArray(blocks * 64)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        val bits = data.size.toLong() * 8
        for (i in 0 until 8) {
            padded[padded.size - 8 + i] = ((bits ushr (i * 8)) and 0xff).toByte()
        }

        var offset = 0
        while (offset < padded.size) {
            compress(state, padded, offset)
            offset += 64
        }

        val hex = StringBuilder(32)
        state.forEach { word ->
            for (i in 0 until 4) {
                val byte = (word ushr (i * 8)) and 0xff
                hex.append(HEX[byte ushr 4]).append(HEX[byte and 0x0f])
            }
        }
        return hex.toString()
    }

    /** Lowercase hex of `MD5(text)` over its UTF-8 bytes: the signs hash UTF-8, not chars. */
    fun hexDigest(text: String): String = hexDigest(text.toByteArray(Charsets.UTF_8))

    private fun compress(state: IntArray, block: ByteArray, offset: Int) {
        val m = IntArray(16) { j ->
            val p = offset + j * 4
            (block[p].toInt() and 0xff) or
                ((block[p + 1].toInt() and 0xff) shl 8) or
                ((block[p + 2].toInt() and 0xff) shl 16) or
                ((block[p + 3].toInt() and 0xff) shl 24)
        }
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        for (i in 0 until 64) {
            val f = when {
                i < 16 -> (b and c) or (b.inv() and d)
                i < 32 -> (d and b) or (d.inv() and c)
                i < 48 -> b xor c xor d
                else -> c xor (b or d.inv())
            }
            val sum = f + a + K[i] + m[G[i]]
            a = d
            d = c
            c = b
            b += rotateLeft(sum, S[i])
        }
        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
    }

    private fun rotateLeft(value: Int, bits: Int) = (value shl bits) or (value ushr (32 - bits))

    private const val HEX = "0123456789abcdef"
}
