package net.montycasa.roux.ui.team

import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflClubRoster
import net.montycasa.roux.domain.model.NflClubSchedule
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflRosterPlayer
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.NflStatCategory
import net.montycasa.roux.domain.model.NflStatLine
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.domain.repo.NflClubRosterRepository
import net.montycasa.roux.domain.repo.NflClubScheduleRepository
import net.montycasa.roux.domain.repo.NflClubStatisticsRepository
import net.montycasa.roux.domain.repo.NflStandingsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The page's four sources load independently: one failing must not take another's content away. */
@OptIn(ExperimentalCoroutinesApi::class)
class NflTeamPageViewModelTest {
    private val scheduler = TestCoroutineScheduler()
    private val stores = mutableListOf<ViewModelStore>()
    private val bills = TeamKey(League.NFL, "BUF")

    @Before
    fun setup() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
    }

    @After
    fun teardown() {
        stores.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    @Test
    fun allFourSourcesLoadOnOpen() =
        runTest {
            val schedule = FakeSchedule()
            val roster = FakeRoster()
            val statistics = FakeStatistics()
            val standings = FakeStandings()

            val vm = model(schedule, roster, statistics, standings)
            runCurrent()

            assertEquals(1, schedule.calls)
            assertEquals(1, roster.calls)
            assertEquals(1, statistics.calls)
            assertEquals(1, standings.calls)
            assertTrue("the schedule is on screen", vm.uiState.value.season != null)
            assertTrue("the roster is ready for its tab", vm.uiState.value.roster != null)
            assertTrue("the statistics are ready for their tab", vm.uiState.value.statistics != null)
            assertTrue("the ranks are ready for their tab", vm.uiState.value.ranking != null)
            assertEquals(false, vm.uiState.value.loading)
            assertEquals(false, vm.uiState.value.rosterLoading)
            assertEquals(false, vm.uiState.value.statisticsLoading)
        }

    @Test
    fun aFailedRosterLeavesTheSeasonOnScreen() =
        runTest {
            val vm = model(FakeSchedule(), FakeRoster(failure = LoadError.Network))
            runCurrent()

            assertTrue(vm.uiState.value.season != null)
            assertNull(vm.uiState.value.roster)
            assertEquals(LoadError.Network, vm.uiState.value.rosterError)
            assertNull(vm.uiState.value.error)
        }

    @Test
    fun aFailedSeasonLeavesTheRosterOnScreen() =
        runTest {
            val vm = model(FakeSchedule(failure = LoadError.Network), FakeRoster())
            runCurrent()

            assertTrue(vm.uiState.value.roster != null)
            assertNull(vm.uiState.value.season)
            assertEquals(LoadError.Network, vm.uiState.value.error)
            assertNull(vm.uiState.value.rosterError)
        }

    @Test
    fun aFailedStatisticsLoadLeavesTheSeasonAndRosterOnScreen() =
        runTest {
            val vm = model(FakeSchedule(), FakeRoster(), FakeStatistics(failure = LoadError.Network))
            runCurrent()

            assertTrue(vm.uiState.value.season != null)
            assertTrue(vm.uiState.value.roster != null)
            assertNull(vm.uiState.value.statistics)
            assertEquals(LoadError.Network, vm.uiState.value.statisticsError)
            assertNull(vm.uiState.value.error)
            assertNull(vm.uiState.value.rosterError)
        }

    @Test
    fun aFailedStandingsLoadLeavesTheStatisticsAndTheOtherTabsOnScreen() =
        runTest {
            val vm = model(FakeSchedule(), FakeRoster(), FakeStatistics(), FakeStandings(failure = LoadError.Network))
            runCurrent()

            assertTrue("the category cards are independent of the ranks", vm.uiState.value.statistics != null)
            assertTrue(vm.uiState.value.season != null)
            assertTrue(vm.uiState.value.roster != null)
            assertNull("no ranking can be drawn from a failed table", vm.uiState.value.ranking)
            assertEquals(
                LoadError.Network,
                vm.uiState.value.standings
                    ?.error,
            )
            assertNull(vm.uiState.value.statisticsError)
        }

    @Test
    fun refreshingTheRosterDoesNotAskForTheOtherTabsAgain() =
        runTest {
            val schedule = FakeSchedule()
            val roster = FakeRoster()
            val statistics = FakeStatistics()
            val vm = model(schedule, roster, statistics)
            runCurrent()

            vm.refreshRoster()
            runCurrent()

            assertEquals(1, schedule.calls)
            assertEquals(2, roster.calls)
            assertEquals(1, statistics.calls)
        }

    @Test
    fun refreshingStatisticsDoesNotAskForTheOtherTabsAgain() =
        runTest {
            val schedule = FakeSchedule()
            val roster = FakeRoster()
            val statistics = FakeStatistics()
            val vm = model(schedule, roster, statistics)
            runCurrent()

            vm.refreshStatistics()
            runCurrent()

            assertEquals(1, schedule.calls)
            assertEquals(1, roster.calls)
            assertEquals(2, statistics.calls)
        }

    private fun model(
        schedule: NflClubScheduleRepository,
        roster: NflClubRosterRepository,
        statistics: NflClubStatisticsRepository = FakeStatistics(),
        standings: NflStandingsRepository = FakeStandings(),
    ): NflTeamPageViewModel {
        val store = ViewModelStore().also { stores += it }
        return NflTeamPageViewModel(schedule, roster, statistics, standings, bills).also { store.put("vm", it) }
    }

    private class FakeSchedule(
        private val failure: LoadError? = null,
    ) : NflClubScheduleRepository {
        var calls = 0

        override suspend fun schedule(
            club: TeamKey,
            anyGameLive: Boolean,
        ): Loadable<NflClubSchedule?> {
            calls++
            val data =
                if (failure == null) {
                    NflClubSchedule(seasonYear = 2026, team = TeamRef(club, name = "Buffalo Bills"))
                } else {
                    null
                }
            return Loadable(data, if (failure == null) Freshness.Fresh else Freshness.Missing, failure)
        }
    }

    private class FakeRoster(
        private val failure: LoadError? = null,
    ) : NflClubRosterRepository {
        var calls = 0

        override suspend fun roster(club: TeamKey): Loadable<NflClubRoster?> {
            calls++
            val data =
                if (failure == null) {
                    NflClubRoster(
                        team = TeamRef(club, name = "Buffalo Bills"),
                        players =
                            listOf(
                                NflRosterPlayer(
                                    id = "1",
                                    name = "Josh Allen",
                                    jersey = "17",
                                    positionAbbreviation = "QB",
                                    positionName = "Quarterback",
                                ),
                            ),
                    )
                } else {
                    null
                }
            return Loadable(data, if (failure == null) Freshness.Fresh else Freshness.Missing, failure)
        }
    }

    private class FakeStandings(
        private val failure: LoadError? = null,
    ) : NflStandingsRepository {
        var calls = 0

        override suspend fun conferences(anyGameLive: Boolean): Loadable<List<NflStandingTable>> {
            calls++
            val data =
                if (failure == null) {
                    listOf(
                        NflStandingTable(
                            name = "AFC",
                            rows =
                                listOf(
                                    NflStandingRow(
                                        team = TeamRef(TeamKey(League.NFL, "BUF"), name = "Buffalo Bills"),
                                        pointsFor = 313,
                                        pointsAgainst = 208,
                                        differential = 105,
                                        winPercent = ".900",
                                    ),
                                    NflStandingRow(
                                        team = TeamRef(TeamKey(League.NFL, "NYJ"), name = "New York Jets"),
                                        pointsFor = 221,
                                        pointsAgainst = 278,
                                        differential = -57,
                                        winPercent = ".273",
                                    ),
                                ),
                        ),
                    )
                } else {
                    null
                }
            return Loadable(data, if (failure == null) Freshness.Fresh else Freshness.Missing, failure)
        }

        override suspend fun divisions(
            conference: NflConference,
            anyGameLive: Boolean,
        ): Loadable<List<NflStandingTable>> = error("the team page never asks for divisions")
    }

    private class FakeStatistics(
        private val failure: LoadError? = null,
    ) : NflClubStatisticsRepository {
        var calls = 0

        override suspend fun statistics(club: TeamKey): Loadable<NflTeamStatistics?> {
            calls++
            val data =
                if (failure == null) {
                    NflTeamStatistics(
                        team = TeamRef(club, name = "Buffalo Bills"),
                        seasonLabel = "2026",
                        categories =
                            listOf(
                                NflStatCategory(
                                    name = "passing",
                                    displayName = "Passing",
                                    stats = listOf(NflStatLine("Completion Percentage", "CMP%", "63.3", "62.541")),
                                ),
                            ),
                    )
                } else {
                    null
                }
            return Loadable(data, if (failure == null) Freshness.Fresh else Freshness.Missing, failure)
        }
    }
}

