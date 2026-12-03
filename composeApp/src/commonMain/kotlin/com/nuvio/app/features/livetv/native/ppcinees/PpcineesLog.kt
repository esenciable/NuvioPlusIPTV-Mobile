package com.nuvio.app.features.livetv.native.ppcinees

import co.touchlab.kermit.Logger

/**
 * Diagnostics for the PPCinees source, tagged `Ppcinees`.
 *
 * Kermit rather than `println` (which does not reach logcat on a modern Android), and rather than
 * an `expect`/`actual` pair like Magis': this source needs no platform logger, only a tag.
 *
 * Nothing logged here is a secret: the lines name the API path, the resolved host, the number of
 * sources and the failure's type. Never a token, never a sign, never a body (S6).
 */
internal fun ppcineesLog(message: String) {
    ppcineesLogger.d { message }
}

private val ppcineesLogger = Logger.withTag("Ppcinees")
