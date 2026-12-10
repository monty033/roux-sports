package net.montycasa.roux.data.nfl

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import net.montycasa.roux.data.nfl.dto.NflCalendarGroupDto
import net.montycasa.roux.data.nfl.dto.NflScoreboardDto
import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.model.DateIndexEntry
import kotlin.time.Instant

/** One week of one season type, named the way the scoreboard's `seasontype` and `week` parameters name it. */
internal data class NflWeekRef(
    val seasonType: Int,
    val week: Int,
) {
    /** The cache id this week is filed under, e.g. `2-11` for regular-season week 11. */
    val cacheId: String get() = "$seasonType-$week"
}

/** One calendar week: its season type and week number, its label, and the range the feed gives it. */
internal data class NflCalendarWeek(
    val ref: NflWeekRef,
    val label: String?,
    val start: Instant?,
    val end: Instant?,
)

/**
 * Turns a whole-week NFL scoreboard into the sparse list of game days a day strip swipes between, and reads the
 * season calendar every scoreboard carries so a week's neighbors can be found across season types.
 *
 * A game's day is its kickoff in `America/New_York`. ESPN files kickoffs in UTC, and the Sunday-night game is
 * stamped on the following UTC day (01:20Z Monday is 20:20 Sunday in New York), so a UTC date part would invent
 * a Monday game that was played on Sunday night and leave a phantom day in the index. Only days with at least
 * one game are reported, each with its count: an NFL week is Thursday, Sunday and Monday, and the empty days
 * between them are not game days to swipe to.
 */
internal object NflWeekIndex {
    /** Where a game's day is taken. The Sunday-night case pins this: 01:20Z Monday is still Sunday here. */
    private val GAME_DAY_ZONE = TimeZone.of("America/New_York")

    /** Season types that carry weeks. The off season (4) is a range with no entries and is never indexed. */
    private val INDEXED_SEASON_TYPES = 1..3

