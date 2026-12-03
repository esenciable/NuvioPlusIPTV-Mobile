package com.nuvio.app.features.livetv.native.ppcinees

import android.content.Context

/**
 * The Android half of [PpcineesDevice]: the install's `device_id` lives in its own
 * SharedPreferences file, exactly like the Magis session does
 * (`features/livetv/LiveTvPreferencesAndroid.kt`), so the anonymous user the portal minted
 * survives the next launch instead of paying a new handshake on every start.
 *
 * [initialize] is idempotent and cheap (one file, one read); the natural place for it is the
 * Activity's startup hook, and until the player is opened it is the player's composition that
 * calls it — that is the only point in this change's surface that runs on Android before a
 * PPCinees request.
 *
 * An id this launch already minted in memory is written FIRST: installing the persistence clears
 * the in-memory value, and losing it would hand the portal a second identity in the same session.
 */
internal object PpcineesAndroid {

    private const val PREFERENCES_NAME = "ppcinees_prefs"
    private const val DEVICE_ID_KEY = "device_id"

    private var initialized = false

    /** Installs the device-id store once. Safe to call from every composition that wants it. */
    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        val pending = PpcineesDevice.deviceId()
        if (!PpcineesDevice.isDeviceId(preferences.getString(DEVICE_ID_KEY, null))) {
            preferences.edit().putString(DEVICE_ID_KEY, pending).apply()
        }
        PpcineesDevice.installPersistence(
            load = { preferences.getString(DEVICE_ID_KEY, null) },
            save = { id -> preferences.edit().putString(DEVICE_ID_KEY, id).apply() },
        )
        // Reads the just-installed store, so the id in use is the persisted one from here on.
        PpcineesDevice.deviceId()
    }
}
