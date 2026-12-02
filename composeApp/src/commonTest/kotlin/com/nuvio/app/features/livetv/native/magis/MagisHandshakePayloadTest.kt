package com.nuvio.app.features.livetv.native.magis

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The handshake body must be the one the WORKING web client sends
 * (`apps/nuvio-tv-web/js/core/magis/magisSession.js`): the device fingerprint travels flat in
 * `v3/snToken` AND in `v8/active`, and the mint introduces the device with `sn` empty.
 *
 * Asserted through the real [MagisSession] with a recording [MagisPortalLike], which is the seam
 * where the session hands off to the transport (the transport only glues on the device dict).
 */
class MagisHandshakePayloadTest {

    /** Verbatim from the web's `v8/active` bean (fingerprint excluded). */
    private val webActiveBeanFields = listOf(
        "snToken", "authVersion", "authCode", "preCode", "macAddr", "reserve1", "openNum",
        "channel", "matadata", "signdata",
    )

    private class FakeStore(var current: StoredSession? = null) : MagisSessionStore {
        override fun save(s: StoredSession) { current = s }
        override fun read(): StoredSession? = current
    }

    /** Records every call's bean and `sn` override, answering per path. */
    private class RecordingPortal(
        private val script: Map<String, List<String>> = emptyMap(),
    ) : MagisPortalLike {

        data class Call(val path: String, val bean: Map<String, Any?>, val sn: String?)

        val calls = mutableListOf<Call>()
        private val served = mutableMapOf<String, Int>()

        override suspend fun call(
            path: String,
            bean: Map<String, Any?>,
            baseFields: Boolean,
            userId: String,
            userToken: String,
            sn: String?,
        ): MagisResult<MagisJsonObject> {
            calls += Call(path, bean, sn)
            val answers = script[path]
            val raw = if (answers.isNullOrEmpty()) {
                okAnswer(path)
            } else {
                val n = served.getOrElse(path) { 0 }
                served[path] = n + 1
                answers[minOf(n, answers.size - 1)]
            }
            val answer = MagisJsonObject(raw)
            val code = answer.optString("returnCode")
            return if (code.isNotEmpty() && code != "0") {
                MagisResult.PortalError(code, answer.optString("errorMessage"))
            } else {
                MagisResult.Ok(answer)
            }
        }

        fun bodyOf(path: String): Map<String, Any?> = calls.first { it.path == path }.bean

        fun call(path: String): Call = calls.first { it.path == path }

        private fun okAnswer(path: String): String = when (path) {
            "v3/snToken" -> """{"returnCode":"0","snToken":"ST-1","userId":"u1","userToken":"t1"}"""
            else -> """{"returnCode":"0","userId":"u1","userToken":"t1"}"""
        }
    }

    /**
     * Runs the (non-suspending in practice) handshake without `kotlinx-coroutines-test`: this
     * package's suite shares its JVM with tests that leak an uncaught exception from a background
     * coroutine (`android.util.Log` is not mocked in the host-test runtime), and `runTest`
     * attributes such a leak to whichever test starts next, turning this file flaky for a reason
     * that has nothing to do with the handshake. `UNDISPATCHED` + `Unconfined` runs the block on
     * the calling thread, and the check below fails loudly if it ever really suspends.
     */
    private fun <T> runNow(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            outcome = runCatching { block() }
        }
        return checkNotNull(outcome) { "el handshake se suspendió: runNow sólo corre bloques inmediatos" }
            .getOrThrow()
    }

    @Test
    fun `the activation body carries the same fingerprint the mint sent`() {
        val device = MagisDevice(SeededCryptoPort())
        val portal = RecordingPortal()
        val session = MagisSession(portal, FakeStore(), device)
        assertTrue(runNow { session.ensureAnonymous() } is MagisResult.Ok)

        val active = portal.bodyOf("v8/active")
        val fingerprint = device.hardwareFingerprint()
        // The portal rejected the handshake when `v8/active` travelled without the fingerprint;
        // the web sends it in BOTH bodies.
        MagisDeviceTest.WEB_FINGERPRINT_FIELDS.forEach { field ->
            assertTrue(active.containsKey(field), "la activación no lleva $field")
            assertEquals(fingerprint[field], active[field], "campo $field")
        }
        val expected = (MagisDeviceTest.WEB_FINGERPRINT_FIELDS + webActiveBeanFields).distinct()
        assertEquals(expected.sorted(), active.keys.sorted(), "campos de más/menos respecto de la web")
    }

    @Test
    fun `the mint body carries the fingerprint the web sends`() {
        val device = MagisDevice(SeededCryptoPort())
        val portal = RecordingPortal()
        val session = MagisSession(portal, FakeStore(), device)
        assertTrue(runNow { session.ensureAnonymous() } is MagisResult.Ok)

        val mint = portal.bodyOf("v3/snToken")
        MagisDeviceTest.WEB_FINGERPRINT_FIELDS.forEach { field ->
            assertEquals(device.hardwareFingerprint()[field], mint[field], "campo $field")
        }
    }

    @Test
    fun `the mint sends an empty sn`() {
        val portal = RecordingPortal()
        val session = MagisSession(portal, FakeStore(), MagisDevice(SeededCryptoPort()))
        assertTrue(runNow { session.ensureAnonymous() } is MagisResult.Ok)

        // `sn: ""` and not `null`: `null` falls back to the store's `sn`, which is exactly the
        // retired device the web never carries into the mint (`createDeviceDict(config, "")`).
        assertEquals("", portal.call("v3/snToken").sn)
    }

    @Test
    fun `the mint never carries the retired device's sn`() {
        // A stored device the portal declares dead (`aaa100080`) is the only path that mints again.
        val store = FakeStore(StoredSession(userId = "", userToken = "", sn = "deadSN"))
        val portal = RecordingPortal(
            script = mapOf(
                "v8/active" to listOf(
                    """{"returnCode":"aaa100080","errorMessage":"invalid snToken"}""",
                    """{"returnCode":"0","userId":"u1","userToken":"t1"}""",
                ),
            ),
        )
        val session = MagisSession(portal, store, MagisDevice(SeededCryptoPort()))
        assertTrue(runNow { session.ensureAnonymous() } is MagisResult.Ok)

        assertEquals("", portal.call("v3/snToken").sn)
    }
}
