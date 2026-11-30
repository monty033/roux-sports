package net.montycasa.roux.domain.model

/**
 * A football club's season statistics, in the feed's own category and stat order.
 *
 * The feed answers eleven categories for a club, each a list of season values. [seasonLabel] is the season the reader
 * asked for, taken from the feed's `requestedSeason` rather than its `season`: the two agree in the captures, but the
 * requested one is the answer to the question the page put.
 *
 * There is no league table behind these numbers. Football's statistics endpoint carries no leaders feed, so a rank is
 * not part of this type rather than a missing field on each line.
 */
data class NflTeamStatistics(
    val team: TeamRef,
    val seasonLabel: String? = null,
    val categories: List<NflStatCategory> = emptyList(),
)

/** One category of a club's statistics (`Passing`, `Rushing`, …), as the feed orders and names it. */
data class NflStatCategory(
    /** The feed's stable category key (`passing`), for anything that must not depend on display wording. */
    val name: String,
    /** The feed's heading for the category (`Passing`), which the tab prints unchanged. */
    val displayName: String,
    val stats: List<NflStatLine> = emptyList(),
)

/**
 * One stat line, limited to what the tab shows.
 *
 * [value] is the feed's `displayValue`, not its numeric `value`: eleven of the captured lines are compounds such as
 * `205-324` whose numeric field is absent, and the display text is the only value every line carries.
 */
data class NflStatLine(
    val label: String,
    /** The feed's abbreviation (`CMP%`), kept for callers that need a stable, compact identifier. */
    val abbreviation: String,
    val value: String,
    /**
     * The feed's per-game wording, or null when it states none. Null is silence, not zero: the tab draws no second
     * line rather than a `per game 0`.
     */
    val perGameValue: String? = null,
)
