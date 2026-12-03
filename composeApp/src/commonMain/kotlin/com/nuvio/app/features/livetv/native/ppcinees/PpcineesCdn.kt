package com.nuvio.app.features.livetv.native.ppcinees

/**
 * The CDN's second gate (S3): the master playlist hands out its segments RELATIVE and unsigned
 * (`0000.ts?sz=…&m8=…`), and every media request is 403 unless it carries
 * `?wsSecret=<md5>&wsTime=<hex(unix_seconds)>` and `User-Agent: Mozi`.
 *
 * Only the app can fix this: a playlist cannot sign its own segments (a JS plugin would have to
 * proxy), so the player rewrites each URL as it opens it (`PpcineesCdnDataSourceFactory`) and the
 * rewrite itself lives HERE, in `commonMain`, as a pure string function — no Android, no `Uri`, so
 * it is testable offline.
 *
 * The signing formula is [PpcineesProtocol.cdnToken] and the input is the origin-form pathname
 * only: no scheme, no host, no query. That is why this cannot be a URL builder and has to parse.
 *
 * Host list: the portal serves its media from `<subdomain>.j5t2n.com` (captured: `79d0c.j5t2n.com`,
 * both for the `/vod/…` media and the `/img/…` posters). A request to any other host is returned
 * UNCHANGED — an addon's own signed URLs must not gain a stray `wsTime`. If the portal ever moves
 * its CDN, the domain belongs in [CDN_DOMAINS] and nowhere else.
 */
internal object PpcineesCdn {

    /** The only agent the CDN accepts on a signed media request. */
    const val USER_AGENT = PpcineesProtocol.CDN_USER_AGENT

    /** Domains whose hosts are the portal's media CDN (`*.j5t2n.com`). */
    private val CDN_DOMAINS = listOf("j5t2n.com")

    /** True when [url] points at a CDN host, i.e. when it needs the token. */
    fun isCdnUrl(url: String): Boolean = parse(url)?.let { isCdnHost(it.host) } == true

    /** True for the CDN's own hosts and their subdomains, false for a lookalike suffix. */
    fun isCdnHost(host: String): Boolean {
        val clean = host.trim().lowercase().trimEnd('.')
        if (clean.isEmpty()) return false
        return CDN_DOMAINS.any { domain -> clean == domain || clean.endsWith(".$domain") }
    }

    /**
     * [url] with a fresh `wsSecret`/`wsTime` pair, or [url] untouched when it is not a CDN request.
     *
     * The pair is REPLACED when one is already present, so signing an already-signed URL (which a
     * seek or a reopen does) leaves one pair, not two, and the same [nowSeconds] always yields the
     * same bytes.
     */
    fun signedUrl(url: String, nowSeconds: Long): String {
        val parts = parse(url) ?: return url
        if (!isCdnHost(parts.host)) return url
        val token = PpcineesProtocol.cdnToken(parts.path, nowSeconds)
        val kept = parts.query
            .split('&')
            .filter { it.isNotEmpty() && !it.startsWith(WS_SECRET) && !it.startsWith(WS_TIME) }
        val query = (kept + token.split('&')).joinToString("&")
        return parts.prefix + parts.path + "?" + query + parts.fragment
    }

    /**
     * The pieces of an absolute `http(s)` URL, split by hand: `java.net.URI` is JVM-only and this
     * runs in `commonMain`, and `android.net.Uri` is a stub in host tests.
     *
     * [prefix] is everything before the path (`scheme://authority`) so the rewritten URL keeps the
     * exact host and port the playlist used. The path is NOT decoded: the signature is over the
     * percent-encoded path the request line carries.
     */
    private class Parsed(
        val prefix: String,
        val host: String,
        val path: String,
        val query: String,
        val fragment: String,
    )

    private fun parse(url: String): Parsed? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = url.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null

        val authorityStart = schemeEnd + 3
        var authorityEnd = url.length
        for (index in authorityStart until url.length) {
            val char = url[index]
            if (char == '/' || char == '?' || char == '#') {
                authorityEnd = index
                break
            }
        }
        val authority = url.substring(authorityStart, authorityEnd)
        if (authority.isEmpty()) return null

        val hostPort = authority.substringAfterLast('@')
        val host = hostPort.substringBefore(':').lowercase()
        if (host.isEmpty()) return null

        val rest = url.substring(authorityEnd)
        val fragmentIndex = rest.indexOf('#')
        val beforeFragment = if (fragmentIndex >= 0) rest.substring(0, fragmentIndex) else rest
        val fragment = if (fragmentIndex >= 0) rest.substring(fragmentIndex) else ""
        val queryIndex = beforeFragment.indexOf('?')
        val path = (if (queryIndex >= 0) beforeFragment.substring(0, queryIndex) else beforeFragment).ifEmpty { "/" }
        val query = if (queryIndex >= 0) beforeFragment.substring(queryIndex + 1) else ""

        return Parsed(
            prefix = url.substring(0, authorityEnd),
            host = host,
            path = path,
            query = query,
            fragment = fragment,
        )
    }

    private const val WS_SECRET = "wsSecret="
    private const val WS_TIME = "wsTime="
}
