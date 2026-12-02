package com.nuvio.app.features.livetv.native.magis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The device fingerprint is pure (no Android APIs), so it is testable in `commonTest`.
 *
 * It must be the fingerprint the WORKING web client sends (`createDeviceFingerprint()` in
 * `apps/nuvio-tv-web/js/core/magis/magisSession.js`): the same 20 fields, with the random ones
 * as long as the web's, and built ONCE per device so the mint and the activation describe the
 * same device.
 */
class MagisDeviceTest {

    private val device = MagisDevice(SeededCryptoPort())

    @Test
    fun `two invocations of one device return the SAME fingerprint`() {
        // The web creates the fingerprint once per session and spreads that same dict into
        // `v3/snToken` and `v8/active`; a fingerprint that drifts between the two describes two
        // devices and the portal rejects the handshake.
        assertEquals(device.hardwareFingerprint(), device.hardwareFingerprint())
    }

    @Test
    fun `the fingerprint carries exactly the fields the web client sends`() {
        // Verbatim key list of `createDeviceFingerprint()` in the web session.
        assertEquals(WEB_FINGERPRINT_FIELDS, device.hardwareFingerprint().keys.sorted())
    }

    @Test
    fun `random fields are well-formed and as long as the web's`() {
        val fp = device.hardwareFingerprint()
        // The web: androidId = randomHex(8) chars, cpuId = 16, serialNumber = 16.
        mapOf("androidId" to 8, "cpuId" to 16, "serialNumber" to 16).forEach { (key, length) ->
            val value = fp[key] as String
            assertEquals(length, value.length, "field $key length")
            assertTrue(value.all { it in "0123456789abcdef" }, "field $key is hex")
        }
        listOf("wifiMac", "etheMac", "gatewayMac").forEach { key ->
            val parts = (fp[key] as String).split(":")
            assertEquals(6, parts.size, "field $key has 6 octets")
            parts.forEach { octet ->
                assertEquals(2, octet.length, "octet length in $key")
                assertTrue(octet.all { it in "0123456789abcdef" }, "octet is hex in $key")
            }
        }
    }

    @Test
    fun `two devices do not share a fingerprint`() {
        val a = device.hardwareFingerprint()
        val b = MagisDevice(SeededCryptoPort(start = 7)).hardwareFingerprint()
        // One device per install: the portal hands out one device per fingerprint.
        assertNotEquals(a["androidId"], b["androidId"])
        assertNotEquals(a["serialNumber"], b["serialNumber"])
        assertNotEquals(a["wifiMac"], b["wifiMac"])
        assertNotEquals(a["etheMac"], b["etheMac"])
        assertNotEquals(a["gatewayMac"], b["gatewayMac"])
    }

    internal companion object {
        /** Verbatim from the web client's `createDeviceFingerprint()`. */
        val WEB_FINGERPRINT_FIELDS = listOf(
            "androidId", "board", "brand", "cpuAbi", "cpuId", "device", "diskInfo",
            "display", "etheMac", "fingerprint", "gatewayMac", "hardware", "host",
            "manufacturer", "ramSize", "romSize", "serialNumber", "tags", "verId",
            "wifiMac",
        ).sorted()
    }
}

/**
 * Deterministic [MagisCryptoPort] for the tests: no platform crypto, so the fingerprint is
 * reproducible and two instances can be told apart by their [start] offset.
 */
internal class SeededCryptoPort(private var start: Int = 0) : MagisCryptoPort {

    private var counter = start

    override fun tripleDesEcbPkcs5(key: ByteArray, data: ByteArray, encrypt: Boolean): ByteArray =
        error("3DES is not exercised by these tests")

    override fun md5(data: ByteArray): ByteArray = ByteArray(16) { nextByte() }

    override fun randomBytes(size: Int): ByteArray = ByteArray(size) { nextByte() }

    private fun nextByte(): Byte = (counter++ and 0x0f).toByte()
}
