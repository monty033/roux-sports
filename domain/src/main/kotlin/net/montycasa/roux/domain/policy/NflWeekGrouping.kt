package net.montycasa.roux.domain.policy

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.TeamKey

/** One Eastern day of an NFL week, with that day's games in the order a day's rows take. */
data class NflGameDayGroup(
    val date: String,
    val games: List<Game>,
)

/**
 * Groups one NFL week's games under the days they are played on.
 *
 * A game's day is its kickoff in `America/New_York`, the same rule the week index builds its game days by:
 * ESPN files kickoffs in UTC, and the Sunday-night game is stamped on the following UTC day (01:20Z Monday
 * is 20:20 Sunday in New York), so a UTC date part would put that game under Monday. Groups come in day
 * order; within a day the games keep [ScoresOrdering]'s order - live first, then favorites, then kickoff -
 * which is the order a single day's list applies today. A game whose kickoff cannot be read falls back to
 * the date the feed filed it under; a game with neither sits in a group with no date, last.
 */
object NflWeekGrouping {
    /** Where a game's day is taken. The Sunday-night case pins this: 01:20Z Monday is still Sunday here. */
    private val GAME_DAY_ZONE = TimeZone.of("America/New_York")

    fun group(
        games: List<Game>,
        favorites: Set<TeamKey> = emptySet(),
    ): List<NflGameDayGroup> =
        games
            .groupBy { gameDayOf(it).orEmpty() }
            .entries
            .sortedBy { (date, _) -> if (date.isEmpty()) "9999-99-99" else date }
            .map { (date, dayGames) -> NflGameDayGroup(date, ScoresOrdering.order(dayGames, favorites)) }

    /** The Eastern day a game is played on, or null when neither its kickoff nor its filed date can be read as one. */
    fun gameDayOf(game: Game): String? =
        game.startTimeUtc
            ?.toLocalDateTime(GAME_DAY_ZONE)
            ?.date
            ?.toString()
            ?: game.date.takeIf { ISO_DATE.matches(it) }

    private val ISO_DATE = Regex("""\d{4}-\d{2}-\d{2}""")
}
