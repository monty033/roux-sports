package net.montycasa.roux.domain.model

/**
 * One week of one NFL season type, named the way the scoreboard's `seasontype` and `week` parameters name it.
 *
 * Season types are the feed's: 1 preseason, 2 regular season, 3 postseason. The week number is the calendar
 * entry's `value`, never the number in its label - "Preseason Week 1" is week 2, because the Hall of Fame
 * Weekend before it is week 1.
 */
data class NflWeekId(
    val seasonType: Int,
    val week: Int,
) {
    /** The stable key this week is held and filed under, e.g. `2-14` for regular-season week 14. */
    val key: String get() = "$seasonType-$week"

    companion object {
        /** The week a [key] names, or null when it is not one this class writes. */
        fun fromKey(key: String): NflWeekId? {
            val parts = key.split("-", limit = 2)
            if (parts.size != 2) return null
            val seasonType = parts[0].toIntOrNull() ?: return null
            val week = parts[1].toIntOrNull() ?: return null
            if (seasonType !in 1..3 || week < 1) return null
            return NflWeekId(seasonType, week)
        }
    }
}

/**
 * One calendar week as the feed lists it: its label and the range it covers, with the game days inside it.
 *
 * [startDate] and [endDate] are the range's first and last Eastern dates (`America/New_York`), as ISO
 * `YYYY-MM-DD` strings. Adjacent weeks share the Wednesday between them: one range ends at 02:59 Eastern
 * that morning and the next starts at 03:00, so both state that Wednesday. A caller choosing between them
 * for a date takes the later week - the one that has started.
 */
data class NflWeekInfo(
    val id: NflWeekId,
    val label: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val gameDays: List<DateIndexEntry> = emptyList(),
) {
    /** Every game in the week, as its game days count them. */
    val numberOfGames: Int get() = gameDays.sumOf { it.numberOfGames }

    /** Whether [date] (ISO `YYYY-MM-DD`) falls in this week's range. A week with no stated range contains nothing. */
    fun contains(date: String): Boolean {
        val start = startDate ?: return false
        val end = endDate ?: return false
        return date >= start && date <= end
    }
}

/** One week's games, whole: every game of the week, on every day of it. */
data class NflWeekPage(
    val id: NflWeekId,
    val games: List<Game>,
    val droppedCount: Int = 0,
)

/**
 * One of this calendar's postseason weeks, identified by its calendar [label] rather than its week number -
 * the numbers shift between years (2025's Pro Bowl week pushes the Super Bowl to 5), so the label is the
 * only stable name a round has.
 *
 * [games] is null when the week could not be read at all: no fresh copy arrived and no cached copy exists.
 * That round is unavailable, and every other week still renders. An empty but non-null list is a week that
 * was read and holds no games. The Pro Bowl week is excluded before this type is built: it is not a bracket
 * round, and asking for it would spend a request on an exhibition. Season types other than postseason never
 * appear here.
 */
data class NflPostseasonWeek(
    val id: NflWeekId,
    val label: String? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val games: List<Game>? = null,
)

/**
 * The weeks around a center week, fetched or read from cache, with the games each of them holds.
 *
 * [weeks] is in calendar order - preseason, regular season, then postseason, each in its own order, so a
 * week's neighbors here are its neighbors in time across a season-type boundary. [currentWeekId] is the week
 * whose range contains the moment the window was asked for, or the next week when asked for between weeks;
 * null after the last indexed week, which is the off season. [gamesByWeekId] holds an entry, possibly empty,
 * for every week whose games are known; a week that could not be read has no entry rather than an empty one.
 */
data class NflWeekWindow(
    val weeks: List<NflWeekInfo>,
    val currentWeekId: NflWeekId?,
    val gamesByWeekId: Map<String, List<Game>> = emptyMap(),
)
