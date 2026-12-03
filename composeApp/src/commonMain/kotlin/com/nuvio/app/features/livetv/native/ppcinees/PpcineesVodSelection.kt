package com.nuvio.app.features.livetv.native.ppcinees

import com.nuvio.app.features.livetv.native.magis.magisFoldDiacritics
import com.nuvio.app.features.livetv.native.magis.magisTokens
import kotlin.math.abs

/**
 * TMDB → `vod_id` (S5): which item of a `kw` answer is the title the user picked.
 *
 * The portal's search is fuzzy by design. Asking for "Camino hacia el terror" answers the film and
 * both sequels, and all three COVER the requested title completely (their names contain every
 * token), so a coverage score alone would happily play "part 3". The rules below are the whole
 * decision, and the order matters:
 *
 *  1. COVERAGE of the requested title from [titles] (localized and original) must reach
 *     [PCCINEES_MIN_COVERAGE] — a weak single candidate is rejected, the caller falls back to the
 *     next title.
 *  2. YEAR gate: when both the request and the candidate carry a year, they may differ by at most
 *     [PCCINEES_MAX_YEAR_DRIFT] (release-date drift between TMDB and the portal). An UNVERIFIABLE
 *     candidate year (no `vod_year`) never rejects — the gate only fires on evidence.
 *  3. Among the survivors an EXACT normalized title beats a longer one ("Camino hacia el terror"
 *     over "Camino hacia el terror 2: Final mortal"), then coverage, then an exact year.
 *
 * `null` when nothing passes: better nothing than another movie.
 *
 * The normalization is the module's own (`magis/magisVodSelection.kt`: [magisFoldDiacritics] folds
 * the Latin accents, [magisTokens] keeps the alphanumeric runs), so both native sources agree on
 * what "the same title" means.
 */
internal const val PCCINEES_MIN_COVERAGE = 0.6

/** How many years the portal's `vod_year` may drift from TMDB's release year. */
internal const val PCCINEES_MAX_YEAR_DRIFT = 1

/** Accent- and punctuation-insensitive comparison form: `Amélie (2001)` → `amelie 2001`. */
internal fun ppcineesNormalizedTitle(value: String): String =
    NON_ALPHANUMERIC.replace(magisFoldDiacritics(value.lowercase()), " ").trim()

/** The best corroborated item of [items] for [titles], or `null` when none is close enough. */
internal fun ppcineesSelectItem(
    items: List<PpcineesVodItem>,
    titles: List<String>,
    year: Int?,
): PpcineesVodItem? {
    if (items.isEmpty()) return null
    val wanted = titles.map { it.trim() }.filter { it.isNotEmpty() }
    if (wanted.isEmpty()) return null
    val wantedTokens = wanted.map { magisTokens(it) }.filter { it.isNotEmpty() }
    // A title with no token of 3+ characters ("x 12") carries no evidence at all.
    if (wantedTokens.isEmpty()) return null
    val wantedNames = wanted.map { ppcineesNormalizedTitle(it) }.toSet()

    return items
        .mapNotNull { item -> scored(item, wantedTokens, wantedNames, year) }
        .maxWithOrNull(compareBy { it.second })
        ?.first
}

/** [item] with its score, or `null` when the item fails a gate. Higher scores win. */
private fun scored(
    item: PpcineesVodItem,
    wantedTokens: List<Set<String>>,
    wantedNames: Set<String>,
    year: Int?,
): Pair<PpcineesVodItem, Double>? {
    val itemTokens = magisTokens(item.name)
    val coverage = wantedTokens.maxOfOrNull { wanted ->
        wanted.count { itemTokens.contains(it) }.toDouble() / wanted.size
    } ?: 0.0
    if (coverage < PCCINEES_MIN_COVERAGE) return null

    val itemYear = item.year.trim().take(4).toIntOrNull()
    if (year != null && itemYear != null && abs(itemYear - year) > PCCINEES_MAX_YEAR_DRIFT) return null

    val exactName = if (ppcineesNormalizedTitle(item.name) in wantedNames) EXACT_NAME else 0.0
    val exactYear = if (year != null && itemYear == year) EXACT_YEAR else 0.0
    return item to (exactName + coverage + exactYear)
}

/** Weights that keep the ordering of the rules readable: name, then coverage, then year. */
private const val EXACT_NAME = 1000.0
private const val EXACT_YEAR = 10.0

private val NON_ALPHANUMERIC = Regex("[^a-z0-9]+")
