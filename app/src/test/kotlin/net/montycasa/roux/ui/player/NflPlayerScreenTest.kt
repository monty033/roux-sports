package net.montycasa.roux.ui.player

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChildAt
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import net.montycasa.roux.domain.model.NflPlayerId
import net.montycasa.roux.ui.team.NflTeamPageFixtures
import net.montycasa.roux.ui.team.NflTeamPageScreen
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The football player page: its header, summary and feed-built game log, and the roster row that opens it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflPlayerScreenTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theHeaderRendersTheProfileFactsTheFeedStates() {
        show(loaded())

        rule.onNodeWithTag("nflPlayer.name").assertTextEquals("Jared Goff")
        rule.onNodeWithTag("nflPlayer.identity").assertTextEquals("#16 · QB")
        rule.onNodeWithTag("nflPlayer.team").assertTextEquals("Detroit Lions")
        // The paragraph of facts is the Info tab's rows, as it is on hockey's page: the header names the player.
        rule.onNodeWithTag("nflPlayer.facts").assertDoesNotExist()
        rule.onNodeWithTag("nflPlayer.info").assertDoesNotExist()
    }

    /** Hockey's player page is a pager of tabs; football's now is, with the facts on a card instead of under the name. */
    @Test
    fun thePageOpensOnTheSeasonAndTheInfoTabStatesTheProfileFacts() {
        show(loaded())

        rule.onNodeWithTag("nflPlayer.tab.Season").assertIsSelected()
        rule.onNodeWithTag("nflPlayer.tab.Info").performClick()
        rule.waitForIdle()

        // Each row is a label over its value, so the value is the row's second child.
        fun value(
            tag: String,
            expected: String,
        ) = rule.onNodeWithTag(tag).onChildAt(1).assertTextEquals(expected)
        // The feed states no full position wording for this player, so the row prints the code it did state.
        value("nflPlayer.info.position", "QB")
        value("nflPlayer.info.jersey", "#16")
        value("nflPlayer.info.height", "6' 4\"")
        value("nflPlayer.info.weight", "217 lbs")
        value("nflPlayer.info.age", "32")
        value("nflPlayer.info.college", "California")
        value("nflPlayer.info.experience", "11th Season")
    }

    /** A swipe on the pager moves one tab, the way it does on hockey's page. */
    @Test
    fun aSwipeMovesToTheNextTab() {
        show(loaded())

        rule.onNodeWithTag("nflPlayer.pager").performTouchInput { swipeLeft() }
        rule.waitForIdle()

        rule.onNodeWithTag("nflPlayer.tab.GameLog").assertIsSelected()
    }

    @Test
    fun theSeasonSummaryRendersTheFeedsOwnValues() {
        show(loaded())

        rule.onNodeWithTag("nflPlayer.summary.passingYards.label").assertTextEquals("Passing Yards")
        rule.onNodeWithTag("nflPlayer.summary.passingYards").assertTextEquals("2,716")
        rule.onNodeWithTag("nflPlayer.summary.adjQBR").assertTextEquals("63.9")
    }

    /** The log's headings come from the feed, and the newest game is the first row whatever order the log holds. */
    @Test
    fun theGameLogRendersTheFeedsColumnsNewestGameFirst() {
        show(loaded())
        rule.onNodeWithTag("nflPlayer.tab.GameLog").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflPlayer.log.header.completions").assertTextEquals("CMP")
        rule.onNodeWithTag("nflPlayer.log.header.rushingYards").assertTextEquals("YDS")
        rule.onNodeWithTag("nflPlayer.log.label.0").assertTextEquals("Nov 26 · vs CHI · L")
        rule.onNodeWithTag("nflPlayer.log.row.0.completions").assertTextEquals("25")
        rule.onNodeWithTag("nflPlayer.log.label.1").assertTextEquals("Nov 20 · @ GB · W")
        rule.onNodeWithTag("nflPlayer.log.row.1.completions").assertTextEquals("19")
    }

    /** A stat the feed did not state leaves an empty cell: no zero and no dash are printed in its place. */
    @Test
    fun aMissingStatPrintsNothing() {
        show(loaded())
        rule.onNodeWithTag("nflPlayer.tab.GameLog").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflPlayer.log.row.0.interceptions").assertTextEquals("")
        rule.onNodeWithText("-").assertDoesNotExist()
        rule.onAllNodesWithTag("nflPlayer.log.row.0.interceptions").assertCountEquals(1)
    }

    @Test
    fun aRosterRowOpensItsPlayersFootballPage() {
        val opened = mutableListOf<NflPlayerId>()
        rule.setContent {
            RouxTheme {
                NflTeamPageScreen(
                    state = NflTeamPageFixtures.buffalo(),
                    onBack = {},
                    onPlayerClick = { opened += it },
                )
            }
        }
        rule.onNodeWithTag("nflTeam.tab.Roster").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("nflTeam.rosterRow.allen").performClick()

        assertEquals(listOf(NflPlayerId("allen")), opened)
    }

    private fun show(state: NflPlayerUiState) {
        rule.setContent {
            RouxTheme {
                NflPlayerScreen(
                    state = state,
                    onBack = {},
                    onRetry = {},
                )
            }
        }
    }

    private fun loaded() = NflPlayerFixtures.goff()
}
