package net.montycasa.roux.domain.repo

import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.NflBracket
import net.montycasa.roux.domain.model.NflPostseasonWeek
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflWeekId
import net.montycasa.roux.domain.model.NflWeekPage
import net.montycasa.roux.domain.model.NflWeekWindow
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.policy.NflBracketAssembly

/**
 * Reads one day's scoreboard, preferring the cache and falling back to the network.
 *
 * [loadDay] never throws for an ordinary network or parse problem: the failure is reported inside
 * the [Loadable] alongside whatever cached copy exists, so a cold start without a connection still
 * renders the last slate the app saw.
 *
 * [today] is passed in rather than read from a clock so "past", "today" and "future" are decided by
 * the caller's notion of the viewer's day, which is a display concern and not a property of the
 * data. It must be an ISO `YYYY-MM-DD` date, like [date].
 */
interface ScoresRepository {
    /**
     * The slate for [date].
     *
     * When a copy is fresh no request is made at all. When a copy exists but is not fresh, a request
     * is made and a failure returns the old copy marked stale rather than an error.
     */
    suspend fun loadDay(
        date: String,
        today: String,
    ): Loadable<ScoreDay>

    /**
     * Warms the days either side of [date] so paging sideways is instant.
     *
     * Only days without a fresh copy are fetched, failures are ignored - this is speculative work
     * and must never surface as an error - and no exception escapes.
     */
    suspend fun prefetchAdjacent(
        date: String,
        today: String,
    )

    /**
     * The slate for [date], requested even when a fresh copy already exists.
     *
     * [loadDay] deliberately answers a fresh cache without touching the network, which is right for
     * a poll tick and wrong for a pull-to-refresh: the user asking for the current slate knows
     * something the cache does not, and an immediate no-op reads as a broken gesture. A failure
     * still returns whatever copy exists, marked stale.
     *
     * The default body keeps existing implementations and test doubles compiling; it is the
     * cache-respecting load, and an implementation that cannot force should say so here.
     */
    suspend fun refreshDay(
        date: String,
        today: String,
    ): Loadable<ScoreDay> = loadDay(date, today)

    /**
     * The slate for [date] if a copy is already on disk, and null otherwise. Never makes a request.
     *
     * A screen showing the day either side needs content it has not been asked for yet. Reading the cache says
     * nothing about what the viewer wants, cannot disturb polling and cannot fail loudly, which is exactly the
     * contract for speculative work. The default answers null so an implementation that does not cache stays
     * honest rather than pretending to have a copy.
     */
    suspend fun cachedDay(
        date: String,
        today: String,
    ): ScoreDay? = null

    /**
     * The first regular-season game at or after [startDate], or null when it is not known yet.
     *
     * Walks the weekly schedule from [startDate], following each block's `nextStartDate`, and stops at
     * the earliest date carrying a `gameType 2` game. Preseason games never count. The answer is cached
     * per season for seven days, so a later launch does not walk the schedule again.
     *
     * This is speculative off-season information: a 404, a network failure, an unreadable body, an
     * exhausted walk or any other failure returns null. It never throws and never turns into an error
     * on Scores. The default answers null so simple implementations and test doubles stay honest.
     */
    suspend fun openingNight(startDate: String): String? = null

    /**
     * The sparse game days of the weeks around [date], each with that day's game count.
     *
     * One entry per day that has at least one game, in date order, with no zero-count days: a league that plays
     * only a few days a week (football: Thursday, Sunday, Monday) reports only those days, so a day strip can
     * swipe between game days directly instead of paging through empty ones. [date] is an ISO `YYYY-MM-DD` day;
     * the week it falls in is the center, and [weeksBefore] and [weeksAfter] widen the window by that many whole
     * weeks on either side - the defaults give the center week and its two neighbors. The screen asks for the
     * default window first, then extends it one week at a time by passing a day from the edge week it has reached
     * with a one-sided window (`weeksBefore = 1, weeksAfter = 0`). Week neighbors cross season types: the week
     * after the last preseason week is regular-season week 1.
     *
     * A cached week younger than a day is served without a request; [forceRefresh] (pull-to-refresh) refetches
     * the weeks in the window even then. A week that cannot be fetched contributes nothing rather than failing
     * the whole window, and an empty result means no indexed week applies - the off season has no weeks to index.
     * This method is the caller's explicit request for week coverage: it is never part of a day load, so a day
     * poll still costs exactly its one dated request.
     *
     * The default answers empty so implementations without a week index (hockey, whose feed reports its own
     * dense date index on every day) stay untouched.
     */
    suspend fun gameDaysAroundWeekOf(
        date: String,
        weeksBefore: Int = 1,
        weeksAfter: Int = 1,
        forceRefresh: Boolean = false,
    ): List<DateIndexEntry> = emptyList()

