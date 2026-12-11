package net.montycasa.roux.domain.repo

import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.ScoreDay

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
     * Warms exactly [neighborDates], the game days either side of [date] in the caller's index.
     *
     * [prefetchAdjacent] warms the calendar days either side, which is right for a league that plays every day and
     * wrong for one that swipes between sparse game days: most of those fetches are empty days the pager can never
     * reach. A caller holding a sparse index passes that index's neighbors here instead, and an implementation with
     * such an index warms only those dates. Only dates without a fresh copy are fetched, failures are ignored and
     * no exception escapes, exactly as [prefetchAdjacent] promises.
     *
     * The default body delegates to [prefetchAdjacent], so an implementation without a sparse index (hockey) keeps
     * its calendar warming untouched. An empty [neighborDates] means the caller holds no index day to reach, and
     * the sparse implementation answers it by warming nothing rather than falling back to calendar days.
     */
    suspend fun prefetchNeighborDays(
        date: String,
        today: String,
        neighborDates: List<String>,
    ) {
        prefetchAdjacent(date, today)
    }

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
}
