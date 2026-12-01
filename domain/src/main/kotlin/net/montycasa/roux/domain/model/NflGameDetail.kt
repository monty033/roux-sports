package net.montycasa.roux.domain.model

import kotlin.time.Instant

/**
 * One football game's page, from ESPN's single `summary` payload.
 *
 * Unlike hockey's page there is one endpoint, so this is one value rather than a [Loadable] per section. What the page
 * shows is only what the payload states: the hero carries each club's overall record when the feed sends one, the
 * quarter scores come from the header's line scores, and every team statistic is the feed's own display string beside
 * the numeric value its bar is drawn from.
 */
data class NflGameDetail(
    val status: NflGameStatus,
    val away: NflGameClub,
    val home: NflGameClub,
    /** The scoring plays, grouped by period and ordered by period, in payload order within each group. */
    val scoring: List<NflScoringQuarter> = emptyList(),
    /** The fixed subset of the boxscore's team statistics, in page order. A missing side is null, never zero. */
    val teamStats: List<NflTeamStatComparison> = emptyList(),
    /** One entry per club the feed named, in feed order. A club with no category keeps its empty entry. */
    val leaders: List<NflTeamLeaders> = emptyList(),
    /** Where it was played and who carried it. Empty when the feed states neither, and the card draws nothing. */
    val info: NflGameInfo = NflGameInfo(),
)

/**
 * The facts a game page states about itself, in the order hockey states them: the place, then the way to watch.
 *
 * A finished game's broadcast list is empty in the payload - the feed clears it once the game is over - so a card built
 * from this must hide when it has nothing rather than print "not available".
 */
data class NflGameInfo(
    val venueName: String? = null,
    val venueCity: String? = null,
    val broadcasts: List<NflBroadcast> = emptyList(),
) {
    val isEmpty: Boolean
        get() = venueName == null && broadcasts.isEmpty()
}

/** One carrier. [isNational] is the feed's own market call, which decides the order the networks are listed in. */
data class NflBroadcast(
    val network: String,
    val isNational: Boolean = false,
)

/**
 * One side of the scoreboard. [score] is null before the game has started and when the feed states none.
 *
 * [record] is the competitor's overall record exactly as the feed words it (`4-6`, `1-0`). Null when the feed states
 * none, so the hero omits the line rather than inventing `0-0`.
 */
data class NflGameClub(
    val team: TeamRef,
    val score: Int? = null,
    val record: String? = null,
    /** The header's line scores for this club, in payload order. Empty before kickoff. */
    val quarterScores: List<NflQuarterScore> = emptyList(),
    /** The boxscore's player tables for this club, in the feed's category order. */
    val playerTables: List<NflPlayerTable> = emptyList(),
)

/** One club's points in one quarter, as the feed states them. `period` 5+ is overtime. */
data class NflQuarterScore(
    val period: Int,
    val points: Int? = null,
)

/** One club's player-stat table: the feed's column headings and one line per athlete, in payload order. */
data class NflPlayerTable(
    val category: String,
    val labels: List<String>,
    val rows: List<NflPlayerLine> = emptyList(),
)

/**
 * One athlete's line. [values] is positional against the table's labels and prints whatever the feed states.
 *
 * [headshotUrl] is the summary athlete's own photo when it is on the authorized artwork host, so the game page draws the
 * same person the roster and player page do rather than inventing a path from the id.
 */
data class NflPlayerLine(
    val athleteId: String? = null,
    val athleteName: String,
    val values: List<String> = emptyList(),
    val headshotUrl: String? = null,
)

/**
 * Where the game stands, with the feed's own wording.
 *
 * [detail] is `status.type.detail` verbatim: `Final` or `Final/OT` on a finished game, and the feed's scheduled wording
 * otherwise. The page prints it as given; the only fallback it supplies is the generic word for the state when the feed
 * omitted the detail. A kickoff is carried as an instant because formatting it belongs to the screen, not to this
 * module.
 */
sealed interface NflGameStatus {
    val detail: String?

    data class Final(
        override val detail: String?,
    ) : NflGameStatus

    data class Live(
        override val detail: String?,
        /** The period number while the game is being played; null when the feed states none. */
        val period: Int? = null,
        val clock: String? = null,
    ) : NflGameStatus

    data class Scheduled(
        override val detail: String?,
        val startTimeUtc: Instant? = null,
    ) : NflGameStatus

    data class Unknown(
        override val detail: String?,
    ) : NflGameStatus
}

/** One quarter's scoring plays. [number] is the payload's `period.number`; 1-4 are regulation and 5+ overtime. */
data class NflScoringQuarter(
    val number: Int,
    val plays: List<NflScoringPlay>,
)

/**
 * One scoring play.
 *
 * [clock] is the feed's `clock.displayValue` (`"3:39"`), kept verbatim. [awayScore] and [homeScore] are the running
 * score immediately after the play, as published, never replayed from the plays before it.
 */
data class NflScoringPlay(
    val clock: String,
    val teamAbbrev: String,
    val isHome: Boolean,
    val text: String,
    val awayScore: Int? = null,
    val homeScore: Int? = null,
)

/**
 * One row of the fixed team-stat comparison.
 *
 * [name] is the feed's statistic name, which is what selects the row. [away] and [home] are the feed's `displayValue`
 * strings exactly as sent - `"8-17"` stays a ratio and `"31:35"` stays a clock - and a side the feed did not state is
 * null so the screen can leave it blank rather than print a zero.
 *
 * [awayValue] and [homeValue] are the feed's numeric `value` for the same row, used only to draw the comparison bar.
 * A side whose numeric value is absent is null, never zero: a bar at zero would state a comparison the feed did not.
 */
data class NflTeamStatComparison(
    val name: String,
    val away: String? = null,
    val home: String? = null,
    val awayValue: Double? = null,
    val homeValue: Double? = null,
)

/** One club's leaders, in the order the feed lists its categories. */
data class NflTeamLeaders(
    val teamAbbrev: String,
    val categories: List<NflLeaderCategory> = emptyList(),
)

/** One leader category. [displayName] is the feed's heading; [leaders] keeps its entries in payload order. */
data class NflLeaderCategory(
    val name: String,
    val displayName: String,
    val leaders: List<NflLeader> = emptyList(),
)

/** One athlete's line in a leader category. [displayValue] is printed verbatim. */
data class NflLeader(
    val athleteName: String,
    val displayValue: String,
    /**
     * The feed's athlete id, when it stated one. It is what opens the player page; a leader without an id still prints
     * its line but is not a tap target, rather than opening a page with no identity.
     */
    val athleteId: String? = null,
)
