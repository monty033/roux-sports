package net.montycasa.roux.ui.scores

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflWeekInfo
import net.montycasa.roux.domain.model.NflWeekWindow
import net.montycasa.roux.domain.model.ScoreDay
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.policy.DateStrip
import net.montycasa.roux.domain.policy.FavoritesOrdering
import net.montycasa.roux.domain.policy.LeagueCalendar
import net.montycasa.roux.domain.policy.LeagueOrder
import net.montycasa.roux.domain.policy.LeagueTiming
import net.montycasa.roux.domain.policy.PollPolicy
import net.montycasa.roux.domain.policy.ScoresOrdering
import net.montycasa.roux.domain.policy.SeasonWindow
import net.montycasa.roux.domain.repo.PreferencesRepository
import net.montycasa.roux.domain.repo.ScoresRepository
import kotlin.random.Random
import kotlin.time.Clock

/** Days of rows worth remembering; a session that browses further back starts forgetting the far end. */
private const val KEPT_DAYS = 40

/** The drawer's My Teams row: a destination that spans leagues, not a league of its own. */
const val MY_TEAMS_LEAGUE: String = "myTeams"

/** Collection owns all polling, including the five-second WhileSubscribed grace period. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScoresViewModel(
    private val scores: ScoresRepository,
    private val preferences: PreferencesRepository,
    private val clock: Clock,
    /**
     * NFL's feed. Required rather than defaulted: a default of [scores] would route NFL reads to NHL and still compile.
     */
    private val nflScores: ScoresRepository,
    /** The device's zone: the league day is this phone's civil date, so it is injected rather than assumed. */
    private val deviceZone: TimeZone = TimeZone.currentSystemDefault(),
    /** Jitter source for the failure backoff, injected so a test can pin the multiplier. */
    private val jitter: () -> Double = { Random.Default.nextDouble() },
) : ViewModel() {
    private val selectedDate = MutableStateFlow(DateStrip.defaultSelection(emptyList(), leagueDay()))

    // The off-season card's window, discovered from each league's dark day and kept for this session. Per league:
    // NHL's last game is no answer for NFL, and a card learned from one league must not be drawn for the other.
    private val offSeason = MutableStateFlow<Map<League, OffSeasonUi>>(emptyMap())

    // The default switch is a launch decision, not a property of every reload. Once a session has resolved a day,
    // midnight or a refresh must not move the selection again. Tracked per league: hockey resolving at launch must
    // not leave football's off-season card without its opening night.
    private val resolvedLeagues = mutableSetOf<League>()

    // A date the viewer chose, including one chosen before the first load lands; it is never overridden.
    private var userPickedDate = false

    // NFL's week window, kept apart from any poll: the poll loads one week at a time and must never ask for
    // this. It is loaded when NFL is first shown - this week plus and minus one, which is also every page the
    // pager can reach without asking again - extended a week at a time when the selection reaches either
    // edge, and force-refreshed only by a pull. The games each fetched week holds ride along in
    // [nflWeekGames], so a neighbor page draws from what the window already read rather than asking again.
    private val nflWeeks = MutableStateFlow<List<NflWeekInfo>>(emptyList())
    private val nflWeekGames = MutableStateFlow<Map<String, List<Game>>>(emptyMap())
    private var nflWeeksLoaded = false
    private var nflAnchorPending = true
    private var nflForceRefreshSeen = 0L
    private var nflCurrentWeekId: String? = null
    private var nflForceWindowPending = false
    private val nflExtensionSidesRequested = mutableSetOf<String>()

    // The league the running poll last served, so a switch can be told from an ordinary restart: a switch is
    // the one moment a picked date may be replaced, because it was picked under the other league.
    private var lastPollLeague: League? = null

    // The trigger carries whether this upstream start was the user asking. A pull must reach the network even when
    // the cache is fresh, which is exactly what loadDay refuses to do; everything else keeps the cache-aware load.
    private val refreshTrigger = MutableStateFlow(Trigger())
    private val favouritesOnly = MutableStateFlow<Boolean?>(null)
    private val preferenceWrites = Mutex()
    private val leagueOrder = MutableStateFlow<List<String>?>(null)

    // Which league row the drawer highlights when the filter is off. Only the user's choice: the persisted order is
    // an ordering, not a selection.
    private val chosenLeague = MutableStateFlow<String?>(null)

    /**
     * The league the feed is read from, decided by the drawer's own selection.
     *
     * My Teams spans leagues rather than being one, so while it is selected the feed stays NHL: an NFL favorite cannot
     * exist until Stage 5. Distinct, so a favorite change or a reorder never restarts a read.
     *
     * Shared, not cold: the day load, the neighbour read and the exposed map all ask this question, and three separate
     * collections could answer it at three different instants - which showed as the map filtered to one league while
     * `rows` still held the other league's slate for a frame.
     *
     * A pending warm-up belongs to the league that scheduled it. The warm-up lives in the view model's scope rather
     * than the poll's, so restarting the poll cannot cancel it; the switch itself has to. Without this, flicking to
     * football inside the settle delay still fires a hockey `prefetchAdjacent` afterwards, which is a read of the
     * league the drawer has left.
     */
    private val routedLeague: StateFlow<League> =
        combine(settings(), chosenLeague) { settings, chosen ->
            if (settings.only) League.NHL else League.entries.firstOrNull { it.id == chosen } ?: League.NHL
        }.distinctUntilChanged()
            .onEach { prefetchJob?.cancel() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(GRACE_MILLIS), League.NHL)

    /**
     * What the drawer draws, independent of the feed.
     *
     * Nothing here reaches [scores], so the drawer can be collected from a tab that never shows games without
     * starting a poll. That is the whole reason it is not part of the scores state.
     */
    val drawerState: StateFlow<DrawerUi> =
        combine(settings(), chosenLeague) { settings, chosen ->
            DrawerUi(
                favouriteCount = settings.favourites.size,
                favouritesOnly = settings.only,
                leagueOrder = settings.order,
                selectedLeagueId = if (settings.only) MY_TEAMS_LEAGUE else chosen ?: DEFAULT_LEAGUE,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(GRACE_MILLIS), DrawerUi())

    /** A drawer row was chosen: My Teams means the favourites filter, a league means show that league. */
    fun selectLeague(leagueId: String) {
        if (leagueId == MY_TEAMS_LEAGUE) {
            setFavouritesOnly(true)
        } else {
            chosenLeague.value = leagueId
            setFavouritesOnly(false)
        }
    }

    // Retain the selected day's unfiltered content across a cancelled request or upstream restart.
    // The repository remains the authority on freshness, including after time spent in the background.
    private var retained: DayLoad? = null

    // The pending neighbour warm-up. Kept so a new selection can cancel the previous one: a user flicking through
    // dates should cost one prefetch for the day they stopped on, not one per day they passed through.
    private var prefetchJob: Job? = null

    private val dayState: StateFlow<ScoresUiState> =
        combine(
            combine(selectedDate, leagueDays(), refreshTrigger, routedLeague) { date, today, trigger, league ->
                Request(date, today, trigger, league)
            }.flatMapLatest { request -> pollDay(request) },
            settings(),
            offSeason,
            combine(nflWeeks, nflWeekGames) { weeks, games -> weeks to games },
        ) { load, settings, seasons, nflWindow ->
            val (nflWeekList, nflGamesByWeek) = nflWindow
            val football = load.league == League.NFL
            val day = load.value.data
            val season = seasons[load.league]
            // Football's selection is a week, held as a date inside it: the week is whichever held week
            // contains that date, the later one where two ranges share the Wednesday between them.
            val selectedWeek = if (football) nflWeekInfoForDate(load.date, nflWeekList) else null
            // Re-evaluate the selected day's own window. The off-season copy is kept only while the
            // page is the last game day or a dark day: moving to the regular season removes the card
            // and restores the favourites filter.
            val window =
                day?.let {
                    SeasonWindow.of(
                        hasGames = it.games.isNotEmpty(),
                        previousGameDate = it.previousGameDate,
                        nextGameDate = it.nextGameDate,
                    )
                }
            // A week page is the last games, opening night or a known-empty dark week when its own range
            // holds those days - the day rule over the week's range instead of its single date.
            val weekDark =
                football &&
                    season != null &&
                    selectedWeek != null &&
                    nflGamesByWeek[selectedWeek.id.key].isNullOrEmpty() &&
                    (selectedWeek.startDate ?: "") > season.lastGameDate &&
                    (season.nextGameDate == null || (selectedWeek.startDate ?: "") < season.nextGameDate)
            val weekOffSeason =
                football &&
                    season != null &&
                    selectedWeek != null &&
                    (
                        weekDark ||
                            (season.openingNight?.let { selectedWeek.contains(it.date) } == true) ||
                            selectedWeek.contains(season.lastGameDate)
                    )
            val showingOffSeason =
                season != null &&
                    (
                        window is SeasonWindow.Dark ||
                            load.date == season.lastGameDate ||
                            load.date == season.openingNight?.date ||
                            weekOffSeason
                    )
            val viewedSeason = season.takeIf { showingOffSeason }
            // The favourites rule belongs to the finals landing, not opening night: the opener is a
            // regular-season day, so the filter applies there exactly as it does in October.
            val finalsWindow =
                season != null &&
                    (
                        window is SeasonWindow.Dark ||
                            load.date == season.lastGameDate ||
                            weekDark ||
                            (football && selectedWeek?.contains(season.lastGameDate) == true)
                    )
            val games = day?.games.orEmpty()
            val filtered =
                FavoritesOrdering.filter(
                    games,
                    settings.favourites,
                    settings.only,
                    allGames = finalsWindow,
                )
            // Every held week filtered under this same snapshot, so a neighbor page cannot carry rows built
            // under a favourite set the state no longer reports. Hockey's neighbor rows ride [rowsByDate] below.
            val rowsByWeek =
                if (football) {
                    nflGamesByWeek.mapValues { (weekKey, weekGames) ->
                        val info = nflWeekList.firstOrNull { it.id.key == weekKey }
                        val weekAllGames =
                            season != null &&
                                info != null &&
                                (
                                    info.contains(season.lastGameDate) ||
                                        (
                                            weekGames.isEmpty() &&
                                                (info.startDate ?: "") > season.lastGameDate &&
                                                (season.nextGameDate == null || (info.startDate ?: "") < season.nextGameDate)
                                        )
                                )
                        val weekFiltered =
                            FavoritesOrdering.filter(
                                weekGames,
                                settings.favourites,
                                settings.only,
                                allGames = (finalsWindow && selectedWeek?.id?.key == weekKey) || weekAllGames,
                            )
                        ScoresOrdering.order(weekFiltered.rows, settings.favourites)
                    }
                } else {
                    emptyMap()
                }
            ScoresUiState(
                selectedDate = load.date,
                today = load.today,
                liveCount = games.count { it.isLive },
                favouriteCount = settings.favourites.size,
                // The same settings snapshot that filtered and ordered these rows: the accent marks
                // the favourites the list was built from, not a second, later reading of them.
                favouriteTeams = settings.favourites,
                leagueOrder = settings.order,
                loadedDate = day?.date,
                rows = ScoresOrdering.order(filtered.rows, settings.favourites),
                favoritesHint = filtered.hint,
                favouritesOnly = settings.only,
                isRefreshing = load.refreshing,
                error = load.value.error,
                freshness = load.value.freshness,
                // Football's index is the game days of the weeks held here, which the calendar dots read;
                // hockey's feed reports its own dense index on every day, which stays exactly as it was.
                dateIndex =
                    if (load.league == League.NFL) {
                        nflWeekList
                            .flatMap { it.gameDays }
                            .filter { it.numberOfGames > 0 }
                            .associateBy { it.date }
                            .values
                            .sortedBy { it.date }
                    } else {
                        day?.dateIndex.orEmpty()
                    },
                selectedLeagueId = load.league.id,
                week = if (football) selectedWeek?.id?.week ?: day?.week else day?.week,
                offSeason = viewedSeason,
                nflWeeks = if (football) nflWeekList else emptyList(),
                selectedWeekId = selectedWeek?.id?.key,
                loadedWeekId = load.weekId,
                rowsByWeek = rowsByWeek,
            )
        }.stateIn(
            viewModelScope,
            // No grace of its own: uiState already waits five seconds before it stops, and a second grace here would
            // stack - the poll would keep running for ten seconds after the last subscriber left.
            SharingStarted.WhileSubscribed(0),
            ScoresUiState(selectedDate.value, leagueDay()),
        )

    /**
     * What every day this screen has seen had on disk, keyed by league and date; it accumulates, see where it is written.
     *
     * Unfiltered on purpose: the cache knows the games, not the favourites, so a settings change can re-filter
     * what is already here instead of reading the disk again. Both leagues are kept: [uiState] exposes only the
     * selected one, so switching league and back never draws the other league's games for a shared date.
     */
    private val rowsByDate = MutableStateFlow<Map<RememberedDay, List<Game>>>(emptyMap())

    /**
     * What the neighbour pages are read from: which dates sit beside the selection, in which league, and nothing else.
     *
     * The settings are deliberately absent. What the cache holds for a date does not depend on the favourites,
     * so a changed favourite set must not send the reader back to the disk - the filter is applied where the
     * state is built, from the snapshot that state exposes. The league is the one settings-derived input, and it is
     * distinct: a favourite change leaves it where it was, so a poll tick, a freshness change or an error leaves
     * these fields identical, which is what keeps the read unstarted.
     */
    private data class NeighbourRequest(
        val dates: List<String>,
        val selected: String,
        val league: League,
    )

    /**
     * The day on screen reduced to what decides which pages are read, and made distinct on it.
     *
     * Derived first: [dayState] itself changes on every poll, and only a moved date, a moved selection or a moved
     * league can change what the reader has to fetch.
     */
    private val neighbourRequest: Flow<NeighbourRequest> =
        combine(dayState, routedLeague) { day, league ->
            NeighbourRequest(
                dates = day.dateIndex.map { it.date }.distinct(),
                selected = day.selectedDate,
                league = league,
            )
        }.distinctUntilChanged()

    /**
     * What each day beside the selection had on disk, unfiltered, keyed by league and date.
     *
     * A transformLatest rather than a collector in init: it runs only while the UI is subscribed, restarts when the
     * request changes and leaves nothing running in a test that never collects. It warms the neighbours with the same
     * prefetch the schedule already uses - a fresh copy costs nothing - and then reads only what is on disk, so this
     * path can never turn into a request of its own. It reads and remembers, nothing else: the favourites are not
     * consulted here, so a settings change re-filters what is already held rather than reading the disk again.
     */
    private val neighbourRows: Flow<Map<RememberedDay, List<Game>>> =
        neighbourRequest
            .transformLatest { (dates, selected, league) ->
                // Football's neighbor pages are weeks the window already fetched, held in [nflWeekGames] and
                // exposed through the day state: reading dated cache copies for them would ask for days this
                // screen never pages to. Hockey reads its neighbors from disk below, exactly as it always has.
                if (league == League.NFL) {
                    emit(rowsByDate.value)
                    return@transformLatest
                }
                val at = dates.indexOf(selected)
                // The selection is included: a page draws from this map the moment it settles, and the day you settle on
                // has to have an entry of its own before its load lands.
                val wanted =
                    (listOf(selected) + listOf(dates.getOrNull(at - 1), dates.getOrNull(at + 1)))
                        .filterNotNull()
                        .distinct()
                if (wanted.isEmpty()) return@transformLatest
                val today = leagueDay()
                val repository = repositoryFor(league)
                val fresh =
                    wanted.associate { date ->
                        RememberedDay(league, date) to repository.cachedDay(date, today)?.games.orEmpty()
                    }
                // Accumulated, not replaced: the day you settle on is no longer beside the selection, so replacing the
                // map took its rows away at the exact moment the page needed them and the list drew one blank frame.
                // Bounded so a long session cannot grow it without limit.
                val merged =
                    (rowsByDate.value + fresh).let {
                        if (it.size <=
                            KEPT_DAYS
                        ) {
                            it
                        } else {
                            it.entries.drop(it.size - KEPT_DAYS).associate { e -> e.key to e.value }
                        }
                    }
                rowsByDate.value = merged
                emit(merged)
            }
            // Start from what is already remembered, so a re-subscription does not blank the neighbouring pages.
            .onStart { emit(rowsByDate.value) }

    /**
     * The state the screen draws: the loaded day, and the remembered days filtered with that same snapshot.
     *
     * [rowsByDate] holds what the cache returned, unfiltered; the filter is applied here, in the same combine
     * that carries [ScoresUiState.favouriteTeams] and [ScoresUiState.favouritesOnly]. That is what makes the two
     * inseparable: a new favourite set reaches the accent and the rows beside it within one emission, so the
     * pager can never fall back to rows filtered under a set the state no longer reports. A settings change
     * re-filters what is already remembered; only a moved selection sends the reader back to the cache.
     */
    val uiState: StateFlow<ScoresUiState> =
        combine(dayState, neighbourRows, routedLeague) { day, beside, league ->
            day.copy(rowsByDate = rowsFor(day, beside, league))
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScoresUiState(selectedDate.value, leagueDay()))

    /**
     * The remembered days of the selected league under [day]'s own snapshot: the same favourites that ordered
     * [ScoresUiState.rows] and that will draw the accent on these rows.
     *
     * The other league's days stay in the store and are not exposed. The off-season window is read as the session
     * holds it for this league, exactly as the read path did before, so the last games are still shown in full
     * regardless of the favourites.
     */
    private fun rowsFor(
        day: ScoresUiState,
        beside: Map<RememberedDay, List<Game>>,
        league: League,
    ): Map<String, List<Game>> {
        val season = offSeason.value[league]
        return beside
            .filterKeys { it.league == league }
            .mapKeys { it.key.date }
            .mapValues { (date, games) ->
                val filtered =
                    FavoritesOrdering.filter(
                        games,
                        day.favouriteTeams,
                        day.favouritesOnly,
                        allGames = season?.lastGameDate == date,
                    )
                ScoresOrdering.order(filtered.rows, day.favouriteTeams)
            }
    }

    /** Loads immediately, even when the cadence has stopped. A pull also reaches past a fresh cache. */
    fun refresh() {
        refreshTrigger.update { Trigger(count = it.count + 1, force = true) }
    }

    fun onPullToRefresh() = refresh()

    fun selectDate(date: String) {
        userPickedDate = true
        // Football pages are weeks, so a date picked off the calendar lands on the week containing it, and a
        // week id from the pager or the shelf lands on that week: both are held here as a date inside the
        // week, which is what every other reader of [selectedDate] already expects. Hockey keeps the date.
        if (routedLeague.value == League.NFL) {
            val weeks = nflWeeks.value
            val info = weeks.firstOrNull { it.id.key == date } ?: nflWeekInfoForDate(date, weeks)
            selectedDate.value = info?.let { representativeDate(it, date) } ?: date
        } else {
            selectedDate.value = date
        }
    }

    fun setFavouritesOnly(enabled: Boolean) {
        viewModelScope.launch {
            preferenceWrites.withLock {
                // The filter applies now even if it cannot be stored: a disk that refuses the write must not take the
                // process down, and a tap that appears to do nothing is worse than one that forgets after a restart.
                favouritesOnly.value = enabled
                try {
                    preferences.setFavouritesOnly(enabled)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // Not persisted; the session still honours the choice.
                }
            }
        }
    }

    fun setLeagueOrder(order: List<String>) {
        val reconciled = LeagueOrder.reconcile(order)
        // Publish immediately so a held handle follows the finger while durable writes serialize.
        leagueOrder.value = reconciled
        viewModelScope.launch {
            preferenceWrites.withLock {
                try {
                    preferences.setLeagueOrder(reconciled)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    // The order is already applied in this session; losing it on restart beats losing the app.
                }
            }
        }
    }

    /**
     * Stored preferences, with this session's unconfirmed choices taking precedence.
     *
     * The stored half observes: a favourite added on the team picker, or a write that lands after this screen opened,
     * reaches the list without anyone re-reading the file.
     */
    private fun settings(): Flow<Settings> =
        combine(
            combine(
                preferences.observeFavourites(),
                preferences.observeFavouritesOnly(),
                preferences.observeLeagueOrder(),
            ) { favourites, only, order -> Settings(favourites, only, order) },
            combine(favouritesOnly, leagueOrder) { only, order -> only to order },
        ) { stored, chosen ->
            Settings(stored.favourites, chosen.first ?: stored.only, chosen.second ?: stored.order)
        }

    /**
     * Warms the days either side of [date] once the selection has settled.
     *
     * The delay is the whole point: without it every day the user flicks past would start two speculative fetches.
     * A load that produced no slate schedules nothing - its neighbours would fail the same way, and a request whose
     * only outcome is an error is noise on a battery.
     *
     * Hockey warms the calendar days either side, exactly as it always has. Football warms nothing: its
     * neighbor pages are the weeks either side of the selection, and the week window fetched them already -
     * warming their days would spend dated requests on pages this screen never draws.
     */
    private fun schedulePrefetch(
        league: League,
        date: String,
        today: String,
        hasSlate: Boolean,
    ) {
        prefetchJob?.cancel()
        if (!hasSlate || league == League.NFL) return
        val repository = repositoryFor(league)
        prefetchJob =
            viewModelScope.launch {
                delay(PREFETCH_SETTLE_MS)
                repository.prefetchAdjacent(date, today)
            }
    }

    /**
     * Applies the off-season default once per session.
     *
     * A dark day's opening night is resolved from the feed's next game date. Only when the selection is
     * still the loaded "today" and the viewer has not picked a date may the resolver move it; a date
     * picked before this load completed therefore survives, and the check is repeated after the
     * resolver returns because the viewer may have picked while it ran. When opening night is unknown
     * the previous game date is the landing, exactly as before. The once-per-session flag is set by the
     * first successful load, so a refresh or the midnight rollover cannot move the selection or ask
     * the schedule walk again.
     *
     * Returns true when the selection moved; the current poll should end so the new day's load begins.
     */
    private suspend fun applyOffSeasonDefault(
        request: Request,
        day: ScoreDay?,
    ): Boolean {
        if (day == null) return false
        val window =
            SeasonWindow.of(
                hasGames = day.games.isNotEmpty(),
                previousGameDate = day.previousGameDate,
                nextGameDate = day.nextGameDate,
            )
        val darkDay = window as? SeasonWindow.Dark
        val lastGameDate = darkDay?.lastGameDate
        val nextGameDate = day.nextGameDate
        val stillToday =
            request.date == request.today &&
                selectedDate.value == request.today &&
                !userPickedDate

        // Opening night is resolved once per session, on the launch dark day only. A null answer is a
        // normal "not known yet" and never becomes an error on this screen.
        val league = request.league
        val knownOpening = offSeason.value[league]?.openingNight
        val opening =
            if (league !in resolvedLeagues && darkDay != null && stillToday && nextGameDate != null) {
                repositoryFor(league).openingNight(nextGameDate)?.let { OpeningNightUi(it, seasonLabel(it, league)) }
            } else {
                knownOpening
            }

        if (lastGameDate != null) {
            offSeason.update { seasons ->
                seasons +
                    (
                        league to
                            OffSeasonUi(
                                lastGameDate = lastGameDate,
                                nextGameDate = nextGameDate,
                                seasonLabel = seasonLabel(lastGameDate, league),
                                openingNight = opening,
                            )
                    )
            }
        }
        // A dark feed with no previous date has no finals landing; the league is still resolved.
        if (!resolvedLeagues.add(league)) return false
        // The resolver suspends; re-check that the viewer has not picked a date in the meantime.
        val stillSelectable =
            request.date == request.today &&
                selectedDate.value == request.today &&
                !userPickedDate
        if (!stillSelectable) return false
        val target = opening?.date ?: lastGameDate ?: return false
        if (target == request.date) return false
        selectedDate.value = target
        return true
    }

    /**
     * The card's season for [day] in [league]: NHL names its season by the span, so `20252026` is `2025–26`; NFL names
     * it by the year it starts, so the same July cut-over gives `2026`.
     */
    private fun seasonLabel(
        day: String,
        league: League,
    ): String =
        when (league) {
            League.NHL -> {
                val season = LeagueCalendar.seasonId(day)
                "${season.take(4)}–${season.takeLast(2)}"
            }

            League.NFL -> {
                LeagueCalendar.seasonStartYear(LocalDate.parse(day)).toString()
            }
        }

    /** One repository per league, and this is the only place a league is turned into one. */
    private fun repositoryFor(league: League): ScoresRepository =
        when (league) {
            League.NHL -> scores
            League.NFL -> nflScores
        }

    /**
     * Brings the NFL week window up to date for a poll about to start, and reports whether the selection
     * moved - in which case this poll ends and the new week's load begins, exactly as the off-season default
     * ends it.
     *
     * Called once, before the poll loop, and never from inside it: a poll tick costs its one week request and
     * must never call [ScoresRepository.nflWeekWindow]. The window is loaded for the week of today plus/minus
     * one week when NFL is shown, extended by one week on a side when the selection reaches that side's edge
     * page, and force-refreshed by a pull - a pull is told apart by its trigger count, so the date changes
     * that follow a pull do not ask again. The force fetch already read the selected week, so the poll that
     * follows it loads that week cache-aware rather than asking for it twice ([nflForceWindowPending]).
     *
     * The anchor a switch or a first landing asks for is the current week - the one whose range contains now,
     * or the next one when now falls between weeks, so Monday night and Tuesday show the week just played and
     * Wednesday the coming one - applied only here, and only while no date has been picked since the switch
     * (or since launch): a pick made while the window was still on its way is never overridden when it arrives.
     * After the last indexed week there is no current week, and the anchor is the last page held instead.
     */
    private suspend fun prepareNflWeeks(request: Request): Boolean {
        val repository = repositoryFor(League.NFL)
        if (request.trigger.force && request.trigger.count != nflForceRefreshSeen) {
            nflForceRefreshSeen = request.trigger.count
            val refreshed =
                repository.nflWeekWindow(
                    request.today,
                    weeksBefore = 1,
                    weeksAfter = 1,
                    forceRefresh = true,
                )
            mergeNflWindow(refreshed)
            nflWeeksLoaded = true
            nflExtensionSidesRequested.clear()
            nflAnchorPending = false
            nflForceWindowPending = true
        } else if (!nflWeeksLoaded) {
            val loaded =
                repository.nflWeekWindow(
                    request.today,
                    weeksBefore = 1,
                    weeksAfter = 1,
                    forceRefresh = false,
                )
            mergeNflWindow(loaded)
            nflWeeksLoaded = true
            nflExtensionSidesRequested.clear()
            if (nflAnchorPending) {
                nflAnchorPending = false
                if (!userPickedDate) {
                    val targetInfo =
                        (loaded.currentWeekId?.let { id -> nflWeeks.value.firstOrNull { it.id == id } })
                            ?: nflWeeks.value.lastOrNull()
                    val target = targetInfo?.let { representativeDate(it, request.today) }
                    if (target != null && target != selectedDate.value) {
                        selectedDate.value = target
                        return true
                    }
                }
            }
        }

        val weeks = nflWeeks.value
        if (weeks.isEmpty()) return false
        val selectedWeek = nflWeekInfoForDate(request.date, weeks) ?: return false
        if (selectedWeek.id.key == weeks.first().id.key) {
            val side = "before:${weeks.first().id.key}"
            if (side !in nflExtensionSidesRequested) {
                val more =
                    repository.nflWeekWindow(
                        representativeDate(weeks.first(), request.date),
                        weeksBefore = 1,
                        weeksAfter = 0,
                        forceRefresh = false,
                    )
                nflExtensionSidesRequested += side
                mergeNflWindow(more)
            }
        }
        val grown = nflWeeks.value
        if (grown.isNotEmpty() && selectedWeek.id.key == grown.last().id.key) {
            val side = "after:${grown.last().id.key}"
            if (side !in nflExtensionSidesRequested) {
                val more =
                    repository.nflWeekWindow(
                        representativeDate(grown.last(), request.date),
                        weeksBefore = 0,
                        weeksAfter = 1,
                        forceRefresh = false,
                    )
                nflExtensionSidesRequested += side
                mergeNflWindow(more)
            }
        }
        return false
    }

    /**
     * One window into the weeks and games held, newest answer winning a repeated week, in calendar order.
     *
     * A window fetched to extend an edge still names the current week from the clock, so it refreshes
     * [nflCurrentWeekId] the same way the first window does; only a window with no current week leaves it.
     */
    private fun mergeNflWindow(window: NflWeekWindow) {
        window.currentWeekId?.let { nflCurrentWeekId = it.key }
        // Past the last indexed week there is no current week, so the last games are the landing - the same
        // off-season window a dark hockey day states, derived here from the last game day the weeks hold.
        if (window.currentWeekId == null && window.weeks.isNotEmpty()) {
            val lastGameDate =
                window.weeks
                    .flatMap { it.gameDays }
                    .map { it.date }
                    .maxOrNull()
            if (lastGameDate != null) {
                offSeason.update { seasons ->
                    seasons +
                        (
                            League.NFL to
                                OffSeasonUi(
                                    lastGameDate = lastGameDate,
                                    nextGameDate = null,
                                    seasonLabel = seasonLabel(lastGameDate, League.NFL),
                                    openingNight = null,
                                )
                        )
                }
            }
        }
        val byId = (nflWeeks.value + window.weeks).associateBy { it.id.key }
        nflWeeks.value =
            byId.values.sortedWith(
                compareBy<NflWeekInfo> { it.startDate ?: "9999-99-99" }
                    .thenBy { it.id.seasonType }
                    .thenBy { it.id.week },
            )
        nflWeekGames.value = nflWeekGames.value + window.gamesByWeekId
    }

    /**
     * The week a date selects, among the weeks held.
     *
     * Adjacent ranges share the Wednesday between them (one ends at 02:59 Eastern, the next starts at 03:00),
     * so a Wednesday belongs to both stated ranges and to the later one, which is the week that has started.
     * A date before the first week selects the first, and a date after the last selects the last: there is no
     * week beyond either end to select.
     */
    private fun nflWeekInfoForDate(
        date: String,
        weeks: List<NflWeekInfo>,
    ): NflWeekInfo? {
        if (weeks.isEmpty()) return null
        val containing = weeks.filter { it.contains(date) }
        if (containing.isNotEmpty()) return containing.last()
        return weeks.firstOrNull { info -> info.startDate?.let { date < it } == true } ?: weeks.lastOrNull()
    }

    /** A date inside [info] to hold as the selection: its range's first day, else its first game day, else the fallback. */
    private fun representativeDate(
        info: NflWeekInfo,
        fallback: String,
    ): String = info.startDate ?: info.gameDays.firstOrNull()?.date ?: fallback

    /**
     * One week's load as the day carrier the poll loop already speaks: the week's games, with the previous and
     * next game days of the weeks around it, which is all the off-season rule reads from a day.
     *
     * The games are also folded into [nflWeekGames], so the page the poll just read is the page a neighbor
     * draws from the window, whichever arrived last. No dated request is made on this path.
     */
    private suspend fun loadNflWeekAsDay(
        request: Request,
        force: Boolean,
        repository: ScoresRepository,
    ): Loadable<ScoreDay> {
        val weeks = nflWeeks.value
        val info = nflWeekInfoForDate(request.date, weeks) ?: return Loadable(null, Freshness.Missing, null)
        val loaded =
            repository.loadNflWeek(
                weekId = info.id,
                today = request.today,
                weekStart = info.startDate,
                weekEnd = info.endDate,
                forceRefresh = force,
            )
        val page = loaded.data
        if (page != null) {
            nflWeekGames.update { held -> held + (info.id.key to page.games) }
        }
        val gameDays =
            weeks
                .flatMap { it.gameDays }
                .map { it.date }
                .distinct()
                .sorted()
        val start = info.startDate ?: gameDays.firstOrNull { it >= request.date } ?: request.date
        val end = info.endDate ?: gameDays.lastOrNull { it <= request.date } ?: request.date
        val day =
            page?.let {
                ScoreDay(
                    date = request.date,
                    games = it.games,
                    dateIndex = emptyList(),
                    droppedCount = it.droppedCount,
                    previousGameDate = gameDays.lastOrNull { date -> date < start },
                    nextGameDate = gameDays.firstOrNull { date -> date > end },
                    week = info.id.week,
                )
            }
        return Loadable(day, loaded.freshness, loaded.error)
    }

    private fun pollDay(request: Request): Flow<DayLoad> =
        flow {
            // The request carries the league, and a change of league restarts this flow, so one repository serves it all.
            val repository = repositoryFor(request.league)
            // A league switch rebuilds the selection for the new league: the date picked under the other
            // league is released, the new league starts from today, and its own startup default - the NFL
            // index anchor below, or hockey's off-season landing in the load that follows - chooses again.
            // The very first poll is no switch: a date picked before it lands still stands.
            val switchedLeague = lastPollLeague != null && lastPollLeague != request.league
            lastPollLeague = request.league
            if (switchedLeague) {
                userPickedDate = false
                resolvedLeagues.remove(request.league)
                if (request.league == League.NFL) {
                    nflAnchorPending = true
                    nflWeeksLoaded = false
                    nflExtensionSidesRequested.clear()
                }
                if (selectedDate.value != request.today) {
                    selectedDate.value = request.today
                    return@flow
                }
            }
            if (request.league == League.NFL && prepareNflWeeks(request)) return@flow
            val nflWeekId =
                if (request.league == League.NFL) {
                    nflWeekInfoForDate(request.date, nflWeeks.value)?.id?.key
                } else {
                    null
                }
            var value: Loadable<ScoreDay> =
                retained?.takeIf { it.date == request.date && it.league == request.league }?.value
                    ?: Loadable(null, Freshness.Missing, null)
            // Only a new upstream start announces progress: a pull-to-refresh, a date change, or the
            // midnight rollover, each of which begins a fresh flow. A cadence tick loads silently,
            // because a live game polling every 25 seconds would otherwise flash a progress indicator
            // on the primary screen for the length of every request.
            var announceProgress = true
            // Consecutive failures, reset by any answer. The cadence cannot be derived from a slate we do not have:
            // an offline cold start has no games, so the normal policy would return null and stop the loop for good.
            var failedAttempts = 0
            // Only the load that starts this flow can be forced. The cadence below it is polling, and polling must
            // keep honouring a fresh cache instead of hammering the feed every 25 seconds.
            var forceNext = request.trigger.force
            while (currentCoroutineContext().isActive) {
                if (announceProgress) {
                    emit(
                        DayLoad(
                            request.date,
                            request.today,
                            value,
                            refreshing = true,
                            league = request.league,
                            weekId = nflWeekId,
                        ),
                    )
                }
                // Always load first on resubscription; the repository checks its own freshness itself.
                // Football loads its week - one week request per tick and no dated one - and a pull whose
                // window was just force-fetched by [prepareNflWeeks] reads that copy rather than asking twice.
                value =
                    when {
                        request.league == League.NFL -> {
                            val forceWeek = forceNext && !nflForceWindowPending
                            forceNext = false
                            nflForceWindowPending = false
                            loadNflWeekAsDay(request, forceWeek, repository)
                        }

                        forceNext -> {
                            forceNext = false
                            repository.refreshDay(request.date, request.today)
                        }

                        else -> {
                            repository.loadDay(request.date, request.today)
                        }
                    }
                if (applyOffSeasonDefault(request, value.data)) return@flow
                val loaded =
                    DayLoad(
                        request.date,
                        request.today,
                        value,
                        refreshing = false,
                        league = request.league,
                        weekId = nflWeekId,
                    )
                retained = loaded
                schedulePrefetch(request.league, request.date, request.today, hasSlate = value.data != null)
                emit(loaded)
                announceProgress = false
                // A blocked host is a refusal, not a transport failure: asking again earns the same refusal. Stop
                // the loop rather than re-asking on the normal cadence; a new upstream start - a refresh, a date
                // change, the midnight rollover - tries once more. This is what makes LoadError.Blocked's promise
                // ("not retried on the normal cadence") true instead of merely written down.
                if (value.error is LoadError.Blocked) break
                val now = clock.now()
                val error = value.error
                val wait =
                    if (error != null) {
                        failedAttempts += 1
                        val backoff = PollPolicy.backoff(failedAttempts, jitter)
                        // A rate limit is an instruction, not a suggestion: wait at least as long as it asked, and
                        // keep the larger of the two so a small Retry-After cannot short-circuit the backoff.
                        val retryAfter = (error as? LoadError.Http)?.retryAfter
                        if (retryAfter != null && retryAfter > backoff) retryAfter else backoff
                    } else {
                        failedAttempts = 0
                        // The current week is today's slate however its representative date reads: a week
                        // that started Thursday is still today on Tuesday, and its late games still poll.
                        val viewingDate =
                            if (request.league == League.NFL && nflWeekId != null && nflWeekId == nflCurrentWeekId) {
                                request.today
                            } else {
                                request.date
                            }
                        PollPolicy.nextDelay(
                            now,
                            viewingDate,
                            LeagueCalendar.leagueDay(now, deviceZone),
                            value.data?.games.orEmpty(),
                            LeagueTiming.of(request.league),
                        ) ?: break
                    }
                delay(wait)
            }
        }

    // Midnight must wake even a completed poll flow. Calendar arithmetic handles 23/25-hour DST days.
    private fun leagueDays(): Flow<String> =
        flow {
            while (currentCoroutineContext().isActive) {
                val now = clock.now()
                val date = LeagueCalendar.leagueDate(now, deviceZone)
                emit(date.toString())
                delay(date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(deviceZone) - now)
            }
        }

    /** The day the app is browsing. One definition, shared with Standings, so the two tabs never disagree. */
    private fun leagueDay(): String = LeagueCalendar.leagueDay(clock.now(), deviceZone)

    private data class Request(
        val date: String,
        val today: String,
        val trigger: Trigger,
        val league: League,
    )

    /**
     * [count] exists so a refresh is a distinct event even when nothing else changed; [force] says the load that
     * starts this flow came from the user, and only that first load may bypass a fresh cache.
     */
    private data class Trigger(
        val count: Long = 0,
        val force: Boolean = false,
    )

    private data class Settings(
        val favourites: Set<TeamKey>,
        val only: Boolean,
        val order: List<String>,
    )

    private companion object {
        /** Long enough that flicking through dates does not prefetch every pass, short enough to feel instant. */
        const val PREFETCH_SETTLE_MS = 500L

        /** Matches the list's grace period: a rotation must not restart the drawer's collection. */
        const val GRACE_MILLIS = 5_000L

        const val DEFAULT_LEAGUE = "nhl"
    }

    private data class DayLoad(
        val date: String,
        val today: String,
        val value: Loadable<ScoreDay>,
        val refreshing: Boolean,
        val league: League,
        /** The NFL week this load read, named by its key; null for hockey, whose loads are days. */
        val weekId: String? = null,
    )

    /** Two leagues share dates, so a remembered day is named by its league as well as its date. */
    private data class RememberedDay(
        val league: League,
        val date: String,
    )
}

/**
 * The drawer's own state, derived from preferences alone.
 *
 * Deliberately not a slice of [ScoresUiState]: the drawer is reachable from every tab, including ones that show no
 * games, and opening it must never be the reason a feed request happens.
 */
data class DrawerUi(
    val favouriteCount: Int = 0,
    val favouritesOnly: Boolean = true,
    val leagueOrder: List<String> = LeagueOrder.canonical,
    val selectedLeagueId: String = "myTeams",
)
