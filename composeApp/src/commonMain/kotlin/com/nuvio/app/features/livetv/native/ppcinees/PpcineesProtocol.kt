package com.nuvio.app.features.livetv.native.ppcinees

/**
 * Everything fixed about the PPCinees / DramaGo (`com.movievn.cinevi`) service: the base URL, the
 * three keys that sign a request, the AES key of the answer envelope and the header set.
 *
 * The values are protocol constants, not user secrets: they were recovered from the runtime image
 * and live here — next to the client that needs them, never in a log line, never in a `.pem`,
 * `.key` or `.cert` file (S6). Nothing in this package prints them.
 *
 * Verified against the real infrastructure (see `odd/scratch/ppcinees-frida/ALGORITHM.md` and
 * `NOTES.md`): `PpcineesProtocolTest` pins one captured value per formula.
 */
internal object PpcineesProtocol {

    /** The host the app hardcodes. `/api/public/init` may publish another one in `sys_conf.api_url2`. */
    const val BASE_URL = "https://movievn.z3azky.com"

    /**
     * Salt of the `sign` header every call carries:
     * `MD5(salt + device_id + cur_time).toUpperCase()`.
     */
    const val HEADER_SIGN_SALT = "47Q8tBqO4YqrMHf4"

    /**
     * Key of the `vod/info_new` signature:
     * `MD5(key + device_id + vod_id + cur_time).toUpperCase()`.
     */
    const val VOD_SIGN_KEY = "Zox882LYjEn4Rqpa"

    /** Key of the CDN's anti-hotlink token: `MD5(key + pathname + hex(unix_seconds))`. */
    const val CDN_WS_KEY = "00b5f05c40b4f1d91dbc9b3fd8a059ef"

    /** The CDN rejects anything but this agent on the vod paths; `Badci` is NOT required. */
    const val CDN_USER_AGENT = "Mozi"

    /** AES-128-CBC key of every API answer. */
    const val AES_KEY = "0123456789123456"

    /** AES-128-CBC IV of every API answer. */
    const val AES_IV = "2015030120123456"

    const val APP_ID = "movievn"
    const val PACKAGE_NAME = "com.movievn.cinevi"
    const val VERSION = "40000"
    const val SYSTEM_PLATFORM = "2"
    const val CHANNEL_CODE = "movievn_sh_1000"
    const val FORM_CONTENT_TYPE = "application/x-www-form-urlencoded"

    /** The device facts the app sends. Fixed: the protocol was captured with this device. */
    const val MOBILE_MANUFACTURER = "samsung"
    const val MOBILE_MODEL = "SM-G975F"
    const val SYSTEM_RELEASE = "13"

    /** `device_id` is 16 hex characters, lowercase, stable for the install. */
    const val DEVICE_ID_LENGTH = 16

    /** `sign` header: MD5 of salt + device + cur_time, UPPERCASE hex. */
    fun headerSign(deviceId: String, curTime: String): String =
        PpcineesMd5.hexDigest(HEADER_SIGN_SALT + deviceId + curTime).uppercase()

    /**
     * `sign` body field of `vod/info_new`, UPPERCASE hex. [curTime] is consumed as TEXT (a leading
     * zero changes the digest) and the same value must travel as the `cur_time` header/field.
     */
    fun vodSign(deviceId: String, vodId: String, curTime: String): String =
        PpcineesMd5.hexDigest(VOD_SIGN_KEY + deviceId + vodId + curTime).uppercase()

    /**
     * The CDN query a media request needs: `wsSecret=<md5>&wsTime=<hex>`.
     *
     * [pathname] is the origin-form path only (`/vod/1/2026/09/21/e3fcc321252d/0010.ts`): the host
     * is NOT part of the input. [epochSeconds] is unix seconds — `wsTime` is its lowercase hex, and
     * the same text is hashed, so a different second yields a different secret.
     */
    fun cdnToken(pathname: String, epochSeconds: Long): String {
        val wsTime = epochSeconds.toString(16)
        val wsSecret = PpcineesMd5.hexDigest(CDN_WS_KEY + pathname + wsTime)
        return "wsSecret=$wsSecret&wsTime=$wsTime"
    }

    /**
     * The complete header set for an API call (S2). [token] is empty until `init` answers one,
     * which is exactly what the app sends on its first call.
     */
    fun headers(deviceId: String, curTime: String, token: String = ""): Map<String, String> = linkedMapOf(
        "app_id" to APP_ID,
        "package_name" to PACKAGE_NAME,
        "version" to VERSION,
        "sys_platform" to SYSTEM_PLATFORM,
        "mob_mfr" to MOBILE_MANUFACTURER,
        "mobmodel" to MOBILE_MODEL,
        "sysrelease" to SYSTEM_RELEASE,
        "device_id" to deviceId,
        "channel_code" to CHANNEL_CODE,
        // The protocol ties androidid to device_id: the app sends the same 16 hex chars twice.
        "androidid" to deviceId,
        "cur_time" to curTime,
        "token" to token,
        "sign" to headerSign(deviceId, curTime),
        "is_vvv" to "0",
        "is_language" to "es",
        "is_display" to "0",
        "app_language" to "es",
        "en_al" to "0",
        "Content-Type" to FORM_CONTENT_TYPE,
    )
}
