package com.nuvio.app.features.livetv.native.ppcinees

import com.nuvio.app.features.livetv.native.magis.magisFoldDiacritics

/**
 * TMDB → `vod_id` (S5): which item of a `kw` answer is the title the user picked.
 *
 * The portal's search is fuzzy by design. Asking for "Obsesión" answers "Prohibida Obsesión -
 * Temporada 1" — a series entry of the SAME year — before the film, and asking for "Camino hacia el
 * terror" answers the sequels too. Every one of them carries the requested title completely, so any
 * similarity score reproduces the bug: the only evidence that separates the title the user picked is
 * EXACTNESS. The rules below are the whole decision, and the order matters:
 *
 *  1. EXACT TITLE: the candidate's name, normalized (lowercase, no accents, no punctuation), must
 *     be EQUAL to the requested one — or equal after dropping its " - Temporada N" suffix, which
 *     does not turn a season entry into a different title. There is no "close enough" and no token
 *     coverage.
 *  2. EXACT YEAR: when the candidate carries a `vod_year` AND the request knows one, they must be
 *     the SAME year. An unverifiable year (no `vod_year`, or TMDB with no date) never rejects — the
 *     gate only fires on evidence — and no ±1 drift is tolerated either.
 *  3. PRIORITY: [ppcineesSelectItem] takes the titles in priority order (localized first, original
 *     after), so the localized one wins over the original; among equals the candidate that also
 *     confirms the year wins. The portal's own order decides nothing.
 *
 * `null` when nothing passes: better nothing than another movie.
 *
 * The normalization is the module's own ([magisFoldDiacritics] folds the Latin accents), so both
 * native sources agree on what "the same title" means.
 */

/** Accent- and punctuation-insensitive comparison form: `Amélie (2001)` → `amelie 2001`. */
internal fun ppcineesNormalizedTitle(value: String): String =
    NON_ALPHANUMERIC.replace(magisFoldDiacritics(value.lowercase()), " ").trim()

/**
 * The title without its season suffix, normalized: `"Tulsa King - Temporada 4"` → `"tulsa king"`.
 *
 * It is the shape in which the portal publishes a season as an entry of its own, so the SAME series
 * and its season compare equal to the requested title.
 */
internal fun ppcineesBaseTitle(value: String): String =
    ppcineesNormalizedTitle(SEASON_SUFFIX.replace(value, " "))

/** The season an entry's name announces, or `null` when the name announces none. */
internal fun ppcineesSeasonOfName(value: String): Int? =
    SEASON_SUFFIX.find(value)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

/**
 * The best corroborated item of [items] for [titles] (in priority order), or `null` when none is
 * exactly that title.
 */
internal fun ppcineesSelectItem(
    items: List<PpcineesVodItem>,
    titles: List<String>,
    year: Int?,
): PpcineesVodItem? =
    ppcineesRank(items, titles) { item ->
        val itemYear = ppcineesYearOf(item)
        // The gate only fires on evidence: an unknown year on either side never rejects.
        if (year != null && itemYear != null && itemYear != year) return@ppcineesRank null
        itemYear != null && itemYear == year
    }?.item

/**
 * The `"<Serie> - Temporada <season>"` entry of [items], or `null` when the portal does not list it.
 *
 * The season has to come from the entry's NAME: that is the only way to corroborate it against the
 * request. An entry that announces no season is only accepted as season 1 when its `vod_year` is
 * the year the lookup publishes for the series (the first-air year, which is season 1's); for any
 * other season there is nothing to compare against, and guessing reproduces another season — so it
 * answers `null`.
 */
internal fun ppcineesSelectSeasonItem(
    items: List<PpcineesVodItem>,
    titles: List<String>,
    season: Int,
    seriesYear: Int?,
): PpcineesVodItem? {
    if (season <= 0) return null
    return ppcineesRank(items, titles) { item ->
        if (ppcineesSeasonOf(item, season, seriesYear) != season) return@ppcineesRank null
        val itemYear = ppcineesYearOf(item)
        seriesYear != null && itemYear == seriesYear
    }?.item
}

/**
 * The episode number a `vod_collection` entry announces: its `title` (the portal publishes the
 * number as text: `"7"`) or, when the title is not a number, `collection`.
 */
internal fun ppcineesEpisodeOf(entry: PpcineesVodSource): Int? =
    entry.title.trim().toIntOrNull()?.takeIf { it > 0 } ?: entry.collection?.takeIf { it > 0 }

/**
 * The `vod_collection` entry numbered [episode], or `null` — never another episode.
 *
 * An episode the season does not have is NOT approximated: answering the first one is exactly the
 * bug this flow cannot afford.
 */
internal fun ppcineesSelectEpisode(entries: List<PpcineesVodSource>, episode: Int): PpcineesVodSource? {
    if (episode <= 0) return null
    return entries.firstOrNull { ppcineesEpisodeOf(it) == episode }
}

/** [item] with the priority of the title that named it and whether it also confirms the year. */
private data class PpcineesRanked(
    val item: PpcineesVodItem,
    val priority: Int,
    val confirmsYear: Boolean,
)

/**
 * The ranking shared by the movie and the season: [confirm] answers whether the item corroborates
 * the year (`true`/`false`), or `null` when the item is not a candidate at all (another title, a
 * year that does not close, a season that is not the requested one). The title's priority wins, then
 * the confirmed year; the portal's order is the last tie-break.
 */
private inline fun ppcineesRank(
    items: List<PpcineesVodItem>,
    titles: List<String>,
    confirm: (PpcineesVodItem) -> Boolean?,
): PpcineesRanked? {
    if (items.isEmpty()) return null
    val wanted = titles.map(::ppcineesBaseTitle).filter { it.isNotEmpty() }.distinct()
    if (wanted.isEmpty()) return null
    return items
        .mapNotNull { item ->
            val priority = wanted.indexOf(ppcineesBaseTitle(item.name))
            if (priority < 0) return@mapNotNull null
            val confirmsYear = confirm(item) ?: return@mapNotNull null
            PpcineesRanked(item, priority, confirmsYear)
        }
        .minWithOrNull(compareBy({ it.priority }, { !it.confirmsYear }))
}

/** The season of [item]: the one its name announces, or season 1 corroborated by the first-air year. */
private fun ppcineesSeasonOf(item: PpcineesVodItem, season: Int, seriesYear: Int?): Int? {
    ppcineesSeasonOfName(item.name)?.let { return it }
    if (season != 1 || seriesYear == null) return null
    return 1.takeIf { ppcineesYearOf(item) == seriesYear }
}

/** The item's `vod_year` as a year, or `null` when the portal does not carry one. */
private fun ppcineesYearOf(item: PpcineesVodItem): Int? =
    item.year.trim().take(4).toIntOrNull()?.takeIf { it > 0 }

/**
 * The season suffix the portal appends to a series name: `" - Temporada 4"`.
 *
 * It is applied to the RAW name (before normalizing), because punctuation and capitalization are
 * part of how the portal publishes it; normalization comes after, in [ppcineesBaseTitle].
 */
private val SEASON_SUFFIX = Regex("""(?i)\s*(?:[-–—:]\s*)?temporada\s+(\d{1,3})\s*$""")

private val NON_ALPHANUMERIC = Regex("[^a-z0-9]+")
