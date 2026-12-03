package com.nuvio.app.features.livetv.native.ppcinees

import com.nuvio.app.features.livetv.native.magis.MobileMagisTitleLookup
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders

/**
 * The PPCinees / DramaGo catalogue as one more entry of the app's built-in native sources, the way
 * [com.nuvio.app.features.servers.MagisServerSource] is: `ServerStreams` publishes one
 * `AddonStreamGroup` per source, so this rides the presentation path the addons and the user's
 * servers use — order, filters, badges — without entering the addon registry.
 *
 * Flow per title: TMDB id → the fork's TMDB stack for the title pair and year (S5) → the portal's
 * `kw` search, the localized title first and the original as the fallback → `vod/info_new` → its
 * `vod_url` (an HLS master). The master is handed to the player UNSIGNED on purpose: the CDN gate
 * (S3) is applied per request in the player, because the playlist's own segments are relative and
 * unsigned and only the app can rewrite them as they are opened.
 *
 * Movies only, for now: the portal's `info_new` answers one `vod_collection` entry per title and
 * series carry their episodes there, a shape captured for a film but not for an episode request. A
 * series asked with an episode number could then play episode 1 — and nothing beats that.
 */
internal object PpcineesStreams {

    const val GROUP_ID = "ppcinees:vod"
    const val GROUP_NAME = "EsencialVOD"

    private val client by lazy { PpcineesVodClient() }
    private val titleLookup by lazy { MobileMagisTitleLookup() }

    /** The group's loader, or nothing when this request is not a movie with a catalogue id. */
    fun sources(type: String, videoId: String): List<ServerStreamSource> {
        if (!isMovie(type) || !isCatalogId(videoId)) return emptyList()
        return listOf(
            ServerStreamSource(
                addonId = GROUP_ID,
                addonName = GROUP_NAME,
                preferred = false,
                loader = { streams(videoId) },
            ),
        )
    }

    /** The playable streams for [videoId] (a TMDB id), or an empty list when nothing corroborates. */
    suspend fun streams(videoId: String): List<StreamItem> {
        val info = runCatching { titleLookup.lookup(videoId, isSeries = false) }.getOrNull() ?: return emptyList()
        val titles = listOf(info.title, info.originalTitle)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (titles.isEmpty()) return emptyList()

        // The localized title first (the portal is a Spanish catalogue), the original as fallback:
        // a search that finds nothing costs one call, and a wrong pick is worse than no stream.
        var match: PpcineesVodItem? = null
        for (title in titles) {
            match = client.search(title, info.year)
            if (match != null) break
        }
        val vodId = match?.id ?: return emptyList()

        val resolved = client.resolve(vodId) ?: return emptyList()
        val source = resolved.sources.firstOrNull() ?: return emptyList()
        // Host and last path segment only: the URL is public catalogue data, but a full URL in the
        // log is what makes a "which CDN failed" question unanswerable (S6).
        ppcineesLog(
            "streams: vod=$vodId host=${source.url.substringAfter("://").substringBefore('/')} " +
                "path=…${source.url.substringBefore('?').takeLast(20)} p2p=${source.isP2p}",
        )
        return listOf(
            StreamItem(
                name = GROUP_NAME,
                title = GROUP_NAME,
                description = if (source.isP2p) "EsencialVOD · P2P" else "EsencialVOD",
                url = source.url,
                addonName = GROUP_NAME,
                addonId = GROUP_ID,
                // The CDN wants this agent on the playlist AND on every segment; the player's
                // resolver sets it per request, and this covers the first open of the playlist.
                behaviorHints = StreamBehaviorHints(
                    proxyHeaders = StreamProxyHeaders(
                        request = mapOf("User-Agent" to PpcineesCdn.USER_AGENT),
                    ),
                ),
            ),
        )
    }

    private fun isMovie(type: String): Boolean = type.equals("movie", ignoreCase = true)

    /**
     * Only catalogue ids can map to a `vod_id`: numeric TMDB ids, `tmdb:` prefixed ones and IMDb
     * `tt…` ids. A native live key or a sports event is not a DramaGo title, and asking the portal
     * for it only costs a call.
     */
    private fun isCatalogId(videoId: String): Boolean {
        val bare = videoId.substringBefore(':').substringBefore('/').trim().removePrefix("tmdb:")
        return bare.isNotEmpty() && (bare.all(Char::isDigit) || bare.startsWith("tt", ignoreCase = true))
    }
}
