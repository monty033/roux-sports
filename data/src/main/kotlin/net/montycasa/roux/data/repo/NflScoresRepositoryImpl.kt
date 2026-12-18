package net.montycasa.roux.data.repo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.montycasa.roux.data.cache.CacheKey
import net.montycasa.roux.data.cache.CacheKind
import net.montycasa.roux.data.cache.ResponseCache
import net.montycasa.roux.data.net.ApiResult
import net.montycasa.roux.data.net.EspnApi
import net.montycasa.roux.data.net.EspnHostNotAllowedException
import net.montycasa.roux.data.net.RateLimited
import net.montycasa.roux.data.nfl.NflCalendarWeek
import net.montycasa.roux.data.nfl.NflScoreboardAdapter
import net.montycasa.roux.data.nfl.NflWeekIndex
import net.montycasa.roux.data.nfl.NflWeekRef
import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.Cached
import net.montycasa.roux.domain.FetchOutcome
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.DateIndexEntry
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.NflPostseasonWeek
import net.montycasa.roux.domain.model.NflWeekId
import net.montycasa.roux.domain.model.NflWeekInfo
import net.montycasa.roux.domain.model.NflWeekPage
import net.montycasa.roux.domain.model.NflWeekWindow
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.policy.DayRelation
import net.montycasa.roux.domain.policy.DaySlate
import net.montycasa.roux.domain.policy.FreshnessPolicy
import net.montycasa.roux.domain.policy.LeagueTiming
import net.montycasa.roux.domain.repo.ScoresRepository
import okio.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * Cache-first NFL scoreboard loader, the NFL counterpart of the NHL scores repository.
 *
 * The same order applies: a fresh cache means no request at all, a stale cache means request-then-fall-back-to-it,
 * and only a failure with nothing cached is allowed to surface as an error. NFL days live under their own cache kind
 * so an NHL day and an NFL day can never evict or be read as each other.
 *
 * A blocked ESPN host and a 429 stay answers rather than faults: the first must not become a silent
 * offline retry loop, and the second carries the pause the poller needs.
 *
 * A live NFL game still maps to [GameState.Unknown] until step 3.2c, so [slateOf] counts nothing as live
 * and a game in progress takes the kickoff-bounded lifetime rather than the 25-second live one. That is
 * the state mapping's gap, not this loader's, and it closes when the adapter learns the live states.
 *
 * [ScoresRepository.openingNight] is left at the interface default (null) on purpose: the NFL opening night comes from
 * the week index in step 3.4, and answering null until then is honest rather than guessing from a single dated
 * scoreboard.
 */