    /**
     * The calendar weeks around [date]'s week, with the games each of them holds.
     *
     * The week containing [date] is the center; [weeksBefore] and [weeksAfter] widen it by that many whole
     * weeks on either side, crossing season types the way [gameDaysAroundWeekOf] does. The window also names
     * the current week - the one whose range contains the moment it was asked for, or the next one when asked
     * for between weeks - which is not necessarily the center: a caller extending past an edge asks about an
     * edge week, and the current week is still today's. One cache entry per week serves this window, the
     * game-day index and [loadNflWeek]; a week younger than a day is served without a request, and
     * [forceRefresh] refetches regardless. A week that cannot be fetched contributes its calendar entry with
     * no games entry, rather than failing the window.
     *
     * This is the caller's explicit request for week coverage, never part of a poll: polling a week goes
     * through [loadNflWeek], which costs at most that week's one request.
     *
     * The default answers an empty window so implementations without weeks (hockey) stay untouched.
     */
    suspend fun nflWeekWindow(
        date: String,
        weeksBefore: Int = 1,
        weeksAfter: Int = 1,
        forceRefresh: Boolean = false,
    ): NflWeekWindow = NflWeekWindow(emptyList(), null)

    /**
     * One week's games, whole, preferring the cache and falling back to the network.
     *
     * The cache lifetime is the day freshness policy evaluated over the week's games (with football's
     * timing), bounded by the week index's day: a week with a live game, or a kickoff coming up, is refetched
     * at the live or kickoff pace, and a finished or far-off week lives up to twenty-four hours. [today] is
     * the caller's ISO day, and [weekStart]/[weekEnd] are the week's Eastern range as its calendar states it,
     * which together say whether the week is past, today's or future; either may be null when the caller
     * holds no range, in which case the games' own dates decide.
     *
     * When a copy is fresh no request is made at all, so a poll of a live week costs exactly one week
     * request per tick and nothing else - no dated request is made on this path. A failure returns whatever
     * copy exists, marked stale.
     *
     * The default answers missing so implementations without weeks stay honest.
     */
    suspend fun loadNflWeek(
        weekId: NflWeekId,
        today: String,
        weekStart: String? = null,
        weekEnd: String? = null,
        forceRefresh: Boolean = false,
    ): Loadable<NflWeekPage> = Loadable(null, net.montycasa.roux.domain.Freshness.Missing, null)

    /**
     * One week's games if a copy is already on disk, and null otherwise. Never makes a request, and never
     * distinguishes a known empty week from an unknown one beyond this: an empty list is a week read from
     * disk that holds no games, null is a week nobody has read.
     */
    suspend fun cachedNflWeek(weekId: NflWeekId): List<Game>? = null

    /**
     * This calendar's postseason weeks, in calendar order, each named by its calendar label.
     *
     * The weeks are the calendar's postseason entries - Wild Card through Super Bowl - with the Pro Bowl
     * week excluded where a calendar carries one, so no request is spent on it and no bracket round is ever
     * read off a week number: the numbers shift between calendar shapes (2025's Super Bowl is week 5, under
     * a Pro Bowl at 4), and the label is the only stable name a round has. [today] is the caller's ISO day;
     * it anchors which calendar is read, the current season's, since the week scoreboard ignores any season
     * asked for.
     *
     * Each week is read exactly as [loadNflWeek] reads it: the same per-week cache entry the week pages use,
     * so a week already cached for a week page costs no request here, and a cold load costs one request per
     * week - shared with any week page asking for the same week at the same moment - plus the one calendar
     * request a cold cache needs to learn which weeks exist. [forceRefresh] refetches every week regardless
     * of freshness, as a pull does. A week that cannot be read, fresh or from cache, comes back with null
     * games rather than failing the list: its round is unavailable and the rest still render. No calendar at
     * all - nothing cached and the feed unreachable - answers an empty list.
     *
     * The default answers empty so implementations without a postseason (hockey) stay untouched.
     */
    suspend fun loadNflPostseasonWeeks(
        today: String,
        forceRefresh: Boolean = false,
    ): List<NflPostseasonWeek> = emptyList()

    /**
     * The playoff bracket assembled from [loadNflPostseasonWeeks] joined with [standings].
     *
     * [standings] is the conference tables as the standings read states them - from its cache when fresh,
     * stale-marked beside its own error when not - and assembly takes them as given: it invents no seed or
     * conference the tables do not state. The bracket itself carries no freshness of its own; a round whose
     * week could not be read is unavailable inside it, and a screen that needs to say the picture is stale
     * reads that from the standings load it already shows. Before any postseason club is named the bracket
     * is projected from the standings' seeds; see `NflBracketAssembly`.
     *
     * The default body assembles over [loadNflPostseasonWeeks], so an implementation with weeks (football)
     * gets the bracket by overriding only that read, and one without (hockey) answers the empty bracket this
     * produces from no weeks - its behavior is unchanged because it never asks.
     */
    suspend fun loadNflBracket(
        today: String,
        standings: List<NflStandingTable>,
        forceRefresh: Boolean = false,
    ): NflBracket =
        NflBracketAssembly.assemble(
            loadNflPostseasonWeeks(today, forceRefresh),
            standings,
        )
}
