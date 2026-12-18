package net.montycasa.roux.domain.model

import kotlin.time.Instant

/**
 * One round of the football postseason, as the calendar labels it.
 *
 * The round is a label, never a week number: the calendar numbers the postseason differently in different
 * years (2026 runs Wild Card 1 through Super Bowl 4; 2025 inserts a Pro Bowl at 4 and puts the Super Bowl
 * at 5), so assembly reads the label and never the number. `Pro Bowl` is deliberately not a value here.
 */
enum class NflBracketRound {
    WILD_CARD,
    DIVISIONAL,
    CONFERENCE_CHAMPIONSHIP,
    SUPER_BOWL,
}

/** One club's place among its conference's playoff seeds: its seed (1-7) and the club itself. */
data class NflBracketSeed(
    val seed: Int,
    val team: TeamRef,
)

/**
 * One side of a bracket matchup.
 *
 * A club the feed named is [Known], carrying the seed standings give it when they give it one: a club missing
 * from standings is still [Known] with a null seed, because its game is real even though its seed is not
 * known. [Tbd] is the feed's placeholder side - both sides of an undecided game, and every side of a round
 * still waiting on its winners.
 */
sealed interface NflBracketSlot {
    /** The seed standings state for this side, or null when standings state none for it. Always null for [Tbd]. */
    val seed: Int?

    /** A named club and the seed it carries, if any. */
    data class Known(
        val team: TeamRef,
        override val seed: Int? = null,
    ) : NflBracketSlot

    /** A side nobody has been named for yet. */
    data object Tbd : NflBracketSlot {
        override val seed: Int? = null
    }
}

/**
 * One bracket game: who plays whom, where it stands, and whether its kickoff may be shown.
 *
 * [conference] is the conference the game belongs to, joined from standings by abbreviation - the scoreboard
 * carries neither seed nor conference. The Super Bowl is the exception: it is a neutral site and its
 * `homeAway` is only a designation, so its [conference] is null however its sides are designated.
 *
 * [gameId] is null for a matchup no feed game stands behind - a projected pairing derived from seeds, or a
 * placeholder for a round still waiting on its winners - and the feed game's id otherwise, which is what a
 * decided game taps through to. [state] and the scores are the feed game's, or null when there is no feed
 * game, and [winnerTeam] is set only for a final game with a higher score on one side.
 *
 * [kickoffIsPlaceholder] marks a kickoff that must never be drawn as a time: a synthetic matchup has none,
 * a matchup still waiting for at least one side has none worth showing (the feed stamps undecided games at
 * midnight Eastern, `05:00Z` in January), and a named game stamped at midnight Eastern is the same
 * placeholder. [kickoff] keeps the feed's stamp either way, so the flag - not its absence - is what a
 * screen reads before it prints a time.
 */
data class NflBracketMatchup(
    val round: NflBracketRound,
    val conference: NflConference?,
    val home: NflBracketSlot,
    val away: NflBracketSlot,
    val gameId: GameId? = null,
    val state: GameState? = null,
    val homeScore: Int? = null,
    val awayScore: Int? = null,
    val winnerTeam: TeamRef? = null,
    val kickoff: Instant? = null,
    val kickoffIsPlaceholder: Boolean = true,
)

/**
 * One round's games in one conference (or, for the Super Bowl, the round itself).
 *
 * [isAvailable] is false when the round's week could not be read - no fresh copy and no cached copy - in
 * which case [games] is empty and the rest of the bracket still renders. It is true when the week was read,
 * or, for a projected Wild Card, when the pairings were derived from standings instead.
 */
data class NflBracketRoundSection(
    val round: NflBracketRound,
    val games: List<NflBracketMatchup> = emptyList(),
    val isAvailable: Boolean = true,
)

/**
 * One conference's bracket: its playoff seeds 1-7 in seed order, and its rounds in the order they are played
 * (Wild Card, Divisional, Conference Championship). The first seed's bye is visible as its absence from the
 * Wild Card games.
 */
data class NflBracketConference(
    val conference: NflConference,
    val seeds: List<NflBracketSeed> = emptyList(),
    val rounds: List<NflBracketRoundSection> = emptyList(),
)

/**
 * The whole postseason picture: both conferences, then the Super Bowl.
 *
 * [projected] is true when no postseason game available to assembly names a club yet, so the Wild Card
 * pairings are derived from the current seeds (2v7, 3v6, 4v5, the 1 seed on a bye) instead of read from
 * games: before the playoffs, that derivation is the bracket. Once any postseason club is named the flag
 * clears and every matchup is a feed game or a placeholder for a round still to come.
 *
 * Advancement is layout order only. The feed names no slot in a later round after the club that fills it
 * until it fills it, so assembly invents no linkage a game does not state: a later round's named sides are
 * the clubs that game itself lists.
 */
data class NflBracket(
    val projected: Boolean,
    val conferences: List<NflBracketConference>,
    val superBowl: NflBracketRoundSection,
)
