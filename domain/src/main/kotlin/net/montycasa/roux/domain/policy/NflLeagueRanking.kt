package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.TeamKey

/**
 * The four figures the football standings state that can be ranked, in the order the tab shows them.
 *
 * [higherIsBetter] is the direction a rank counts in: points against is better when it is lower, so a rank of 1
 * means the fewest conceded, not the most. [valueFor] is null when the row does not state the figure, and such a
 * row is neither ranked nor counted against anyone.
 *
 * Win percentage arrives as the feed's display string (".900"). It is read here with the same parse the league
 * order uses, and a string that does not parse is treated as absent rather than as zero.
 */
enum class NflRankMetric(
    val higherIsBetter: Boolean,
    val valueFor: (NflStandingRow) -> Double?,
) {
    PointsFor(higherIsBetter = true, valueFor = { it.pointsFor?.toDouble() }),
    PointsAgainst(higherIsBetter = false, valueFor = { it.pointsAgainst?.toDouble() }),
    PointDifferential(higherIsBetter = true, valueFor = { it.differential?.toDouble() }),
    WinPercent(higherIsBetter = true, valueFor = { it.winPercent?.toDoubleOrNull() }),
}

/**
 * One football club's place among every club the standings tables state, computed from the whole set of tables.
 *
 * The contract is hockey's [LeagueRanking] shape because the screen is the same shape: [clubCount] is the "of 32",
 * [rankOf] gives a competition rank (one plus the number of clubs strictly better, so `1, 2, 2, 4`), and
 * [barFractionOf] turns that rank into a share of the track. A club with no value for a metric has no rank for it,
 * and a missing value anywhere in the tables never counts against anyone.
 *
 * [row] is the club's own line, so a screen can print the value beside its rank without looking it up again.
 */
class NflLeagueRanking private constructor(
    private val rows: List<NflStandingRow>,
    /** The club being ranked, so the screen can print its own value beside its ranks. */
    val row: NflStandingRow,
) {
    /** The number of rows ranked; a rank is always between 1 and this. */
    val clubCount: Int get() = rows.size

    /** The club's rank for [metric], or null when it has no value for it. */
    fun rankOf(metric: NflRankMetric): Int? {
        val mine = metric.valueFor(row) ?: return null
        val better =
            rows.count { other ->
                val theirs = metric.valueFor(other) ?: return@count false
                if (metric.higherIsBetter) theirs > mine else theirs < mine
            }
        return better + 1
    }

    /**
     * The length of the rank bar for [metric] as a fraction of its track: `(clubCount - rank + 1) / clubCount`,
     * so rank 1 fills the track and the last place is `1 / clubCount`. Tied clubs share a rank and so a length.
     * Null when the club has no rank for [metric], and such a row draws no bar.
     */
    fun barFractionOf(metric: NflRankMetric): Float? {
        val rank = rankOf(metric) ?: return null
        return (clubCount - rank + 1).toFloat() / clubCount
    }

    companion object {
        /**
         * The ranking for [club] across [tables], or null when no table states the club.
         *
         * A null here is a real answer - a club absent from the standings cannot be ranked - and must not be read
         * as a club with zeros. If the tables repeat a club, the first row with it is used.
         */
        fun of(
            tables: List<NflStandingTable>,
            club: TeamKey,
        ): NflLeagueRanking? {
            val rows = tables.flatMap { it.rows }
            val row = rows.firstOrNull { it.team.key == club } ?: return null
            return NflLeagueRanking(rows, row)
        }
    }
}
