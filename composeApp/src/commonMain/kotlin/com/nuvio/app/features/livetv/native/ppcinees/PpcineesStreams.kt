package com.nuvio.app.features.livetv.native.ppcinees

import com.nuvio.app.features.livetv.native.magis.MagisTitleInfo
import com.nuvio.app.features.livetv.native.magis.MagisTitleLookup
import com.nuvio.app.features.livetv.native.magis.MobileMagisTitleLookup
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
 * MOVIES: the `info_new` collection has one entry, the film.
 *
 * SERIES: the portal publishes EACH SEASON as an entry of its own, named
 * `"<Serie> - Temporada N"`, and that entry's `vod_collection` is its episode list. The flow is then:
 * search the series title, keep the entry whose announced season is the requested one
 * ([ppcineesSelectSeasonItem]), ask for ITS `info_new` and pick the episode by its number
 * ([ppcineesSelectEpisode]). An episode the season does not have answers nothing: never episode 1,
 * never another season.
 */
internal object PpcineesStreams {

    const val GROUP_ID = "ppcinees:vod"
    const val GROUP_NAME = "EsencialVOD"

    private val resolver by lazy { PpcineesVodResolver(PpcineesVodClient(), MobileMagisTitleLookup()) }

    /**
     * The group's loader, or nothing when this request is not a catalogue title this source serves:
     * a movie with a catalogue id, or a series WITH the season and the episode in hand.
     */
    fun sources(type: String, videoId: String, season: Int?, episode: Int?): List<ServerStreamSource> =
        resolver.sources(type, videoId, season, episode)

    /** The playable streams for [videoId] (a TMDB id), or an empty list when nothing corroborates. */
    suspend fun streams(videoId: String, season: Int?, episode: Int?): List<StreamItem> =
        resolver.streams(videoId, season, episode)
}

/**
 * The decision half of [PpcineesStreams], with its two inputs injected so the whole flow is testable
 * without a socket or a TMDB key: the portal client and the title lookup.
 */
