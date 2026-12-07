package net.montycasa.roux.ui.team

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.ClubGame
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.NflClubSchedule
import net.montycasa.roux.domain.model.NflSeasonEntry
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.util.Locale
import kotlin.time.Instant

/** Football's club page: what it states about a season, and what it refuses to state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflTeamPageScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val bills = TeamKey(League.NFL, "BUF")

    private fun show(
        state: NflTeamPageUiState,
        onRetry: () -> Unit = {},
        onRosterRetry: () -> Unit = {},
        onStatsRetry: () -> Unit = {},
    ) {
        rule.setContent {
            RouxTheme {
                NflTeamPageScreen(
                    state = state,
                    onBack = {},
                    onRetry = onRetry,
                    onRosterRetry = onRosterRetry,
                    onStatsRetry = onStatsRetry,
                    zone = ZoneId.of("America/New_York"),
                    locale = Locale.US,
                )
            }
        }
    }

    @Test
    fun thePageStatesTheClubsRecordAndItsSeason() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills, name = "Buffalo Bills"), season = season(), loading = false))

        rule.onNodeWithTag("nflTeam.name").assertIsDisplayed()
        // The name is stated twice, as hockey's header states it: once as the small page title beside the back
        // control and once as the card's title.
        rule.onAllNodesWithText("Buffalo Bills").assertCountEquals(2)
        // Two wins, one loss, no tie: football writes the zero tie rather than dropping it. The record and the season
        // are two texts, as hockey's record and points are, so the line reads "2-1-0" then "2026".
        rule.onNodeWithTag("nflTeam.record").assertTextEquals("2-1-0")
        rule.onNodeWithTag("nflTeam.points").assertTextEquals("2026")
    }

    /**
     * Hockey's header says where the club stands. Football's says the one standing its tables state: the club's place
     * among its conference, counted in playoff-seed order. In the captured AFC table the Bills hold seed 1, so the
     * line reads "1st in the AFC" - the conference's own name, not the feed's long one.
     */
    @Test
    fun theHeaderStatesTheClubsPlaceInItsConference() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.place.conference").assertTextEquals("1st in the AFC")
        // Football states no division or league place on this page, so neither slot is filled.
        rule.onNodeWithTag("nflTeam.place.division").assertDoesNotExist()
        rule.onNodeWithTag("nflTeam.place.league").assertDoesNotExist()
    }

    /** A club the tables do not state gets no place line at all, rather than a placeholder or a "—". */
    @Test
    fun aClubTheTablesDoNotStateHasNoPlaceLine() {
        show(NflTeamPageFixtures.buffalo().copy(standings = Loadable(emptyList(), Freshness.Fresh, null)))

        rule.onNodeWithTag("nflTeam.place.conference").assertDoesNotExist()
    }

    @Test
    fun aFootballClubIsHeadedLikeAHockeyClub() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.header").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.crest").assertWidthIsEqualTo(56.dp)
        // Hockey's title, not the old flat row's titleLarge/SemiBold.
        assertEquals(24.sp, textStyle("nflTeam.name").fontSize)
        assertEquals(FontWeight.Bold, textStyle("nflTeam.name").fontWeight)
        rule.onNodeWithTag("nflTeam.record").assertTextEquals("2-1-0")
        rule.onNodeWithTag("nflTeam.points").assertTextEquals("2026")
    }

    @Test
    fun theScheduleIsReadInMonthsAsHockeysIs() {
        show(NflTeamPageFixtures.buffalo())

        // Hockey's list opens each month with a heading; football's did not, which is most of why the two pages read
        // differently even once the rows matched.
        rule.onNodeWithText("September", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun theNextGameIsMarkedInWords() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithText("Next", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun anOpponentIsNamedByTheFeedAndNotByAnotherLeague() {
        // The football feed states most clubs only in `nickname`; before the adapter read it the page fell through to a
        // table that knows hockey alone, so Detroit was printed as the Red Wings.
        show(NflTeamPageFixtures.buffalo())

        rule.onAllNodesWithText("Red Wings", substring = true, useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithText("Sabres", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aFailedRosterOffersTheSharedRetry() {
        show(NflTeamPageFixtures.buffalo().copy(roster = null, rosterError = LoadError.Network))

        rule.onNodeWithTag("nflTeam.tab.Roster").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflTeam.roster.failure").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.rosterRetry").assertExists()
    }

    @Test
    fun aWinStatesThisClubsScoreFirst() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), season = season(), loading = false))

        rule.onNodeWithText("W 36–31").assertIsDisplayed()
    }

    @Test
    fun aLossStatesThisClubsScoreFirstRatherThanTheWinners() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), season = season(), loading = false))

        // Buffalo is home and scores 17 against Miami's 24: a loss reads from Buffalo's side, not the winner's.
        rule.onNodeWithText("L 17–24").assertIsDisplayed()
    }

    @Test
    fun theByeIsARowOfItsOwn() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), season = season(), loading = false))

        rule.onNodeWithTag("nflTeam.bye").assertIsDisplayed()
        rule.onNodeWithText("Bye").assertIsDisplayed()
    }

    @Test
    fun anUnplayedGameStatesItsKickoffAndNoScore() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), season = season(), loading = false))

        // 17:00Z on 13 September is 1:00 PM in New York, which is where the reader is. The day sits above the time,
        // the way hockey stacks a kickoff, because the whole date on one line squeezed the opponent out of the row.
        rule.onNode(hasText("Sun, Sep 13")).assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.result.4").assertTextEquals("1:00 PM")
    }

    @Test
    // The phone window the screenshot matrix uses: the row is narrow enough that a one-line kickoff squeezes the
    // matchup, which is the defect this pins. At 411 dp the same code fits and the test could not see it.
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h923dp-mdpi")
    fun anUnplayedGameStillNamesItsOpponent() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), season = season(), loading = false))

        // The date used to take the row's whole width and ellipsise the matchup to nothing.
        rule.onNodeWithTag("nflTeam.game.4").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.game.4.name").assertTextEquals("vs Chiefs")
        // Width is the property that changed: the date used to take the row and the matchup was cut to an ellipsis.
        rule.onNodeWithTag("nflTeam.game.4.name").assertWidthIsAtLeast(60.dp)
    }

    @Test
    fun aFailedSeasonOffersARetry() {
        var retried = 0
        show(
            NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), loading = false, error = LoadError.Network),
            onRetry = { retried++ },
        )

        rule.onNodeWithTag("nflTeam.retry").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun aSeasonThatHasNotLoadedYetSaysSoRatherThanShowingAnEmptyTable() {
        show(NflTeamPageUiState(teamKey = bills, team = TeamRef(bills), loading = true))

        rule.onNodeWithTag("nflTeam.loading").assertIsDisplayed()
    }

    @Test
    fun theScheduleIsTheTabThePageOpensOn() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.tab.Schedule").assertIsSelected()
        rule.onNodeWithTag("nflTeam.schedule").assertIsDisplayed()
        // The neighbouring page is composed ahead of a swipe, but it is not the page on screen.
        rule.onNodeWithTag("nflTeam.roster").assertIsNotDisplayed()
    }

    @Test
    fun theTabRowExposesThreeTabsAndTeamStatsShowsTheStatisticsCard() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.tab.Schedule").assertExists()
        rule.onNodeWithTag("nflTeam.tab.Roster").assertExists()
        rule.onNodeWithTag("nflTeam.tab.TeamStats").assertExists()

        rule.onNodeWithTag("nflTeam.tab.TeamStats").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflTeam.stats").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.statsCategory.passing").assertIsDisplayed()
        rule.onNodeWithText("Passing").assertIsDisplayed()

        // The third page does not take the schedule away: the reader can walk back to it.
        rule.onNodeWithTag("nflTeam.tab.Schedule").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("nflTeam.schedule").assertIsDisplayed()
    }

    @Test
    fun theTeamStatsTabShowsTheRanksCardAboveTheCategoryCards() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.tab.TeamStats").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflTeam.ranks").assertIsDisplayed()
        rule.onNodeWithText("Points For").assertIsDisplayed()
        val ranks = rule.onNodeWithTag("nflTeam.ranks").fetchSemanticsNode().boundsInRoot
        val category = rule.onNodeWithTag("nflTeam.statsCategory.passing").fetchSemanticsNode().boundsInRoot
        assertTrue("the ranks sit above the first category card", ranks.bottom <= category.top)
    }

    @Test
    fun aFailedStandingsLoadLeavesTheCategoryCardsInPlace() {
        show(
            NflTeamPageFixtures
                .buffalo()
                .copy(standings = Loadable(null, Freshness.Missing, LoadError.Network)),
        )

        rule.onNodeWithTag("nflTeam.tab.TeamStats").performClick()
        rule.waitForIdle()

        // No ranking means no card at all - not an empty one and not an error block - but the statistics are
        // their own request and stay exactly where they were.
        rule.onAllNodesWithTag("nflTeam.ranks").assertCountEquals(0)
        rule.onNodeWithTag("nflTeam.statsCategory.passing").assertIsDisplayed()
    }

    @Test
    fun theRosterTabRendersJerseyNamePositionAndStatus() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.tab.Roster").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflTeam.roster").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.rosterRow.allen").assertIsDisplayed()
        rule.onNodeWithText("Josh Allen").assertIsDisplayed()
        rule.onNodeWithText("QB").assertIsDisplayed()
        // The row leads with the photo; the number lives on the player's own page.
        rule.onNodeWithTag("nflTeam.rosterHeadshot.allen").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.rosterStatus.allen").assertTextEquals("Active")
        rule.onNodeWithTag("nflTeam.rosterStatus.durant").assertTextEquals("Day-To-Day")
    }

    @Test
    fun aPlayerWithNoHeadshotShowsHisInitialsAndNoNumber() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.tab.Roster").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflTeam.rosterRow.kohou").assertIsDisplayed()
        // The photo stands in for the number, so a player without one still has something in that space.
        rule.onNodeWithTag("nflTeam.rosterHeadshot.kohou").assertIsDisplayed()
        rule.onNodeWithText("KK").assertIsDisplayed()
        // No number is printed on a roster row at all, whether or not the feed stated one.
        rule.onAllNodesWithText("17").assertCountEquals(0)
    }

    @Test
    fun aPlayerWithNoStatusPrintsNoStatus() {
        show(NflTeamPageFixtures.buffalo())

        rule.onNodeWithTag("nflTeam.tab.Roster").performClick()
        rule.waitForIdle()

        rule.onAllNodesWithTag("nflTeam.rosterStatus.kohou").assertCountEquals(0)
        // The status column is not silently filled with the active wording for a player the feed never described.
        rule.onAllNodesWithTag("nflTeam.rosterStatus.allen").assertCountEquals(1)
    }

    @Test
    fun aFailedRosterOffersItsOwnRetryWithoutTakingTheScheduleAway() {
        var retried = 0
        show(
            NflTeamPageFixtures.buffalo().copy(roster = null, rosterError = LoadError.Network),
            onRosterRetry = { retried++ },
        )

        rule.onNodeWithTag("nflTeam.schedule").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.tab.Roster").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("nflTeam.rosterRetry").performClick()

        assertEquals(1, retried)
    }

    @Test
    fun aKickoffIsPrintedInTheReadersZone() {
        val instant = Instant.parse("2026-09-13T17:00:00Z")

        assertEquals("Sun, Sep 13 · 1:00 PM", kickoffLabel(instant, ZoneId.of("America/New_York"), Locale.US))
        // The same instant, read from the west coast, is still Sunday morning.
        assertEquals("Sun, Sep 13 · 10:00 AM", kickoffLabel(instant, ZoneId.of("America/Los_Angeles"), Locale.US))
    }

    private fun textStyle(tag: String) = textLayout(rule.onNodeWithTag(tag)).layoutInput.style

    private fun textLayout(node: androidx.compose.ui.test.SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun season(): NflClubSchedule =
        NflClubSchedule(
            seasonYear = 2026,
            team = TeamRef(bills, name = "Buffalo Bills"),
            byeWeek = 2,
            statedByeWeek = 2,
            entries =
                listOf(
                    NflSeasonEntry.Game(1, game(home = "HOU", away = "BUF", homeScore = 31, awayScore = 36)),
                    NflSeasonEntry.Bye(2),
                    NflSeasonEntry.Game(3, game(home = "BUF", away = "MIA", homeScore = 17, awayScore = 24)),
                    NflSeasonEntry.Game(4, game(home = "BUF", away = "KC", state = GameState.Scheduled, finished = false)),
                    NflSeasonEntry.Game(5, game(home = "NYJ", away = "BUF", homeScore = 10, awayScore = 21)),
                ),
        )

    private val nicknames =
        mapOf(
            "BUF" to "Bills",
            "HOU" to "Texans",
            "MIA" to "Dolphins",
            "KC" to "Chiefs",
            "NYJ" to "Jets",
        )

    private fun game(
        home: String,
        away: String,
        homeScore: Int? = null,
        awayScore: Int? = null,
        state: GameState = GameState.Final,
        finished: Boolean = true,
    ): ClubGame =
        ClubGame(
            id = GameId(League.NFL, "$home-$away"),
            date = "2026-09-13",
            startTimeUtc = Instant.parse("2026-09-13T17:00:00Z"),
            // The feed states a nickname beside the code, and a matchup reads like hockey's because of it.
            home = TeamRef(TeamKey(League.NFL, home), shortName = nicknames[home]),
            away = TeamRef(TeamKey(League.NFL, away), shortName = nicknames[away]),
            state = state,
            finished = finished,
            homeScore = homeScore,
            awayScore = awayScore,
        )
}
