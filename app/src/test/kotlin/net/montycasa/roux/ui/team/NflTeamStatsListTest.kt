package net.montycasa.roux.ui.team

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.policy.NflLeagueRanking
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Football's Team Stats tab: the feed's own categories and values, with silence left as silence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
class NflTeamStatsListTest {
    @get:Rule
    val rule = createComposeRule()

    private fun show(
        statistics: NflTeamStatistics? = NflTeamPageFixtures.statistics(),
        isLoading: Boolean = false,
        error: LoadError? = null,
        ranking: NflLeagueRanking? = null,
        onRetry: () -> Unit = {},
    ) {
        rule.setContent {
            RouxTheme {
                NflTeamStatsList(
                    statistics = statistics,
                    isLoading = isLoading,
                    error = error,
                    ranking = ranking,
                    onRetry = onRetry,
                )
            }
        }
    }

    @Test
    fun aCategoryHeadingIsDrawnFromTheFeed() {
        show()

        rule.onNodeWithTag("nflTeam.statsCategory.passing").assertIsDisplayed()
        rule.onNodeWithText("Passing").assertIsDisplayed()
        rule.onNodeWithText("Rushing").assertIsDisplayed()
    }

    @Test
    fun aRowPairsTheFeedsLabelWithItsValue() {
        show()

        rule.onNodeWithTag("nflTeam.statsLabel.passing.CMP%").assertTextEquals("Completion Percentage")
        rule.onNodeWithTag("nflTeam.statsValue.passing.CMP%").assertTextEquals("63.3")
        rule.onNodeWithTag("nflTeam.statsValue.passing.CMP-ATT").assertTextEquals("205-324")
    }

    @Test
    fun oneStatIsOneLineTallWhateverTheFeedStatesElsewhere() {
        show()

        // CMP% carries a per-game figure in the feed and CMP-ATT does not; both rows are one line, so the tab has no
        // ragged mix of tall and short rows.
        val percentage = rule.onNodeWithTag("nflTeam.statsRow.passing.CMP%").getUnclippedBoundsInRoot()
        val compound = rule.onNodeWithTag("nflTeam.statsRow.passing.CMP-ATT").getUnclippedBoundsInRoot()

        assertEquals(
            "a stat's row height",
            (percentage.bottom - percentage.top).value,
            (compound.bottom - compound.top).value,
            0.5f,
        )
    }

    @Test
    fun thePerGameFigureIsNotDrawnAtAll() {
        show()

        // The feed states per-game stats as their own rows ("Net Passing Yards Per Game"), so no row grows a second.
        rule.onAllNodesWithText("per game 62.541").assertCountEquals(0)
        rule.onAllNodesWithTag("nflTeam.statsPerGame.passing.CMP%").assertCountEquals(0)
    }

    @Test
    fun aFailedLoadDrawsLoadFailureAndTheSharedRetryThatCallsBack() {
        var retried = 0
        show(statistics = null, error = LoadError.Network, onRetry = { retried++ })

        rule.onNodeWithTag("nflTeam.stats.failure").assertIsDisplayed()
        rule.onNodeWithTag("nflTeam.statsRetry").assertIsDisplayed().performClick()

        assertEquals("the shared retry reports once", 1, retried)
    }
}
