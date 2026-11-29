package net.montycasa.roux.ui.team

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.NflTeamStatistics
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
        onRetry: () -> Unit = {},
    ) {
        rule.setContent {
            RouxTheme {
                NflTeamStatsList(
                    statistics = statistics,
                    isLoading = isLoading,
                    error = error,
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
    fun aRowWithNoPerGameValueDrawsNoSecondLine() {
        show()

        rule.onNodeWithTag("nflTeam.statsPerGame.passing.CMP%").assertTextEquals("per game 62.541")
        // Comp-Att is the compound the feed gives no per-game value; it must not grow a "per game" line.
        rule.onAllNodesWithTag("nflTeam.statsPerGame.passing.CMP-ATT").assertCountEquals(0)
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