internal class NflScoresRepositoryImpl(
    private val api: EspnApi,
    private val cache: ResponseCache,
    private val clock: Clock = Clock.System,
    /** Where parsing and cache file work runs, so a poll tick never does that work on the caller's thread. */
    private val ioDispatcher: CoroutineContext = Dispatchers.IO,
) : ScoresRepository {
    /**
     * One in-flight scoreboard per day, so concurrent watches of a live slate share one request.
     *
     * Football only, deliberately: hockey's repository still loads independently, and its behaviour is pinned by
     * `NflScoreboardCoalescingTest.concurrentHockeyLoadsAreNotCoalescedByFootballsChange`. A shared helper in the
     * cache would have changed both leagues, which is a separate decision with its own measurement.
     */
    private val flights = mutableMapOf<String, CompletableDeferred<Fetched>>()
    private val flightsLock = Mutex()

    /**
     * One in-flight request per week, the week index's counterpart to [flights] above, shared the same way: a
     * week window asks for three weeks, and two callers asking for overlapping windows must not ask ESPN for
     * the shared week twice. Kept separate from the day flights so a week fetch can never join, or be joined
     * by, a day load - the poll path's one-request promise is about its own map.
     */
    private val weekFlights = mutableMapOf<String, CompletableDeferred<WeekFetched>>()

    /** Where a week's range and a game's day are taken: the calendar turns over in the Eastern morning. */
    private val nflZone = TimeZone.of("America/New_York")

    /** The one in-flight current-week request that carries the calendar, or null when none is running. */
    private var calendarFlight: CompletableDeferred<ByteArray?>? = null

    /**
     * The scope shared requests run on. It outlives any one caller on purpose, so a cancelled watch cannot cancel
     * the request the rest of the slate is waiting on. The repository lives as long as the app's container.
     */
    private val flightScope = CoroutineScope(ioDispatcher + SupervisorJob())

    override suspend fun loadDay(
        date: String,
        today: String,
    ): Loadable<ScoreDay> = load(date, today, force = false)

    override suspend fun refreshDay(
        date: String,
        today: String,
    ): Loadable<ScoreDay> = load(date, today, force = true)

    /**
     * [force] skips the fresh-cache short-circuit. Everything after that point is identical, which is why this is one
     * function with a flag rather than two copies that would drift.
     *
     * A non-forced load joins a request already in flight for the same day, so the eleven watches a Sunday kickoff
     * starts share one 153 KB scoreboard instead of making eleven. A forced load never joins: the user asking for the
     * current slate must see the answer to their own request, not an answer that was already on its way.
     */
    private suspend fun load(
        date: String,
        today: String,
        force: Boolean,
    ): Loadable<ScoreDay> =
        withContext(ioDispatcher) {
            val cached = readCached(date, today)

            if (!force && cached != null && !isStale(cached, clock.now(), today)) {
                return@withContext Loadable(cached.day, Freshness.Fresh, null)
            }

            val fetched =
                if (force) {
                    fetch(date, today)
                } else {
                    sharedFetch(date) { fetch(date, today) }
                }
            when (fetched) {
                is Fetched.Day -> Loadable(fetched.day, Freshness.Fresh, fetched.localError)
                is Fetched.Failed -> fallBack(cached, fetched.error)
            }
        }

    /**
     * The network half of a load, with no cache decision and no exception for an ordinary failure.
     *
     * It returns a value rather than a [Loadable] because the cached fallback belongs to the caller: every waiter on a
     * shared request has its own copy of the cache read and applies it to whatever the shared request reports.
     */
    private suspend fun fetch(
        date: String,
        today: String,
    ): Fetched {
        // A rate limit carries the pause the server asked for, and a blocked host is a refusal worth showing.
        // Both are answers rather than faults: letting either escape would crash instead of falling back to the
        // cached slate, and a blocked host must not become a silent offline retry loop.
        val result =
            try {
                api.scoreboard(date)
            } catch (limited: RateLimited) {
                return Fetched.Failed(LoadError.Http(status = 429, retryAfter = limited.retryAfter))
            } catch (blocked: EspnHostNotAllowedException) {
                return Fetched.Failed(LoadError.Blocked(blocked.host))
            }

        return when (result) {
            is ApiResult.Success -> {
                when (val parsed = NflScoreboardAdapter.parseScoreboard(result.bytes.decodeToString(), date)) {
                    is ParseResult.Success -> {
                        if (isWrongDay(date, parsed.value, today)) {
                            // Caching this would file another day's slate under this key, and a finished slate
                            // never expires, so the wrong day would then be permanent.
                            Fetched.Failed(LoadError.MismatchedDay(date, parsed.value.date))
                        } else {
                            // Write the bytes the server sent, not a re-encoding of the parsed model, and stamp
                            // them when they arrived rather than when the load began.
                            try {
                                cache.put(CacheKey(CacheKind.NflScore, date), result.bytes, clock.now())
                                Fetched.Day(parsed.value, localError = null)
                            } catch (_: IOException) {
                                // The feed answered and the answer is good; the disk is what failed.
                                Fetched.Day(parsed.value, LoadError.Local)
                            }
                        }
                    }

                    is ParseResult.Failure -> {
                        Fetched.Failed(LoadError.Parse)
                    }
                }
            }

            is ApiResult.HttpError -> {
                Fetched.Failed(LoadError.Http(result.status))
            }

            is ApiResult.NetworkError -> {
                Fetched.Failed(LoadError.Network)
            }
        }
    }

    /**
     * One request per day, however many callers are waiting on it.
     *
     * The flight lives on a scope this repository owns, not on the scope of whichever caller happened to arrive first:
     * a watch cancelled by WorkManager must not cancel the request the other ten watches are waiting on. A caller that
     * is cancelled leaves only its own `await`; the flight runs to completion and its answer is still written to the
     * cache.
     */
    private suspend fun sharedFetch(
        date: String,
        load: suspend () -> Fetched,
    ): Fetched {
        val joined = flightsLock.withLock { flights[date] }
        if (joined != null) return joined.await()

        val created = CompletableDeferred<Fetched>()
        val flight =
            flightsLock.withLock {
                flights[date]?.let { existing -> return@withLock existing }
                flights[date] = created
                created
            }
        if (flight === created) {
            flightScope.launch { runFlight(date, created, load) }
        }
        return flight.await()
    }

    /**
     * Runs one shared request and hands its answer to everyone already waiting.
     *
     * The flight is forgotten **before** the answer is delivered. A caller that arrives after the request finished was
     * not waiting on it, and sharing a failure with it would turn one failed poll into a cached outage; it starts a
     * request of its own instead. Callers already parked on the deferred still get this answer.
     */
    private suspend fun runFlight(
        date: String,
        flight: CompletableDeferred<Fetched>,
        load: suspend () -> Fetched,
    ) {
        var failure: Throwable? = null
        var outcome: Fetched? = null
        try {
            outcome = load()
        } catch (thrown: Throwable) {
            failure = thrown
        }
        flightsLock.withLock { if (flights[date] === flight) flights.remove(date) }
        val thrown = failure
        if (thrown != null) {
            flight.completeExceptionally(thrown)
        } else {
            flight.complete(requireNotNull(outcome))
        }
    }

    override suspend fun cachedDay(
        date: String,
        today: String,
    ): ScoreDay? = withContext(ioDispatcher) { readCached(date, today)?.day }

    override suspend fun gameDaysAroundWeekOf(
        date: String,
        weeksBefore: Int,
        weeksAfter: Int,
        forceRefresh: Boolean,
    ): List<DateIndexEntry> =
        withContext(ioDispatcher) {
            loadWeekGameDays(date, weeksBefore, weeksAfter, forceRefresh)
        }

    /**
     * The sparse game days of the weeks around [date]'s week, merged in date order.
     *
     * The calendar decides which weeks those are: it rides on every scoreboard payload, so the first call reads
     * it from the current week's own payload - that request is one of the three weeks, not a fourth - and every
     * week fetched afterwards leaves a copy under [CALENDAR_CACHE_ID] for the next call to read without a
     * request. A calendar read from disk that no longer contains [date]'s week (a new season after the cached
     * one ended) is refreshed once from the current week before giving up, and a date no indexed week contains
     * then answers empty: the off season has no game days to report.
     */
    private suspend fun loadWeekGameDays(
        date: String,
        weeksBefore: Int,
        weeksAfter: Int,
        forceRefresh: Boolean,
    ): List<DateIndexEntry> {
        val before = weeksBefore.coerceAtLeast(0)
        val after = weeksAfter.coerceAtLeast(0)

        val calendar = loadCalendar(date) ?: return emptyList()
        val center = calendar.center ?: return emptyList()
        val weeks = calendar.weeks

        val counts = mutableMapOf<String, Int>()
        for (week in NflWeekIndex.window(weeks, center, before, after)) {
            for (day in daysForWeek(week.ref, forceRefresh, calendar.bareBytes, calendar.bareRef)) {
                counts[day.date] = (counts[day.date] ?: 0) + day.numberOfGames
            }
        }
        return counts.entries
            .sortedBy { (date, _) -> date }
            .map { (date, count) -> DateIndexEntry(date, count) }
    }

    /**
     * The season calendar and the week [date] sits in, reading the calendar from disk when there is one and
     * from the current week's payload when there is not - the one shared acquisition [loadWeekGameDays] and
     * [loadWeekWindow] both make, so the two can never disagree about which weeks exist. A null answer means
     * no calendar could be read at all; a null center with weeks present means the date is past the last one.
     */
    private suspend fun loadCalendar(date: String): CalendarLoad? {
        var bareBytes: ByteArray? = null
        var bareRef: NflWeekRef? = null
        var calendarRefreshed = false

        var weeks = readCachedCalendarWeeks()
        if (weeks.isEmpty()) {
            val bare = fetchCurrentWeek() ?: return null
            bareBytes = bare
            bareRef = NflWeekIndex.weekOf(bare.decodeToString())
            weeks = NflWeekIndex.calendarWeeks(bare.decodeToString())
            calendarRefreshed = true
            if (weeks.isEmpty()) return CalendarLoad(weeks, null, bareBytes, bareRef)
        }

        var center = NflWeekIndex.weekOn(weeks, date)
        if (center == null && !calendarRefreshed) {
            val bare = fetchCurrentWeek() ?: return null
            bareBytes = bare
            bareRef = NflWeekIndex.weekOf(bare.decodeToString())
            weeks = NflWeekIndex.calendarWeeks(bare.decodeToString())
            center = NflWeekIndex.weekOn(weeks, date)
        }
        return CalendarLoad(weeks, center, bareBytes, bareRef)
    }

    override suspend fun nflWeekWindow(
        date: String,
        weeksBefore: Int,
        weeksAfter: Int,
        forceRefresh: Boolean,
    ): NflWeekWindow =
        withContext(ioDispatcher) {
            loadWeekWindow(date, weeksBefore, weeksAfter, forceRefresh)
        }

    /**
     * The weeks around [date]'s week as calendar entries, each with its games read from the same cache entry
     * the game-day index reads its days from.
     *
     * The current week is named from the clock, not from [date]: a caller extending past an edge asks about
     * the edge week, and the week containing now does not move. Between weeks it is the next week to start.
     * After the last indexed week there is no current week - the off season - and the window trails the last
     * week instead, so the caller still has a last page to land on.
     */
    private suspend fun loadWeekWindow(
        date: String,
        weeksBefore: Int,
        weeksAfter: Int,
        forceRefresh: Boolean,
    ): NflWeekWindow {
        val before = weeksBefore.coerceAtLeast(0)
        val after = weeksAfter.coerceAtLeast(0)

        val calendar = loadCalendar(date) ?: return NflWeekWindow(emptyList(), null)
        val weeks = calendar.weeks
        if (weeks.isEmpty()) return NflWeekWindow(emptyList(), null)

        val current = NflWeekIndex.weekAt(weeks, clock.now())?.ref?.toDomain()
        val center = calendar.center ?: weeks.last()
        val window =
            if (calendar.center != null) {
                NflWeekIndex.window(weeks, center, before, after)
            } else {
                NflWeekIndex.window(weeks, center, before, 0)
            }

        val infos = mutableListOf<NflWeekInfo>()
        val gamesByWeek = mutableMapOf<String, List<Game>>()
        for (week in window) {
            val bytes = weekBytes(week.ref, forceRefresh, calendar.bareBytes, calendar.bareRef)
            val info = week.toDomainInfo(bytes?.let { daysOf(it) } ?: emptyList())
            infos += info
            if (bytes != null) {
                weekPageOf(week.ref, bytes, info.startDate)?.let { gamesByWeek[week.ref.cacheId] = it.games }
            }
        }
        return NflWeekWindow(infos, current, gamesByWeek)
    }

    override suspend fun loadNflWeek(
        weekId: NflWeekId,
        today: String,
        weekStart: String?,
        weekEnd: String?,
        forceRefresh: Boolean,
    ): Loadable<NflWeekPage> =
        withContext(ioDispatcher) {
            val ref = weekId.toDataRef()
            val cachedEntry = readWeekCache(ref)
            val cachedPage = cachedEntry?.let { weekPageOf(ref, it.bytes, weekStart) }

            if (!forceRefresh && cachedEntry != null && cachedPage != null) {
                val now = clock.now()
                val maxAge = weekMaxAge(cachedPage.games, now, today, weekStart, weekEnd)
                if (!FreshnessPolicy.isStale(cachedEntry.fetchedAt, now, maxAge)) {
                    return@withContext Loadable(cachedPage, Freshness.Fresh, null)
                }
            }

            val fetched =
                if (forceRefresh) {
                    fetchWeek(ref)
                } else {
                    sharedWeekFetch(ref) { fetchWeek(ref) }
                }
            when (fetched) {
                is WeekFetched.Body -> {
                    val page = weekPageOf(ref, fetched.bytes, weekStart)
                    if (page != null) {
                        Loadable(page, Freshness.Fresh, fetched.localError)
                    } else {
                        fallBackWeek(cachedEntry, cachedPage, LoadError.Parse)
                    }
                }

                is WeekFetched.Failed -> {
                    fallBackWeek(cachedEntry, cachedPage, fetched.error)
                }
            }
        }

    private fun fallBackWeek(
        cachedEntry: CachedWeek?,
        cachedPage: NflWeekPage?,
        error: LoadError,
    ): Loadable<NflWeekPage> =
        Loadable.from(
            if (cachedEntry != null && cachedPage != null) Cached(cachedPage, cachedEntry.fetchedAt) else null,
            FetchOutcome.Failed(error),
        )

    override suspend fun cachedNflWeek(weekId: NflWeekId): List<Game>? =
        withContext(ioDispatcher) {
            val ref = weekId.toDataRef()
            readWeekCache(ref)?.let { entry -> weekPageOf(ref, entry.bytes, null)?.games }
        }

    /**
     * This calendar's postseason weeks by label, each read as a week page reads its own week.
     *
     * The calendar decides which weeks exist and what each is called - the same acquisition
     * [loadWeekWindow] makes, so the bracket and the week pages can never disagree about the season - and
     * each postseason week is then loaded through [loadNflWeek] itself. That is the whole sharing story:
     * one cache entry per week serves the window, the week page and this read, concurrent asks for the same
     * week share one in-flight request, a fresh copy costs nothing, a forced read refetches, and a failed
     * fetch falls back to the cached copy marked by its absence of freshness rather than to nothing. A week
     * with no copy at all comes back with null games - its round is unavailable - without failing the list.
     *
     * The Pro Bowl week is filtered out here by its label, before any request for it is made: where a
     * calendar carries one (2025 puts it at week 4, ahead of a week-5 Super Bowl) it is an exhibition between
     * the championship round and the Super Bowl, not a bracket round, and the week-number shift it causes is
     * exactly why rounds are read off labels everywhere downstream.
     *
     * The weeks are read concurrently, one coroutine each, so a cold load has every week's request in flight
     * at once instead of paying their round trips one after another. Nothing else changes: each coroutine
     * still goes through [loadNflWeek], so the per-week cache entry and the in-flight coalescing are the same
     * ones the week pages use, and the answer keeps calendar order because [awaitAll] returns in it.
     */
    override suspend fun loadNflPostseasonWeeks(
        today: String,
        forceRefresh: Boolean,
    ): List<NflPostseasonWeek> =
        withContext(ioDispatcher) {
            val calendar = loadCalendar(today) ?: return@withContext emptyList()
            coroutineScope {
                calendar.weeks
                    .filter { week -> week.ref.seasonType == POSTSEASON_SEASON_TYPE && !week.isProBowl() }
                    .map { week ->
                        async {
                            val info = week.toDomainInfo(emptyList())
                            val loaded =
                                loadNflWeek(
                                    weekId = week.ref.toDomain(),
                                    today = today,
                                    weekStart = info.startDate,
                                    weekEnd = info.endDate,
                                    forceRefresh = forceRefresh,
                                )
                            NflPostseasonWeek(
                                id = info.id,
                                label = info.label,
                                startDate = info.startDate,
                                endDate = info.endDate,
                                games = loaded.data?.games,
                            )
                        }
                    }.awaitAll()
            }
        }

    /** Whether this calendar week is the Pro Bowl exhibition, by the label the feed gives it. */
    private fun NflCalendarWeek.isProBowl(): Boolean = label?.trim()?.lowercase()?.startsWith(PRO_BOWL_LABEL) == true

    /**
     * How long a cached week is trusted: the day freshness policy over the week's games, bounded by the week
     * index's day. The policy alone would never expire a finished past week; the bound is what lets a
     * corrected score or a reschedule appear within a day, and it is the same bound the index already keeps.
     */
    private fun weekMaxAge(
        games: List<Game>,
        now: Instant,
        today: String,
        weekStart: String?,
        weekEnd: String?,
    ): Duration {
        val relation =
            when {
                weekStart != null && weekEnd != null && today < weekStart -> DayRelation.Future
                weekStart != null && weekEnd != null && today > weekEnd -> DayRelation.Past
                weekStart != null && weekEnd != null -> DayRelation.Today
                else -> relationOfGames(games, today)
            }
        val policy =
            FreshnessPolicy.scoreDayMaxAge(
                now = now,
                slate = slateOfGames(games),
                day = relation,
                nextStartAt = nextStartOfGames(games, now),
                timing = LeagueTiming.NFL,
            )
        return policy?.coerceAtMost(WEEK_MAX_AGE) ?: WEEK_MAX_AGE
    }

    /** Past, today's or future from the games' own Eastern days, for a caller holding no calendar range. */
    private fun relationOfGames(
        games: List<Game>,
        today: String,
    ): DayRelation {
        if (games.isEmpty()) return DayRelation.Future
        val days =
            games.mapNotNull { game ->
                game.startTimeUtc
                    ?.toLocalDateTime(nflZone)
                    ?.date
                    ?.toString() ?: game.date.takeIf { it.length == 10 }
            }
        if (days.isEmpty()) return DayRelation.Today
        return when {
            days.all { it < today } -> DayRelation.Past
            days.all { it > today } -> DayRelation.Future
            else -> DayRelation.Today
        }
    }

    /** A week body's games, read with the week's own first Eastern day as the fallback date for an undated event. */
    private fun weekPageOf(
        ref: NflWeekRef,
        bytes: ByteArray,
        weekStart: String?,
    ): NflWeekPage? {
        val parsed = NflScoreboardAdapter.parseScoreboard(bytes.decodeToString(), weekStart.orEmpty())
        if (parsed !is ParseResult.Success) return null
        return NflWeekPage(ref.toDomain(), parsed.value.games, parsed.value.droppedCount)
    }

    private fun NflCalendarWeek.toDomainInfo(gameDays: List<DateIndexEntry>): NflWeekInfo =
        NflWeekInfo(
            id = ref.toDomain(),
            label = label,
            startDate = start?.toLocalDateTime(nflZone)?.date?.toString(),
            endDate = end?.toLocalDateTime(nflZone)?.date?.toString(),
            gameDays = gameDays,
        )

    private fun NflWeekRef.toDomain(): NflWeekId = NflWeekId(seasonType, week)

    private fun NflWeekId.toDataRef(): NflWeekRef = NflWeekRef(seasonType, week)

    /**
     * One week's game days: from a fresh cache copy when there is one, from the current week's payload when
     * this very call fetched it for the calendar, and otherwise from the network.
     *
     * A week older than [WEEK_MAX_AGE] is refetched, and [forceRefresh] refetches regardless of age. A failed
     * fetch falls back to whatever copy is on disk, stale or not - the same answer a day load gives its caller -
     * and to nothing when there is no copy, so one missing week never empties the window around it.
     */
    private suspend fun daysForWeek(
        ref: NflWeekRef,
        forceRefresh: Boolean,
        bareBytes: ByteArray?,
        bareRef: NflWeekRef?,
    ): List<DateIndexEntry> = weekBytes(ref, forceRefresh, bareBytes, bareRef)?.let { daysOf(it) } ?: emptyList()

    /**
     * One week's body: from a fresh cache copy when there is one, from the current week's payload when this
     * very call fetched it for the calendar, and otherwise from the network - [daysForWeek]'s sources, handing
     * back the bytes instead of the days read from them, because the week page reads the same entry's games.
     *
     * A week older than [WEEK_MAX_AGE] is refetched, and [forceRefresh] refetches regardless of age. A failed
     * fetch falls back to whatever copy is on disk, stale or not, and to nothing when there is no copy, so one
     * missing week never empties the window around it.
     */
    private suspend fun weekBytes(
        ref: NflWeekRef,
        forceRefresh: Boolean,
        bareBytes: ByteArray?,
        bareRef: NflWeekRef?,
    ): ByteArray? {
        if (!forceRefresh) {
            val cached = readWeekCache(ref)
            if (cached != null && !FreshnessPolicy.isStale(cached.fetchedAt, clock.now(), WEEK_MAX_AGE)) {
                if (daysOf(cached.bytes) != null) return cached.bytes
            }
        }

        // The current week's payload was fetched moments ago to read the calendar from, and filed under its
        // own week key by that fetch. Asking ESPN for the same week by seasontype and week would buy the
        // identical payload a second time, on the forced path above all.
        if (bareBytes != null && bareRef == ref) return bareBytes

        val fetched =
            if (forceRefresh) {
                fetchWeek(ref)
            } else {
                sharedWeekFetch(ref) { fetchWeek(ref) }
            }
        return when (fetched) {
            is WeekFetched.Body -> fetched.bytes
            is WeekFetched.Failed -> readWeekCache(ref)?.bytes
        }
    }

    /** The network half of a week load, with no cache decision and no exception for an ordinary failure. */
    private suspend fun fetchWeek(ref: NflWeekRef): WeekFetched {
        // The same answers-not-faults rule as the day path: a 429 and a blocked host are reported to the
        // caller through the fallback, never thrown into a window that can still be answered from disk. The
        // reason rides along now because a week page, unlike a window, has somewhere to report one.
        val result =
            try {
                api.weekScoreboard(ref.seasonType, ref.week)
            } catch (limited: RateLimited) {
                return WeekFetched.Failed(LoadError.Http(status = 429, retryAfter = limited.retryAfter))
            } catch (blocked: EspnHostNotAllowedException) {
                return WeekFetched.Failed(LoadError.Blocked(blocked.host))
            }

        return when (result) {
            is ApiResult.Success -> {
                when (NflWeekIndex.gameDays(result.bytes.decodeToString())) {
                    is ParseResult.Success -> {
                        var localError: LoadError? = null
                        try {
                            val fetchedAt = clock.now()
                            cache.put(CacheKey(CacheKind.NflWeek, ref.cacheId), result.bytes, fetchedAt)
                            // Every week payload repeats the season calendar, so the copy just fetched is also
                            // the calendar the next call reads without a request - when this payload actually
                            // carries one. A payload without leagues must never overwrite a good calendar with
                            // an unreadable one.
                            if (NflWeekIndex.calendarWeeks(result.bytes.decodeToString()).isNotEmpty()) {
                                cache.put(CacheKey(CacheKind.NflWeek, CALENDAR_CACHE_ID), result.bytes, fetchedAt)
                            }
                        } catch (_: IOException) {
                            // The feed answered and the answer is good; the disk is what failed.
                            localError = LoadError.Local
                        }
                        WeekFetched.Body(result.bytes, localError)
                    }

                    is ParseResult.Failure -> {
                        WeekFetched.Failed(LoadError.Parse)
                    }
                }
            }

            is ApiResult.HttpError -> {
                WeekFetched.Failed(LoadError.Http(result.status))
            }

            is ApiResult.NetworkError -> {
                WeekFetched.Failed(LoadError.Network)
            }
        }
    }

    /** One request per week, however many callers are waiting on it. The day path's [sharedFetch], for weeks. */
    private suspend fun sharedWeekFetch(
        ref: NflWeekRef,
        load: suspend () -> WeekFetched,
    ): WeekFetched {
        val joined = flightsLock.withLock { weekFlights[ref.cacheId] }
        if (joined != null) return joined.await()

        val created = CompletableDeferred<WeekFetched>()
        val flight =
            flightsLock.withLock {
                weekFlights[ref.cacheId]?.let { existing -> return@withLock existing }
                weekFlights[ref.cacheId] = created
                created
            }
        if (flight === created) {
            flightScope.launch { runWeekFlight(ref, created, load) }
        }
        return flight.await()
    }

    /** Runs one shared week request and hands its answer to everyone already waiting, as [runFlight] does for days. */
    private suspend fun runWeekFlight(
        ref: NflWeekRef,
        flight: CompletableDeferred<WeekFetched>,
        load: suspend () -> WeekFetched,
    ) {
        var failure: Throwable? = null
        var outcome: WeekFetched? = null
        try {
            outcome = load()
        } catch (thrown: Throwable) {
            failure = thrown
        }
        flightsLock.withLock { if (weekFlights[ref.cacheId] === flight) weekFlights.remove(ref.cacheId) }
        val thrown = failure
        if (thrown != null) {
            flight.completeExceptionally(thrown)
        } else {
            flight.complete(requireNotNull(outcome))
        }
    }

    /**
     * The current week's raw payload, fetched once however many callers need the calendar at the same moment.
     *
     * This is a week payload like any other - the current week's games with the calendar on it - so a cold
     * caller pays for it as one of its window's weeks and files it under that week's key. Null when the feed
     * cannot answer, which the caller reads as "no calendar, no window".
     */
    private suspend fun fetchCurrentWeek(): ByteArray? {
        val joined = flightsLock.withLock { calendarFlight }
        if (joined != null) return joined.await()

        val created = CompletableDeferred<ByteArray?>()
        val flight =
            flightsLock.withLock {
                calendarFlight?.let { existing -> return@withLock existing }
                calendarFlight = created
                created
            }
        if (flight === created) {
            flightScope.launch { runCalendarFlight(created) }
        }
        return flight.await()
    }

    /** Runs the one shared current-week request; the flight is forgotten before its answer is delivered. */
    private suspend fun runCalendarFlight(flight: CompletableDeferred<ByteArray?>) {
        var failure: Throwable? = null
        var outcome: ByteArray? = null
        try {
            outcome = fetchCurrentWeekUnshared()
        } catch (thrown: Throwable) {
            failure = thrown
        }
        flightsLock.withLock { if (calendarFlight === flight) calendarFlight = null }
        val thrown = failure
        if (thrown != null) {
            flight.completeExceptionally(thrown)
        } else {
            flight.complete(outcome)
        }
    }

    /** The current week from the network, filed under its own week key and the calendar key before it is handed back. */
    private suspend fun fetchCurrentWeekUnshared(): ByteArray? {
        val result =
            try {
                api.currentScoreboard()
            } catch (_: RateLimited) {
                return null
            } catch (_: EspnHostNotAllowedException) {
                return null
            }
        if (result !is ApiResult.Success) return null

        try {
            val fetchedAt = clock.now()
            NflWeekIndex.weekOf(result.bytes.decodeToString())?.let { ref ->
                cache.put(CacheKey(CacheKind.NflWeek, ref.cacheId), result.bytes, fetchedAt)
            }
            if (NflWeekIndex.calendarWeeks(result.bytes.decodeToString()).isNotEmpty()) {
                cache.put(CacheKey(CacheKind.NflWeek, CALENDAR_CACHE_ID), result.bytes, fetchedAt)
            }
        } catch (_: IOException) {
            // The payload still carries the calendar this call needs; only the filing failed.
        }
        return result.bytes
    }

    /** The calendar weeks from the copy on disk, or empty when no copy exists or it no longer reads. */
    private suspend fun readCachedCalendarWeeks(): List<NflCalendarWeek> {
        val entry =
            try {
                cache.get(CacheKey(CacheKind.NflWeek, CALENDAR_CACHE_ID))
            } catch (_: IOException) {
                null
            } ?: return emptyList()
        return NflWeekIndex.calendarWeeks(entry.bytes.decodeToString())
    }

    /** A cached week body with the stamp it was filed under, or null when no copy exists. */
    private suspend fun readWeekCache(ref: NflWeekRef): CachedWeek? {
        val entry =
            try {
                cache.get(CacheKey(CacheKind.NflWeek, ref.cacheId))
            } catch (_: IOException) {
                null
            } ?: return null
        return CachedWeek(entry.bytes, entry.fetchedAt)
    }

    /** A week body's game days, or null when the body no longer parses as one. */
    private fun daysOf(bytes: ByteArray): List<DateIndexEntry>? =
        when (val parsed = NflWeekIndex.gameDays(bytes.decodeToString())) {
            is ParseResult.Success -> parsed.value
            is ParseResult.Failure -> null
        }

    override suspend fun prefetchAdjacent(
        date: String,
        today: String,
    ): Unit =
        withContext(ioDispatcher) {
            // Paging is one day at a time, so warming both neighbours is the whole working set.
            for (offset in intArrayOf(-1, 1)) {
                try {
                    val neighbour = IsoDate.shift(date, offset)
                    val cached = readCached(neighbour, today)
                    if (cached != null && !isStale(cached, clock.now(), today)) continue
                    fetchAndStore(neighbour, today)
                } catch (cancellation: CancellationException) {
                    // Cancellation is the caller's decision, not a failure of speculative work.
                    throw cancellation
                } catch (_: Exception) {
                    // Speculative work never surfaces. The date shift is inside the guard because it throws on
                    // impossible input, and that must not escape a method promising it will not.
                }
            }
        }

    private suspend fun fetchAndStore(
        date: String,
        today: String,
    ) {
        val result = api.scoreboard(date)
        if (result !is ApiResult.Success) return
        val parsed = NflScoreboardAdapter.parseScoreboard(result.bytes.decodeToString(), date)
        if (parsed !is ParseResult.Success) return
        if (isWrongDay(date, parsed.value, today)) return
        cache.put(CacheKey(CacheKind.NflScore, date), result.bytes, clock.now())
    }

    /** A cached body that no longer parses is treated as absent; it is not evidence of a failure. */
    private suspend fun readCached(
        date: String,
        today: String,
    ): CachedDay? {
        val entry =
            try {
                cache.get(CacheKey(CacheKind.NflScore, date))
            } catch (_: IOException) {
                // An unreadable cache is the same as an empty one. It must not stop the network attempt or crash.
                null
            } ?: return null
        val parsed = NflScoreboardAdapter.parseScoreboard(entry.bytes.decodeToString(), date)
        if (parsed !is ParseResult.Success) return null
        if (isWrongDay(date, parsed.value, today)) return null
        return CachedDay(parsed.value, entry.fetchedAt)
    }

    /**
     * Whether a slate belongs to a day other than the one asked for.
     *
     * This cannot fire against today's adapter: `parseScoreboard` stamps `date = requestedDate`, because the feed's
     * dated scoreboard has no single date field and the caller already knows the day it asked for. The guard is kept
     * as the boundary for an adapter that starts reporting the payload's own date, and it is the reason a mismatched
     * day can never be filed under this key.
     */
    private fun isWrongDay(
        requested: String,
        day: ScoreDay,
        today: String,
    ): Boolean =
        when {
            day.date == requested -> false

            // Rows for another day, including rows that were all dropped as unusable.
            day.games.isNotEmpty() || day.droppedCount > 0 -> true

            else -> day.date != today
        }

    private fun isStale(
        cached: CachedDay,
        now: Instant,
        today: String,
    ): Boolean =
        FreshnessPolicy.isStale(
            fetchedAt = cached.fetchedAt,
            now = now,
            maxAge = maxAge(cached.day, now, today),
        )

    /**
     * The same max-age helper and clock as the NHL path, including the kickoff bound.
     *
     * Without [nextStartOf] a day with games still to play takes the idle lifetime, and a copy stamped five minutes
     * before kickoff keeps showing a scheduled row for up to five minutes after it - exactly the window the policy
     * exists to close.
     */
    private fun maxAge(
        day: ScoreDay,
        now: Instant,
        today: String,
    ): Duration? =
        FreshnessPolicy.scoreDayMaxAge(
            now = now,
            slate = slateOf(day),
            day = relationOf(day.date, today),
            nextStartAt = nextStartOf(day, now),
            timing = LeagueTiming.NFL,
        )

    /**
     * The next kickoff still ahead of us, if any.
     *
     * Only future starts count: a start already in the past cannot bound a lifetime, and passing it through would
     * floor the lifetime at zero and refetch on every load. A delayed game therefore falls back to the idle lifetime.
     */
    private fun nextStartOf(
        day: ScoreDay,
        now: Instant,
    ): Instant? = nextStartOfGames(day.games, now)

    private fun nextStartOfGames(
        games: List<Game>,
        now: Instant,
    ): Instant? =
        games
            .asSequence()
            .filter { !isTerminal(it) && it.state !is GameState.Live }
            .mapNotNull { it.startTimeUtc }
            .filter { it > now }
            .minOrNull()

    private fun slateOf(day: ScoreDay): DaySlate = slateOfGames(day.games)

    private fun slateOfGames(games: List<Game>): DaySlate =
        DaySlate(
            size = games.size,
            live = games.count { !isTerminal(it) && it.state is GameState.Live },
            finished = games.count(::isTerminal),
        )

    /** A renamed terminal token would otherwise look like a game still in progress. */
    private fun isTerminal(game: Game): Boolean = game.state is GameState.Final || game.finalKind != null

    /** ISO dates sort lexicographically, so string comparison is the calendar order. */
    private fun relationOf(
        date: String,
        today: String,
    ): DayRelation =
        when {
            date < today -> DayRelation.Past
            date > today -> DayRelation.Future
            else -> DayRelation.Today
        }

    private fun fallBack(
        cached: CachedDay?,
        error: LoadError,
    ): Loadable<ScoreDay> = Loadable.from(cached?.let { Cached(it.day, it.fetchedAt) }, FetchOutcome.Failed(error))

    private class CachedDay(
        val day: ScoreDay,
        val fetchedAt: Instant,
    )

    /** A cached week body before it is read for game days, with the stamp it was filed under. */
    private class CachedWeek(
        val bytes: ByteArray,
        val fetchedAt: Instant,
    )

    /** The season calendar as one call acquired it, with the week the asked-for date sits in when there is one. */
    private class CalendarLoad(
        val weeks: List<NflCalendarWeek>,
        val center: NflCalendarWeek?,
        val bareBytes: ByteArray?,
        val bareRef: NflWeekRef?,
    )

    /**
     * What the network half of a week load found, before the caller's own cached copy is applied.
     *
     * [Body] is the week's payload as the server sent it - the one cache entry both the game-day index and
     * the week page read - with [Body.localError] naming a good answer that could not be written to disk.
     * [Failed] carries the reason the feed could not answer, so a week page can fall back to its cached copy
     * marked stale while a window simply gains nothing new from this week.
     */
    private sealed interface WeekFetched {
        class Body(
            val bytes: ByteArray,
            val localError: LoadError?,
        ) : WeekFetched

        class Failed(
            val error: LoadError,
        ) : WeekFetched
    }

    private companion object {
        /**
         * How long a cached week is trusted before it is downloaded again. A week is a whole slate, and the
         * games in it move at most a few times a day, so a day is long enough to halve the cost of opening
         * the scores screen and short enough that a reschedule never waits a week to be seen.
         */
        val WEEK_MAX_AGE: Duration = 24.hours

        /** Where the season calendar is filed: any week payload carries it, under one fixed key of its own. */
        const val CALENDAR_CACHE_ID = "calendar"

        /** The postseason season type, the calendar group's value the bracket's weeks live under. */
        const val POSTSEASON_SEASON_TYPE = 3

        /** The exhibition week a postseason calendar may carry between the championship round and the Super Bowl. */
        const val PRO_BOWL_LABEL = "pro bowl"
    }

    /**
     * What the network half of a load found, before the caller's own cached copy is applied.
     *
     * [Day.localError] names a good answer that could not be written to disk; [Failed] carries the reason the feed
     * could not answer, so each waiter can fall back to whatever it already had.
     */
    private sealed interface Fetched {
        class Day(
            val day: ScoreDay,
            val localError: LoadError?,
        ) : Fetched

        class Failed(
            val error: LoadError,
        ) : Fetched
    }
}

/**
 * Builds the NFL scoreboard repository.
 *
 * The implementation stays internal so the undocumented wire shape never becomes part of what `:data` publishes;
 * callers depend on [ScoresRepository].
 */
fun nflScoresRepository(
    api: EspnApi,
    cache: ResponseCache,
    clock: Clock = Clock.System,
    ioDispatcher: CoroutineContext = Dispatchers.IO,
): ScoresRepository = NflScoresRepositoryImpl(api, cache, clock, ioDispatcher)
