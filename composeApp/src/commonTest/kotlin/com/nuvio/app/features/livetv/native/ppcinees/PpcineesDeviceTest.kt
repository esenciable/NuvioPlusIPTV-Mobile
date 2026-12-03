package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `device_id` is 16 hex characters and it has to be the SAME device across launches: the portal
 * mints the anonymous user against it, so a fresh id every start means a fresh user, a fresh
 * token and a fresh (slower) handshake on every play. Same contract as the Magis session's `sn`
 * (`magis/MagisStores`): the value is persisted through lambdas the platform installs, and until
 * then it lives in memory — memory is forgetful but never wrong.
 */
class PpcineesDeviceTest {

    @AfterTest
    fun resetPersistence() {
        PpcineesDevice.installPersistence(load = { null }, save = {})
    }

    @Test
    fun `mints sixteen lowercase hex characters`() {
        assertEquals("9f9f9f9f9f9f9f9f", PpcineesDevice.newDeviceId { ByteArray(8) { 0x9f.toByte() } })
        assertEquals("0001020304050607", PpcineesDevice.newDeviceId { ByteArray(8) { i -> i.toByte() } })
    }

    @Test
    fun `a minted id is accepted by the validator and a wrong shape is not`() {
        assertTrue(PpcineesDevice.isDeviceId("5e4b9bf89adc7600"))
        assertFalse(PpcineesDevice.isDeviceId("5e4b9bf89adc760"), "15 chars is not a device id")
        assertFalse(PpcineesDevice.isDeviceId("5e4b9bf89adc76000"), "17 chars is not a device id")
        assertFalse(PpcineesDevice.isDeviceId("5E4B9BF89ADC7600"), "the app sends it lowercase")
        assertFalse(PpcineesDevice.isDeviceId("zzzzzzzzzzzzzzzz"))
        assertFalse(PpcineesDevice.isDeviceId(null))
    }

    @Test
    fun `reuses the persisted id instead of minting a new one`() {
        var stored: String? = "5e4b9bf89adc7600"
        PpcineesDevice.installPersistence(load = { stored }, save = { stored = it })

        assertEquals("5e4b9bf89adc7600", PpcineesDevice.deviceId())
        assertEquals("5e4b9bf89adc7600", PpcineesDevice.deviceId())
        assertEquals("5e4b9bf89adc7600", stored)
    }

    @Test
    fun `mints once and persists when nothing is stored yet`() {
        var stored: String? = null
        PpcineesDevice.installPersistence(load = { stored }, save = { stored = it })

        val first = PpcineesDevice.deviceId()

        assertTrue(PpcineesDevice.isDeviceId(first))
        assertEquals(first, stored, "the minted id is what the next launch reads back")
        assertEquals(first, PpcineesDevice.deviceId())
    }

    @Test
    fun `replaces a persisted value that is not a device id`() {
        // A truncated or corrupted preference must not travel to the portal: it answers
        // `system err-or` and the user sees an empty catalogue.
        var stored: String? = "no-es-un-device"
        PpcineesDevice.installPersistence(load = { stored }, save = { stored = it })

        val id = PpcineesDevice.deviceId()

        assertTrue(PpcineesDevice.isDeviceId(id))
        assertEquals(id, stored)
    }

    @Test
    fun `the header sign over a minted id is well formed`() {
        var stored: String? = null
        PpcineesDevice.installPersistence(load = { stored }, save = { stored = it })

        val sign = PpcineesProtocol.headerSign(PpcineesDevice.deviceId(), "1796240724291")

        assertEquals(32, sign.length)
        assertTrue(sign.all { it in "0123456789ABCDEF" })
    }
}
