package net.montycasa.roux.ui.team

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.FootballResult
import net.montycasa.roux.domain.model.NflClubRoster
import net.montycasa.roux.domain.model.NflClubSchedule
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.model.resultFor
import net.montycasa.roux.domain.policy.NflLeagueRanking
import net.montycasa.roux.domain.repo.NflClubRosterRepository
import net.montycasa.roux.domain.repo.NflClubScheduleRepository
import net.montycasa.roux.domain.repo.NflClubStatisticsRepository
import net.montycasa.roux.domain.repo.NflStandingsRepository
import net.montycasa.roux.ui.standings.conferenceOf
import net.montycasa.roux.ui.standings.conferenceTable
import net.montycasa.roux.ui.standings.seedOrder

/**
 * A football club's page.
 *
 * The page has four independent requests: the season carries the record, the schedule and the bye, the roster carries
 * the Roster tab, the statistics carry the Team Stats tab's category cards, and the standings carry the ranks drawn
 * above them. They are loaded together but kept apart here, so one failure cannot take another tab's content away.
 */
data class NflTeamPageUiState(
    val teamKey: TeamKey,
    val team: TeamRef? = null,
    val season: NflClubSchedule? = null,
    val loading: Boolean = true,
    val error: LoadError? = null,
    val stale: Freshness.Stale? = null,
    val roster: NflClubRoster? = null,
    val rosterLoading: Boolean = true,
    val rosterError: LoadError? = null,
    val rosterStale: Freshness.Stale? = null,
    val statistics: NflTeamStatistics? = null,
    val statisticsLoading: Boolean = true,
    val statisticsError: LoadError? = null,
    val statisticsStale: Freshness.Stale? = null,
    /**
     * The two conference tables the ranks are projected from. Null until the read has arrived, so a standings
     * failure has nothing to draw rather than an empty card, and it lives apart from the statistics so either
     * failure leaves the other half of the tab alone.
     */
    val standings: Loadable<List<NflStandingTable>>? = null,
) {
    /** The club's ranks, or null when the club is not in the tables (or they have not arrived). */
    val ranking: NflLeagueRanking?
        get() = standings?.data?.let { NflLeagueRanking.of(it, teamKey) }

    /** The conference whose table states this club, so the header can say which race the place is in. */
    val conference: NflConference?
        get() = standings?.data?.let { conferenceOf(it, teamKey) }

    /**
     * The club's place among its conference, counted in playoff-seed order because that is the order a football
     * conference is read in (the feed ranks its conference table by record, which disagrees with the seeds whenever a
     * division leader is worse than a wild card). Null until the tables arrive, and null when they do not state the
     * club - a place the feed never stated is not printed as one.
     */
    val conferencePlace: Int?
        get() {
            val conference = conference ?: return null
            val tables = standings?.data ?: return null
            val rows = conferenceTable(tables, conference)?.rows ?: return null
            val position = seedOrder(rows).indexOfFirst { it.team.key == teamKey }
            return if (position < 0) null else position + 1
        }

    /** `8-1-0`, the way football writes it: the tie is printed even when it is zero. Null until a game is final. */
    val record: String? by lazy {
        val games = season?.entries.orEmpty().filterIsInstance<net.montycasa.roux.domain.model.NflSeasonEntry.Game>()
        if (games.isEmpty()) return@lazy null
        val results = games.map { it.game.resultFor(teamKey) }
        if (results.all { it == FootballResult.Unplayed }) return@lazy null
        val wins = results.count { it == FootballResult.Win }
        val losses = results.count { it == FootballResult.Loss }
        val ties = results.count { it == FootballResult.Tie }
        "$wins-$losses-$ties"
    }
}

class NflTeamPageViewModel(
    private val schedule: NflClubScheduleRepository,
    private val roster: NflClubRosterRepository,
    private val statistics: NflClubStatisticsRepository,
    private val standings: NflStandingsRepository,
    private val teamKey: TeamKey,
) : ViewModel() {
    private val mutableState = MutableStateFlow(NflTeamPageUiState(teamKey = teamKey))
    val uiState: StateFlow<NflTeamPageUiState> = mutableState.asStateFlow()

    init {
        refresh()
    }

    /** Reloads every tab. The schedule tab's retry uses this; the other tabs have their own. */
    fun refresh() {
        loadSchedule()
        loadRoster()
        loadStatistics()
        loadStandings()
    }

    /** Reloads the roster alone, so a failed roster does not also ask the feed for the season again. */
    fun refreshRoster() {
        loadRoster()
    }

    /** Reloads the statistics alone, so a failed Team Stats tab does not ask the feed for anything else. */
    fun refreshStatistics() {
        loadStatistics()
    }

    private fun loadSchedule() {
        mutableState.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                // No live-game signal reaches this page, so the loader applies its idle window, exactly as the
                // standings page does.
                val loadable = schedule.schedule(teamKey, anyGameLive = false)
                mutableState.update { state ->
                    state.copy(
                        team = loadable.data?.team ?: state.team,
                        season = loadable.data ?: state.season,
                        // A failed refresh over a season already on screen keeps the season and reports the failure.
                        loading = false,
                        error = loadable.error,
                        stale = loadable.freshness as? Freshness.Stale,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    private fun loadRoster() {
        mutableState.update { it.copy(rosterLoading = true, rosterError = null) }
        viewModelScope.launch {
            try {
                val loadable = roster.roster(teamKey)
                mutableState.update { state ->
                    state.copy(
                        // A roster answer also names the club, so a failed season still gets a header.
                        team = loadable.data?.team ?: state.team,
                        roster = loadable.data ?: state.roster,
                        rosterLoading = false,
                        rosterError = loadable.error,
                        rosterStale = loadable.freshness as? Freshness.Stale,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    private fun loadStatistics() {
        mutableState.update { it.copy(statisticsLoading = true, statisticsError = null) }
        viewModelScope.launch {
            try {
                val loadable = statistics.statistics(teamKey)
                mutableState.update { state ->
                    state.copy(
                        // A statistics answer also names the club, so a failed season still gets a header.
                        team = loadable.data?.team ?: state.team,
                        statistics = loadable.data ?: state.statistics,
                        statisticsLoading = false,
                        statisticsError = loadable.error,
                        statisticsStale = loadable.freshness as? Freshness.Stale,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    /**
     * The ranks' input only. The same call and the same flag the football standings page uses, so the tab adds no
     * request of its own and reads the table the app already caches.
     */
    private fun loadStandings() {
        viewModelScope.launch {
            try {
                val loadable = standings.conferences(anyGameLive = false)
                // The loadable is kept whole: its data, when the repository had a cached table, still draws the
                // ranks, and its failure stays distinguishable from a table that has not arrived yet.
                mutableState.update { state -> state.copy(standings = loadable) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }
}