    /** A kickoff or calendar boundary written to the minute, with no seconds: `2026-11-22T18:00Z`. */
    private val MINUTE_PRECISION = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}Z""")

    private val feedJson =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    /**
     * The game days of one week payload: one entry per Eastern day that has a game, with that day's count.
     *
     * An event whose kickoff cannot be read contributes no day rather than a guessed one. An empty week is a
     * successful empty index, not a failure: a week can legitimately hold no games yet (the postseason's
     * placeholder slate aside, a week past the season's end answers with no events at all).
     */
    fun gameDays(json: String): ParseResult<List<DateIndexEntry>> {
        val scoreboard =
            try {
                feedJson.decodeFromString<NflScoreboardDto>(json)
            } catch (exception: SerializationException) {
                return ParseResult.Failure("NFL week scoreboard decoding failed: ${exception.message}")
            }

        val wireEvents =
            scoreboard.events
                ?: return ParseResult.Failure("NFL week scoreboard mapping failed: missing events field")

        val counts =
            wireEvents
                .mapNotNull { event -> event.date.toInstantOrNull() }
                .groupBy { kickoff -> kickoff.toLocalDateTime(GAME_DAY_ZONE).date.toString() }
                .mapValues { (_, kickoffs) -> kickoffs.size }

        return ParseResult.Success(
            counts.entries
                .sortedBy { (date, _) -> date }
                .map { (date, count) -> DateIndexEntry(date, count) },
        )
    }

    /**
     * The calendar weeks of one payload, in the order the feed lists them: preseason, regular season, then
     * postseason, each in its own order. That order is the season's order, so a week's neighbors in this list
     * are its neighbors in time - including across a season-type boundary.
     */
    fun calendarWeeks(json: String): List<NflCalendarWeek> {
        val scoreboard =
            try {
                feedJson.decodeFromString<NflScoreboardDto>(json)
            } catch (_: SerializationException) {
                return emptyList()
            }
        return weeksOf(scoreboard.leagues?.firstOrNull()?.calendar)
    }

    /** The week a payload itself belongs to, from its own `season.type` and `week.number`, or null when it states neither. */
    fun weekOf(json: String): NflWeekRef? {
        val scoreboard =
            try {
                feedJson.decodeFromString<NflScoreboardDto>(json)
            } catch (_: SerializationException) {
                return null
            }
        val seasonType = scoreboard.season?.type?.takeIf { it in INDEXED_SEASON_TYPES } ?: return null
        val week = scoreboard.week?.number?.takeIf { it >= 1 } ?: return null
        return NflWeekRef(seasonType, week)
    }

    /**
     * The weeks of a decoded calendar, flattened across the indexed season types.
     *
     * The week number is each entry's `value`, never the number in its label: "Preseason Week 1" has value
     * `"2"` because the Hall of Fame Weekend before it is week 1, and asking for `seasontype=1&week=1` would
     * return that weekend's single game instead. An entry whose value is not a number names no week ESPN
     * answers to, so it is skipped rather than guessed at.
     */
    fun weeksOf(calendar: List<NflCalendarGroupDto>?): List<NflCalendarWeek> =
        calendar
            .orEmpty()
            .filter { group -> group.value?.toIntOrNull() in INDEXED_SEASON_TYPES }
            .flatMap { group ->
                val seasonType = group.value!!.toInt()
                group.entries.orEmpty().mapNotNull { entry ->
                    val week = entry.value?.toIntOrNull()?.takeIf { it >= 1 } ?: return@mapNotNull null
                    NflCalendarWeek(
                        ref = NflWeekRef(seasonType, week),
                        label = entry.label,
                        start = entry.startDate.toInstantOrNull(),
                        end = entry.endDate.toInstantOrNull(),
                    )
                }
            }

    /**
     * The week whose range contains [instant], or - when [instant] falls between two weeks, or before the
     * first one - the next week to start after it. After the last indexed week there is no next week, so the
     * answer is null: that is the off season, which has no weeks to index.
     *
     * Ranges are inclusive at both ends as the feed writes them (one week ends `07:59Z`, the next starts
     * `08:00Z`), so the minute between two ranges is the only gap this "next week" rule has to cover.
     */
    fun weekAt(
        weeks: List<NflCalendarWeek>,
        instant: Instant,
    ): NflCalendarWeek? =
        weeks.firstOrNull { week ->
            week.start != null && week.end != null && instant >= week.start && instant <= week.end
        } ?: weeks.firstOrNull { week -> week.start != null && instant < week.start }

    /**
     * The week a day belongs to, for a caller holding an ISO `YYYY-MM-DD` date rather than an instant.
     *
     * The date is read at midday UTC. Calendar ranges turn over in the early UTC morning (07:00Z or 08:00Z,
     * 03:00 in New York), so midday on the turn-over Wednesday already belongs to the week that is starting,
     * and every game day - Thursday through Monday - sits well inside its own week either way. An unreadable
     * date belongs to no week.
     */
    fun weekOn(
        weeks: List<NflCalendarWeek>,
        date: String,
    ): NflCalendarWeek? {
        val midday = runCatching { Instant.parse("${date.trim()}T12:00:00Z") }.getOrNull() ?: return null
        return weekAt(weeks, midday)
    }

    /**
     * [center] and the [weeksBefore] weeks before it and [weeksAfter] weeks after it, in calendar order,
     * clipped at the ends of the indexed season. Because the calendar lists the season types back to back,
     * the last preseason week's successor here is regular-season week 1, and the last regular week's is the
     * first postseason week - no season-type arithmetic anywhere else.
     */
    fun window(
        weeks: List<NflCalendarWeek>,
        center: NflCalendarWeek,
        weeksBefore: Int,
        weeksAfter: Int,
    ): List<NflCalendarWeek> {
        val index = weeks.indexOf(center)
        if (index < 0) return emptyList()
        val from = (index - weeksBefore.coerceAtLeast(0)).coerceAtLeast(0)
        val to = (index + weeksAfter.coerceAtLeast(0)).coerceAtMost(weeks.lastIndex)
        return weeks.subList(from, to + 1)
    }

    /**
     * A feed timestamp as an instant, when the feed states one that can be read.
     *
     * ESPN writes kickoffs and calendar boundaries as `2026-11-22T18:00Z`, with no seconds, which an ISO
     * instant parser rejects. The seconds are added back rather than the time being dropped, the same
     * reading the scoreboard adapter gives a kickoff.
     */
    private fun String?.toInstantOrNull(): Instant? {
        val raw = this?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withSeconds =
            if (MINUTE_PRECISION.matches(raw)) "${raw.dropLast(1)}:00Z" else raw

        return runCatching { Instant.parse(withSeconds) }.getOrNull()
    }
}
