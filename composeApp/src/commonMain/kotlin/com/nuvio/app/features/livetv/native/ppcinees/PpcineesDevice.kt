package com.nuvio.app.features.livetv.native.ppcinees

import kotlin.random.Random

/**
 * The install's `device_id`: sixteen lowercase hex characters, minted once and then reused.
 *
 * It matters more than it looks. `init` mints the anonymous user against this id and answers the
 * `token` every later call carries, so a fresh id on each launch means a fresh user and a fresh
 * handshake before the first play. Persistence works like the Magis session (`magis/MagisStores`):
 * the platform installs a load/save pair; until it does — and in tests — the value lives in
 * memory, which is forgetful but never wrong.
 *
 * Randomness is `kotlin.random`, which is multiplatform: this is an identity, not key material.
 */
internal object PpcineesDevice {

    private var load: () -> String? = { null }
    private var save: (String) -> Unit = { }
    private var cached: String? = null

    /**
     * Where the id is persisted. Called once by the platform during app start; calling it again
     * (as each test does) installs the new store.
     *
     * An id this process already used is kept: it has answered the portal's handshake, so swapping
     * it now would leave the minted `token` and the request signature on two different identities.
     * The new store records it instead, which also covers the first launch (minted in memory before
     * the platform hook ran).
     */
    fun installPersistence(load: () -> String?, save: (String) -> Unit) {
        this.load = load
        this.save = save
        cached?.let { used ->
            save(used)
            return
        }
    }

    /** The stable id: the persisted one when it is well formed, otherwise a fresh mint that is saved. */
    fun deviceId(): String {
        cached?.let { return it }
        val value = load()?.trim()?.lowercase()?.takeIf(::isDeviceId)
            ?: newDeviceId().also { save(it) }
        cached = value
        return value
    }

    /** A fresh id from the platform RNG. */
    fun newDeviceId(): String = newDeviceId { Random.nextBytes(DEVICE_ID_BYTES) }

    /** The same over supplied bytes, so the format is testable without a seeded RNG. */
    fun newDeviceId(random: () -> ByteArray): String {
        val bytes = random().take(DEVICE_ID_BYTES)
        require(bytes.size == DEVICE_ID_BYTES) { "device id needs $DEVICE_ID_BYTES random bytes" }
        return buildString(DEVICE_ID_BYTES * 2) {
            bytes.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4]).append(HEX[value and 0x0f])
            }
        }
    }

    /** True for exactly sixteen lowercase hex characters — the only shape the portal accepts. */
    fun isDeviceId(value: String?): Boolean =
        value != null && value.length == PpcineesProtocol.DEVICE_ID_LENGTH && value.all { it in HEX }

    private const val DEVICE_ID_BYTES = PpcineesProtocol.DEVICE_ID_LENGTH / 2

    private const val HEX = "0123456789abcdef"
}
