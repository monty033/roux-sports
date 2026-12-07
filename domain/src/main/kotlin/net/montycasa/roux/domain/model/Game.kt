package net.montycasa.roux.domain.model

import kotlin.time.Instant

/** An opaque identifier for a game in its league's feed; the same value can name different games in different leagues. */
data class GameId(
    val league: League,
    val value: String,
) {
    /**
     * The key this game's notification ledger is stored under.
     *
     * A football id carries its league prefix (`nfl:401873107`) because an ESPN event id and an NHL game id are
     * separate namespaces that could collide. Hockey keeps its bare id: the ledger it already wrote is read back
     * unchanged, so an upgrade cannot orphan a row and re-announce a game the previous build had announced.
     */
    val ledgerKey: String get() = if (league == League.NFL) "${league.id}:$value" else value

    companion object {
        /**
         * Reads a key in the form [ledgerKey] writes: a league prefix names that league's game, and a key without
         * one is hockey's.
         *
         * Hockey's ids are unprefixed because that is what earlier builds wrote into the ledger - and, through the
         * same key, into the input of every watch already queued on a phone. A build that could not read them back
         * would forget what it had announced, so an unqualified key is read as hockey and never as a guess.
         */
        fun fromKey(key: String): GameId {
            for (league in League.entries) {
                val prefix = "${league.id}:"
                if (key.startsWith(prefix)) return GameId(league, key.removePrefix(prefix))
            }
            return GameId(League.NHL, key)
        }
    }
}

/** The feed's lifecycle status, including values the application does not yet recognise. */
sealed interface GameState {
    /** A game in progress, optionally flagged as critical by the feed. */
    data class Live(
        val critical: Boolean = false,
    ) : GameState

    /** A future game awaiting pregame coverage. */
    data object Scheduled : GameState

    /** A game in its pregame phase. */
    data object Pre : GameState

    /** A completed game, including one marked officially finished. */
    data object Final : GameState

    /** An unrecognised status preserved exactly as received for adapter diagnostics. */
    data class Unknown(
        val raw: String,
    ) : GameState

    companion object {
        /** Matches trimmed feed codes case-sensitively; unknown inputs remain [Unknown] unchanged. */
        fun fromFeed(raw: String): GameState =
            when (raw.trim()) {
                "LIVE" -> Live()
                "CRIT" -> Live(critical = true)
                "FUT" -> Scheduled
                "PRE" -> Pre
                "FINAL", "OFF" -> Final
                else -> Unknown(raw)
            }
    }
}

/** Whether a game ended in regulation, overtime, or a shootout. */
enum class FinalKind {
    REG,
    OT,
    SO,
    ;

    companion object {
        /** Matches trimmed feed codes case-sensitively; missing or unrecognised values return null. */
        fun from(raw: String?): FinalKind? = entries.firstOrNull { it.name == raw?.trim() }
    }
}

/**
 * The current period and its remaining clock, when supplied by the feed.
 *
 * The adapter maps periodDescriptor.number to [ordinal], periodDescriptor.periodType to [periodType],
 * clock.timeRemaining (mm:ss) to [clock], and clock.inIntermission to [inIntermission]. Absent
 * descriptors/clocks on future games must not require invented values.
 */
data class PeriodInfo(
    val ordinal: Int,
    /** Raw feed token (REG/OT/SO), not display text; the UI must map it for display. */
    val periodType: String?,
    val clock: String?,
    val inIntermission: Boolean = false,
    /**
     * Feed clock.running; null when the clock is absent. This is the only reliable in-progress
     * signal: finished games keep their period and can keep a non-zero remaining time.
     */
    val running: Boolean? = null,
)

/**
 * A playoff series' state after this game, from the score feed's `seriesStatus`.
 *
 * Only the score feed carries it, and only for playoff games; a regular-season game has none. A malformed
 * `seriesStatus` is treated as absent rather than dropping the game it belongs to.
 */
data class SeriesStatus(
    val round: Int? = null,
    val seriesTitle: String? = null,
    val neededToWin: Int? = null,
    val topSeedTeamAbbrev: String? = null,
    val topSeedWins: Int? = null,
    val bottomSeedTeamAbbrev: String? = null,
    val bottomSeedWins: Int? = null,
    val gameNumberOfSeries: Int? = null,
)

/**
 * Where a football game stands on its current snap, from the scoreboard's `situation`.
 *
 * Only a live game carries one. The feed states no down between plays — after a score, on a kickoff, during a
 * timeout — so an unusable down is dropped rather than drawn as a down that does not exist. A [distance] of zero is
 * goal to go, which is how the feed states it.
 */
data class FootballSituation(
    /** 1-4 while a play is pending; null when the feed states no real down. */
    val down: Int? = null,
    /** Yards to go; zero means goal to go. Null whenever [down] is. */
    val distance: Int? = null,
    /** The team in possession, as the abbreviation this payload uses for it. */
    val possession: String? = null,
    /** True inside the opponent's twenty. */
    val redZone: Boolean = false,
)

/** A day's matchup, with optional scores and progress details from the NHL feed. */
data class Game(
    val id: GameId,
    val date: String, // NHL gameDate, in ISO YYYY-MM-DD format.
    val state: GameState,
    val home: TeamRef,
    val away: TeamRef,
    val homeScore: Int? = null,
    val awayScore: Int? = null,
    val finalKind: FinalKind? = null,
    val period: PeriodInfo? = null,
    /** Parsed feed startTimeUTC instant; null when the start time is absent or unreadable. */
    val startTimeUtc: Instant? = null,
    /** Null means unavailable; a supplied zero is a real shot count. */
    val homeShots: Int? = null,
    val awayShots: Int? = null,
    /**
     * Where the game can be watched, from the same day feed. An upcoming card shows these instead of a
     * shot count; a finished one has no use for them, so they ride along rather than being fetched.
     */
    val broadcasts: List<Broadcast> = emptyList(),
    /** Overtime periods played, from `gameOutcome.otPeriods`; null when the feed omits it. */
    val otPeriods: Int? = null,
    /** Playoff series standing after this game; null outside the playoffs or when it did not decode. */
    val series: SeriesStatus? = null,
    /**
     * The playoff round this game belongs to, as the feed words it ("Wild Card", "Divisional"). Null in the regular
     * season, and null when the feed omits it.
     */
    val roundLabel: String? = null,
    /** Down and distance for a football game in progress; null for every other league and every other state. */
    val football: FootballSituation? = null,
) {
    // Validation of feed identifiers, dates, and missing or unexpected values belongs
    // to the adapter layer; these value types do not reject messy NHL data.
    val isLive: Boolean get() = state is GameState.Live
}

/** The number of games advertised for an ISO YYYY-MM-DD date in the feed's date index. */
data class DateIndexEntry(
    val date: String,
    val numberOfGames: Int,
)

/** A scoreboard for an ISO YYYY-MM-DD date, with navigation and the adapter's dropped-game count. */
data class ScoreDay(
    val date: String,
    val games: List<Game>,
    val dateIndex: List<DateIndexEntry>,
    val droppedCount: Int,
    /** The feed's previous game date, which may be weeks earlier in the off-season. */
    val previousGameDate: String? = null,
    /** The feed's next game date, which is the first preseason game in the off-season. */
    val nextGameDate: String? = null,
    /**
     * The NFL week this day belongs to. Null for the NHL, whose feed has no weeks, and null when the feed omits it.
     */
    val week: Int? = null,
)
