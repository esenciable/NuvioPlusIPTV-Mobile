package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The identity must not switch mid-process: `init` mints the `token` against the `device_id` in use,
 * and every later request signs with the same one. Installing the platform store after that first
 * read (which is what happens when the player composition is what installs it) has to keep the id
 * that already answered the handshake and record it in the store.
 */
class PpcineesDeviceOrderTest {

    @Test
    fun `installing a store after an id was minted must not switch identity mid process`() {
        PpcineesDevice.installPersistence(load = { null }, save = { })
        val minted = PpcineesDevice.deviceId()

        val saved = mutableListOf<String>()
        PpcineesDevice.installPersistence(load = { "5e4b9bf89adc7600" }, save = { saved += it })

        assertEquals(minted, PpcineesDevice.deviceId(), "the id in use must not change mid-process")
        assertEquals(listOf(minted), saved, "the store must record the identity that was already used")
    }

    @Test
    fun `a persisted id is reused on the next process`() {
        PpcineesDevice.installPersistence(load = { "5e4b9bf89adc7600" }, save = { })
        assertEquals("5e4b9bf89adc7600", PpcineesDevice.deviceId())
    }
}
