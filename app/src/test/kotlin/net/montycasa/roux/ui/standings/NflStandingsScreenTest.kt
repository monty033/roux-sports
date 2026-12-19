@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.standings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.NflConference
import net.montycasa.roux.domain.model.NflStandingTable
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.ui.reach.assertPrimaryControlsReachable
import net.montycasa.roux.ui.scores.CREST_TAG
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Instant

/**
 * Football's table at 360 dp - the narrowest phone the layout promises - where eight numeric columns have to fit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w360dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflStandingsScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val shown = mutableStateOf(NflStandingsFixtures.state(NflStandingsTab.Division))
    private val tabs = mutableListOf<NflStandingsTab>()
    private val conferences = mutableListOf<NflConference>()
    private val opened = mutableListOf<TeamKey>()

    private fun launch(
        state: NflStandingsUiState,
        fontScale: Float = 1f,
    ) {
        shown.value = state
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(rule.density.density, fontScale)) {
                RouxTheme {
                    NflStandingsFixtures.Page(
                        shown.value,
                        onSelectTab = { tabs += it },
                        onSelectConference = { conferences += it },
                        onTeamClick = { opened += it },
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun conference(
        tab: NflStandingsTab,
        conference: NflConference = NflConference.AFC,
    ) = NflStandingsFixtures.state(tab, conference)

    private fun cell(
        abbrev: String,
        column: Int,
        section: Int = 0,
    ) = rule.onNode(
        hasTestTag("nfl.standings.cell.$column") and hasAnyAncestor(hasTestTag("nfl.standings.row.$section.$abbrev")),
        useUnmergedTree = true,
    )

    private fun ranks() = rule.onAllNodesWithTag("nfl.standings.rank", useUnmergedTree = true)

    private fun top(tag: String) =
        rule
            .onNodeWithTag(tag)
            .getUnclippedBoundsInRoot()
            .top.value

    private fun bottom(tag: String) =
        rule
            .onNodeWithTag(tag)
            .getUnclippedBoundsInRoot()
            .bottom.value

    @Test
    fun theHeaderNamesEightColumnsAndNoPointsColumn() {
        launch(conference(NflStandingsTab.Division))

        Columns.forEach { name -> rule.onNodeWithTag("nfl.standings.col.$name").assertTextEquals(name) }
        assertEquals(8, Columns.size)
        // Football has no points column: nothing of hockey's header, and no zero-filled stand-in.
        listOf("PTS", "GP", "OTL").forEach { rule.onAllNodesWithText(it).assertCountEquals(0) }
    }

    @Test
    fun theFourTabsAreOfferedAndReportTheirSelection() {
        launch(conference(NflStandingsTab.Conference))

        rule.onNodeWithTag("nfl.standings.tab.Conference").assertIsSelected()
        listOf("Division", "Conference", "League", "Bracket").forEach { name ->
            rule.onNodeWithTag("nfl.standings.tab.$name").performClick()
        }
        assertEquals(
            listOf(NflStandingsTab.Division, NflStandingsTab.Conference, NflStandingsTab.League, NflStandingsTab.Bracket),
            tabs,
        )
    }

    @Test
    fun theSwitcherChoosesAConferenceOnTheTwoPerConferenceTabsAndLeavesOnTheLeagueAndTheBracket() {
        launch(conference(NflStandingsTab.Division))
        rule.onNodeWithTag("nfl.standings.conference.NFC").performClick()
        assertEquals(listOf(NflConference.NFC), conferences)

        shown.value = conference(NflStandingsTab.League)
        rule.waitForIdle()
        rule.onAllNodesWithTag("nfl.standings.conference.AFC").assertCountEquals(0)
        rule.onAllNodesWithTag("nfl.standings.conference.NFC").assertCountEquals(0)

        shown.value = conference(NflStandingsTab.Bracket)
        rule.waitForIdle()
        rule.onAllNodesWithTag("nfl.standings.conference.AFC").assertCountEquals(0)
        rule.onAllNodesWithTag("nfl.standings.conference.NFC").assertCountEquals(0)
    }

    @Test
    fun theDivisionTabGroupsByTheFeedsDivisionNamesFourClubsEach() {
        launch(conference(NflStandingsTab.Division))

        listOf("AFC East", "AFC North", "AFC South", "AFC West").forEach { rule.onNodeWithText(it).assertExists() }
        ranks().assertCountEquals(16)
        (0..3).forEach { section ->
            val clubs =
                shown.value.tables[section]
                    .rows
                    .map { it.team.abbrev }
            assertEquals(4, clubs.size)
            clubs.forEach { rule.onNodeWithTag("nfl.standings.row.$section.$it").assertExists() }
        }
    }

    @Test
    fun theLeagueTabIsOneUntitledTableOfThirtyTwoClubs() {
        launch(conference(NflStandingsTab.League))

        ranks().assertCountEquals(32)
        assertEquals("1", ranks()[0].fetchSemanticsNode().textOf())
        // No conference or division name over it: the tab already says what the page is.
        rule.onAllNodesWithText("American Football Conference").assertCountEquals(0)
        rule.onAllNodesWithTag("nfl.standings.playoffLine").assertCountEquals(0)
    }

    @Test
    fun aTiedRecordShowsThreeNumbers() {
        launch(conference(NflStandingsTab.Conference, NflConference.NFC))

        // New York is 5-3-1 and the line must say so, with the tie, in the three columns.
        cell("NYG", 0).assertTextEquals("5")
        cell("NYG", 1).assertTextEquals("3")
        cell("NYG", 2).assertTextEquals("1")
        // And a club with no ties prints its zero rather than leaving the column blank: a football record is W-L-T.
        cell("SF", 2).assertTextEquals("0")
    }

    @Test
    fun theFigureColumnsDrawTheFeedsOwnStrings() {
        launch(conference(NflStandingsTab.Conference, NflConference.AFC))

        cell("BUF", 3).assertTextEquals(".889")
        cell("BUF", 4).assertTextEquals("287")
        cell("BUF", 5).assertTextEquals("199")
        cell("BUF", 6).assertTextEquals("+88")
        cell("BUF", 7).assertTextEquals("W5")
        cell("CLE", 6).assertTextEquals("-32")
    }

    @Test
    fun aBlankStaysBlankAndARealZeroStaysZero() {
        val missing = NflStandingsFixtures.bareRow("AAA")
        val zero = NflStandingsFixtures.bareRow("BBB").copy(wins = 0, losses = 0, ties = 0, pointsFor = 0, differential = 0)
        launch(
            conference(NflStandingsTab.League).copy(tables = listOf(NflStandingTable("", listOf(missing, zero)))),
        )

        (0..7).forEach { column -> cell("AAA", column).assertTextEquals("") }
        // A club that really has scored nothing says 0, the one thing a missing figure must never say.
        cell("BBB", 0).assertTextEquals("0")
        cell("BBB", 4).assertTextEquals("0")
        cell("BBB", 6).assertTextEquals("0")
        cell("BBB", 3).assertTextEquals("")
        cell("BBB", 7).assertTextEquals("")
    }

    @Test
    fun aMissingTieBlanksTheWholeRecordRatherThanInventingAZero() {
        val partial = NflStandingsFixtures.bareRow("CCC").copy(wins = 5, losses = 3)
        launch(conference(NflStandingsTab.League).copy(tables = listOf(NflStandingTable("", listOf(partial)))))

        (0..2).forEach { column -> cell("CCC", column).assertTextEquals("") }
    }

    @Test
    fun theNfcPlayoffLineSitsAfterTheSeventhSeedAndTheSeededClubsAreAboveIt() {
        launch(conference(NflStandingsTab.Conference, NflConference.NFC))

        val line = "nfl.standings.playoffLine"
        // Seven clubs above it, in seed order, and the eighth below. The feed's own table lists the third and fourth
        // seeds under the eighth and ninth; the line would have crossed two playoff clubs without the seed order.
        listOf("SF", "DET", "NYG", "CAR", "MIN", "CHI", "GB").forEach { above ->
            assertTrue("$above is above the line", bottom("nfl.standings.row.0.$above") <= top(line))
        }
        listOf("SEA", "LAR", "DAL").forEach { below ->
            assertTrue("$below is below the line", top("nfl.standings.row.0.$below") >= bottom(line))
        }
        rule.onAllNodesWithTag(line).assertCountEquals(1)
    }

    @Test
    fun aClubRowIsDrawnAtTheSameSizesAsHockeys() {
        launch(conference(NflStandingsTab.Conference, NflConference.NFC))

        // The crest is hockey's 34 dp and the rank gutter its 18 dp: a reader who learned one standings page should be
        // able to read the other without re-measuring anything. Football had shrunk both to buy room for its eighth
        // column, and it is the table that should give, not the artwork.
        val crest = rule.onAllNodesWithTag(CREST_TAG, useUnmergedTree = true)[0].getUnclippedBoundsInRoot()
        assertEquals(34f, (crest.bottom - crest.top).value, 0.5f)
        assertEquals(34f, (crest.right - crest.left).value, 0.5f)

        val rank = ranks()[0].getUnclippedBoundsInRoot()
        assertEquals(18f, (rank.right - rank.left).value, 0.5f)
    }

    @Test
    fun theAfcPlayoffLineSitsBetweenClevelandAndNewEngland() {
        launch(conference(NflStandingsTab.Conference, NflConference.AFC))

        assertTrue(bottom("nfl.standings.row.0.CLE") <= top("nfl.standings.playoffLine"))
        assertTrue(top("nfl.standings.row.0.NE") >= bottom("nfl.standings.playoffLine"))
        // The gutter shows the feed's seed, not the row's place.
        assertEquals("7", ranks()[6].fetchSemanticsNode().textOf())
    }

    @Test
    fun aConferenceWhoseSeventhSeedTheFeedDidNotStateDrawsNoLine() {
        val unseeded = NflStandingsFixtures.afc.rows.map { it.copy(playoffSeed = null) }
        launch(conference(NflStandingsTab.Conference).copy(tables = listOf(NflStandingTable("American Football Conference", unseeded))))

        rule.onAllNodesWithTag("nfl.standings.playoffLine").assertCountEquals(0)
        // And its gutter is blank rather than counting rows: that would be a seed this app invented.
        assertEquals("", ranks()[0].fetchSemanticsNode().textOf())
    }

    @Test
    fun theDivisionTabDrawsNoPlayoffLine() {
        launch(conference(NflStandingsTab.Division))

        rule.onAllNodesWithTag("nfl.standings.playoffLine").assertCountEquals(0)
    }

    @Test
    fun aRowIsAtLeastFortyEightDpAndOpensItsClub() {
        launch(conference(NflStandingsTab.Conference))

        val rows =
            shown.value.tables
                .single()
                .rows
        rows.forEach { row ->
            val bounds = rule.onNodeWithTag("nfl.standings.row.0.${row.team.abbrev}").getUnclippedBoundsInRoot()
            assertTrue("${row.team.abbrev} is ${bounds.height}", bounds.height >= 48.dp)
        }
        rule.onNodeWithTag("nfl.standings.row.0.BUF").performClick()
        assertEquals(listOf(rows.first().team.key), opened)
    }

    @Test
    fun theControlsPassTheReachAuditOnEveryTab() {
        launch(conference(NflStandingsTab.Division))
        NflStandingsTab.entries.forEach { tab ->
            shown.value = conference(tab)
            rule.waitForIdle()
            // Division / Conference / League is the page's main choice, so it is the one primary control on every
            // tab; the conference strip is the second choice and is drawn as the sub-nav.
            val primaries = arrayOf("nfl.standings.tab")
            // The bar the test reserves declares its own three, which the screen is audited against.
            rule.assertPrimaryControlsReachable(*(primaries + arrayOf("test.nav.Scores", "test.nav.Standings", "test.nav.Teams")))
        }
    }

    /** A page whose selection really moves, as the view model's does, so a swipe can be followed by another. */
    private fun launchLive(
        tab: NflStandingsTab,
        startingConference: NflConference = NflConference.AFC,
    ) {
        shown.value = conference(tab, startingConference)
        rule.setContent {
            RouxTheme {
                NflStandingsFixtures.Page(
                    shown.value,
                    onSelectTab = {
                        tabs += it
                        shown.value = conference(it, shown.value.conference)
                    },
                    onSelectConference = {
                        conferences += it
                        shown.value = shown.value.copy(conference = it)
                    },
                    onTeamClick = { opened += it },
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun aSwipeWalksOneAxisThatIncludesTheConference() {
        launchLive(NflStandingsTab.Division)

        // Division-AFC -> Division-NFC -> Conference-AFC -> ...: one list walked in order, the way hockey's standings
        // pager walks its pages, so the conference is something a swipe reaches rather than a strip it can never leave.
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        // Division-AFC -> Division-NFC -> Conference-AFC: the axis crosses the conference and then the mode, and both
        // strips follow it.
        assertEquals(listOf(NflConference.NFC, NflConference.AFC), conferences)
        assertEquals(listOf(NflStandingsTab.Conference), tabs)
    }

    @Test
    fun theIncomingConferenceIsDrawnBeforeTheGestureSettles() {
        launchLive(NflStandingsTab.Division, startingConference = NflConference.AFC)

        // Half a drag, held. Nothing has settled and no callback has fired, yet the page being slid in has to be drawing
        // its own conference already: answering it with the outgoing one is the flicker - the old table, then a repaint.
        rule.onRoot().performTouchInput {
            down(Offset(left + 140f, centerY))
            moveBy(Offset(-140f, 0f))
        }
        rule.waitForIdle()

        val giants = rule.onAllNodesWithText("Giants", useUnmergedTree = true).fetchSemanticsNodes()
        rule.onRoot().performTouchInput { cancel() }
        assertTrue("the incoming NFC page must draw its own clubs mid-gesture, found ${giants.size}", giants.isNotEmpty())
    }

    @Test
    fun aSwipeOnTheConferenceTableMovesAfcToNfc() {
        launchLive(NflStandingsTab.Conference, startingConference = NflConference.AFC)

        // The complaint this answers: the conference strip was the one choice a swipe could not make.
        rule.onRoot().performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals(listOf(NflConference.NFC), conferences)
        assertEquals(emptyList<NflStandingsTab>(), tabs)
    }

    @Test
    fun aShortSwipeTurnsThePageAsItDoesOnHockey() {
        launchLive(NflStandingsTab.Division)

        // A drag on the club, not on the figures: the club is the frozen half, so it belongs to the pager, and a swipe
        // as short as the hockey page accepts must turn this page even though the figures can now scroll.
        rule.onRoot().performTouchInput {
            swipeLeft(startX = left + 140f, endX = left + 20f, durationMillis = 100)
        }
        rule.waitForIdle()

        // Division-AFC -> Division-NFC: the conference is the next page on the axis.
        assertEquals(listOf(NflConference.NFC), conferences)
    }

    @Test
    fun aBackwardSwipeOnTheFirstTabDoesNothing() {
        launchLive(NflStandingsTab.Division)

        rule.onRoot().performTouchInput { swipeRight() }
        rule.waitForIdle()

        assertEquals(emptyList<NflStandingsTab>(), tabs)
    }

    @Test
    fun theMainChoiceIsDrawnAsChipsAndSitsBelowTheConferenceStrip() {
        launch(conference(NflStandingsTab.Conference))

        // Hockey's order, and hockey's styling: the narrow choice (conference) is the outlined sub-nav above, the main
        // choice is filled chips at the bottom. It was reversed - the main choice wore the outline.
        val conferenceTop =
            rule.onNodeWithTag("nfl.standings.conference", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        val tabTop = rule.onNodeWithTag("nfl.standings.tab", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("conference strip sits above the main choice", conferenceTop < tabTop)
        rule.onNodeWithTag("nfl.standings.tab.Conference").assertIsSelected()
    }

    @Test
    fun theFiguresScrollBehindTheClubAt360() {
        launch(conference(NflStandingsTab.League))

        // Eight columns at hockey's spacing do not fit a 360 dp phone, and the cushion between them is what keeps eight
        // monospace figures readable, so the figures scroll. The club does not: rank, crest and name are the frozen half,
        // which is also the half a swipe turns the page on.
        val travel = figuresTravel()
        println("MEASURED 360 dp: figures travel=$travel px")
        assertTrue("the eight figures must have somewhere to scroll, travel=$travel", travel > 0f)

        val rank = { rule.onAllNodesWithTag("nfl.standings.rank", useUnmergedTree = true)[0].getUnclippedBoundsInRoot() }
        val firstCell = { rule.onAllNodesWithTag("nfl.standings.cell.0", useUnmergedTree = true)[0].getUnclippedBoundsInRoot() }
        val rankBefore = rank().left
        val cellBefore = firstCell().left

        rule.onNodeWithTag("nfl.standings.figures").performTouchInput { swipeLeft() }
        rule.waitForIdle()

        assertEquals("the club column stays where it was", rankBefore, rank().left)
        assertTrue("the figures moved instead: $cellBefore -> ${firstCell().left}", firstCell().left < cellBefore)
    }

    @Test
    fun atDoubleTypeTheFiguresScrollAndTheClubStaysPut() {
        launch(conference(NflStandingsTab.League), fontScale = 2f)

        val travel = figuresTravel()
        println("MEASURED 2x type: figures travel=$travel px")
        assertTrue("double type must scroll, travel=$travel", travel > 0f)
    }

    /** How far the figures can slide: the scroll range the frozen club leaves them. */
    private fun figuresTravel(): Float =
        rule
            .onNodeWithTag("nfl.standings.figures")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
            ?.maxValue
            ?.invoke() ?: 0f

    @Test
    fun loadingAndEmptyAndErrorSayWhatTheyAre() {
        launch(NflStandingsUiState())
        rule.onNodeWithText("Loading standings…").assertExists()

        shown.value = NflStandingsUiState(loading = false)
        rule.waitForIdle()
        rule.onNodeWithText("No table yet.").assertExists()

        shown.value = NflStandingsUiState(loading = false, error = LoadError.Http(503))
        rule.waitForIdle()
        rule.onNodeWithText("Couldn’t load standings. Try again.").assertExists()
        rule.onNodeWithTag("nfl.standings.retry").assertExists()
    }

    @Test
    fun aStaleTableKeepsItsRowsAndOffersARetry() {
        launch(
            conference(NflStandingsTab.Conference)
                .copy(stale = Freshness.Stale(Instant.parse("2026-11-24T14:00:00Z")), error = LoadError.Http(503)),
        )

        rule.onNodeWithText("Couldn’t refresh. Showing saved standings.").assertExists()
        rule.onNodeWithTag("nfl.standings.retry").assertExists()
        rule.onNodeWithTag("nfl.standings.row.0.BUF").assertExists()
    }
}

private val Columns = listOf("W", "L", "T", "PCT", "PF", "PA", "DIFF", "STRK")

/** The text a node draws, from the semantics tree. */
private fun SemanticsNode.textOf(): String =
    config
        .getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }
        .orEmpty()