/**
 * The header's place line is counted in playoff-seed order, not the order the feed writes its conference table in.
 *
 * The captured NFC table is ranked by record - the third and fourth seeds sit below the eighth and ninth - so the two
 * orders disagree for the Giants: the table's eighth row, holding seed 3. Counting the rows as written would print
 * "8th in the NFC", which is a place no part of football states.
 */
class NflTeamConferencePlaceTest {
    private val tables = NflTeamPageFixtures.standings()

    private fun state(key: String) =
        NflTeamPageUiState(teamKey = TeamKey(League.NFL, key), standings = Loadable(tables, Freshness.Fresh, null))

    @Test
    fun aPlaceCountsTheSeedsNotTheFeedsRowOrder() {
        assertEquals(NflConference.NFC, state("NYG").conference)
        assertEquals(3, state("NYG").conferencePlace)
    }

    @Test
    fun theConferencesAreReadFromTheTablesOwnNames() {
        assertEquals(NflConference.AFC, state("BUF").conference)
        assertEquals(1, state("BUF").conferencePlace)
        assertEquals(NflConference.NFC, state("SF").conference)
        assertEquals(1, state("SF").conferencePlace)
    }

    @Test
    fun aClubTheTablesDoNotStateHasNoPlace() {
        val absent = state("XYZ")
        assertNull(absent.conference)
        assertNull(absent.conferencePlace)
    }
}