internal class PpcineesVodResolver(
    private val client: PpcineesVodClient,
    private val titleLookup: MagisTitleLookup,
) {

    /**
     * The group's loader, or nothing when this request is not a title this source serves.
     *
     * A series asked without its season AND episode has no episode to pick: answering the first one
     * would be the bug this source refuses to have, so it costs no call at all.
     */
    fun sources(type: String, videoId: String, season: Int?, episode: Int?): List<ServerStreamSource> {
        val isSeries = when {
            type.equals("tv", ignoreCase = true) || type.equals("series", ignoreCase = true) -> true
            type.equals("movie", ignoreCase = true) -> false
            // A channel key or a sports event is not a DramaGo title.
            else -> return emptyList()
        }
        if (!isCatalogId(videoId)) return emptyList()
        if (!isSeries) return listOf(source { movieStreams(videoId) })
        if (season == null || episode == null) return emptyList()
        return listOf(source { episodeStreams(videoId, season, episode) })
    }

    /**
     * The playable streams for [videoId], an episode when [season] and [episode] are in hand and the
     * film otherwise.
     */
    suspend fun streams(videoId: String, season: Int?, episode: Int?): List<StreamItem> =
        if (season != null && episode != null) episodeStreams(videoId, season, episode) else movieStreams(videoId)

    /** The film: the first title that gives an exact item, and the first entry of its `info_new`. */
    private suspend fun movieStreams(videoId: String): List<StreamItem> {
        // A series is a TMDB `tv` entry and a movie a `movie` one: the same id does not mean the
        // same title in the two catalogues.
        val info = lookup(videoId, isSeries = false) ?: return emptyList()
        val titles = titlesOf(info)
        if (titles.isEmpty()) return emptyList()

        // The localized title first (the portal is a Spanish catalogue), the original as fallback:
        // a search that finds nothing costs one call, and a wrong pick is worse than no stream.
        var match: PpcineesVodItem? = null
        for (title in titles) {
            match = client.search(title, info.year)
            if (match != null) break
        }
        val vodId = match?.id ?: return emptyList()

        val source = client.resolve(vodId)?.sources?.firstOrNull()
        if (source == null) {
            ppcineesLog("streams: vod=$vodId gave no playable url")
            return emptyList()
        }
        return listOf(streamOf(source, vodId))
    }

    /** The requested season and, inside it, the requested episode — never another one. */
    private suspend fun episodeStreams(videoId: String, season: Int, episode: Int): List<StreamItem> {
        val info = lookup(videoId, isSeries = true) ?: return emptyList()
        val titles = titlesOf(info)
        if (titles.isEmpty()) return emptyList()

        var seasonItem: PpcineesVodItem? = null
        for (title in titles) {
            // The whole answer, not just the picked item: the season number lives in the NAME of
            // one entry of a list the portal orders however it likes.
            val candidates = client.searchAll(title)
            seasonItem = ppcineesSelectSeasonItem(candidates, listOf(title), season, info.year)
            if (seasonItem != null) break
        }
        val vodId = seasonItem?.id
        if (vodId == null) {
            // Not a failure of the portal: the catalogue simply has no entry for this season.
            ppcineesLog("episode: season $season not listed [videoId=$videoId]")
            return emptyList()
        }
        val entries = client.resolve(vodId)?.sources.orEmpty()
        val entry = ppcineesSelectEpisode(entries, episode)
        if (entry == null) {
            ppcineesLog("episode: season $season has ${entries.size} episode(s), no $episode [vodId=$vodId]")
            return emptyList()
        }
        return listOf(streamOf(entry, vodId))
    }

    private fun source(load: suspend () -> List<StreamItem>) = ServerStreamSource(
        addonId = PpcineesStreams.GROUP_ID,
        addonName = PpcineesStreams.GROUP_NAME,
        preferred = false,
        loader = load,
    )

    /** The TMDB title pair (localized first, original after), or `null` when the lookup fails. */
    private suspend fun lookup(videoId: String, isSeries: Boolean): MagisTitleInfo? = try {
        titleLookup.lookup(videoId, isSeries = isSeries)
    } catch (error: Throwable) {
        if (error is CancellationException) currentCoroutineContext().ensureActive()
        ppcineesLog("streams: tmdb lookup failed ${error::class.simpleName} [videoId=$videoId]")
        null
    }

    private fun titlesOf(info: MagisTitleInfo): List<String> =
        listOf(info.title, info.originalTitle)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /** The playable entry as the stream the player opens, [vodId] being what resolved it. */
    private fun streamOf(source: PpcineesVodSource, vodId: String): StreamItem {
        // Host and last path segment only: the URL is public catalogue data, but a full URL in the
        // log is what makes a "which CDN failed" question unanswerable (S6).
        ppcineesLog(
            "streams: vod=$vodId host=${source.url.substringAfter("://").substringBefore('/')} " +
                "path=…${source.url.substringBefore('?').takeLast(20)} p2p=${source.isP2p}",
        )
        return StreamItem(
            name = PpcineesStreams.GROUP_NAME,
            title = PpcineesStreams.GROUP_NAME,
            description = if (source.isP2p) "EsencialVOD · P2P" else "EsencialVOD",
            url = source.url,
            addonName = PpcineesStreams.GROUP_NAME,
            addonId = PpcineesStreams.GROUP_ID,
            // The CDN wants this agent on the playlist AND on every segment; the player's resolver
            // sets it per request, and this covers the first open of the playlist.
            behaviorHints = StreamBehaviorHints(
                proxyHeaders = StreamProxyHeaders(
                    request = mapOf("User-Agent" to PpcineesCdn.USER_AGENT),
                ),
            ),
        )
    }

    /**
     * Only catalogue ids can map to a `vod_id`: numeric TMDB ids, `tmdb:` prefixed ones and IMDb
     * `tt…` ids. A native live key or a sports event is not a DramaGo title, and asking the portal
     * for it only costs a call.
     */
    private fun isCatalogId(videoId: String): Boolean {
        val bare = videoId.trim()
            .removePrefix("tmdb:")
            .removePrefix("TMDB:")
            .substringBefore('/')
            .substringBefore(':')
            .trim()
        return bare.isNotEmpty() && (bare.all(Char::isDigit) || bare.startsWith("tt", ignoreCase = true))
    }
}
