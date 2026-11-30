package net.montycasa.roux.ui.team

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.policy.NflLeagueRanking
import net.montycasa.roux.domain.policy.NflRankMetric
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Football's ranks card: the four figures the standings can rank, each with this club's value, rank and bar.
 *
 * The fixture is the captured 18 November conference table the tab actually asks for, so the values and ranks are
 * the feed's rather than hand-placed numbers that could follow a broken enum.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflRanksCardTest {
    @get:Rule
    val rule = createComposeRule()

    private val bills = TeamKey(League.NFL, "BUF")

    private fun show(ranking: NflLeagueRanking) {
        rule.setContent {
            RouxTheme {
                NflRanksCard(ranking)
            }
        }
    }

    /** The card as the tab draws it, which is where the "no ranking, no card" rule lives. */
    private fun showList(ranking: NflLeagueRanking?) {
        rule.setContent {
            RouxTheme {
                NflTeamStatsList(
                    statistics = NflTeamPageFixtures.statistics(),
                    isLoading = false,
                    error = null,
                    ranking = ranking,
                    onRetry = {},
                )
            }
        }
    }

    @Test
    fun theFourMetricsShowTheirLabelsValuesRanksAndBars() {
        show(NflTeamPageFixtures.ranking())

        listOf("Points For", "Points Against", "Point Differential", "Win Percentage").forEach { label ->
            rule.onNodeWithText(label).assertIsDisplayed()
        }
        rule.onNodeWithTag("nflTeam.ranks.value.PointsFor", useUnmergedTree = true).assertTextEquals("287")
        rule.onNodeWithTag("nflTeam.ranks.value.PointsAgainst", useUnmergedTree = true).assertTextEquals("199")
        rule.onNodeWithTag("nflTeam.ranks.value.PointDifferential", useUnmergedTree = true).assertTextEquals("+88")
        rule.onNodeWithTag("nflTeam.ranks.value.WinPercent", useUnmergedTree = true).assertTextEquals(".889")

        rule.onNodeWithTag("nflTeam.ranks.rank.PointsFor", useUnmergedTree = true).assertTextEquals("1st")
        rule.onNodeWithTag("nflTeam.ranks.rank.PointsAgainst", useUnmergedTree = true).assertTextEquals("13th")
        rule.onNodeWithTag("nflTeam.ranks.rank.PointDifferential", useUnmergedTree = true).assertTextEquals("2nd")
        rule.onNodeWithTag("nflTeam.ranks.rank.WinPercent", useUnmergedTree = true).assertTextEquals("1st")

        NflRankMetric.entries.forEach { metric ->
            rule.onNodeWithTag("nflTeam.ranks.bar.${metric.name}", useUnmergedTree = true).assertExists()
            rule.onNodeWithTag("nflTeam.ranks.barFill.${metric.name}", useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun theRankCellAlsoSpeaksTheRankOutOfTheLeague() {
        show(NflTeamPageFixtures.ranking())

        assertEquals(
            listOf("Points For, 287, 1st of 32"),
            rule
                .onNodeWithTag("nflTeam.ranks.rank.PointsFor", useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription],
        )
    }

    @Test
    fun aNullRankingDrawsNoCardAtAll() {
        showList(ranking = null)

        rule.onAllNodesWithTag("nflTeam.ranks").assertCountEquals(0)
        rule.onAllNodesWithTag("nflTeam.ranks.row.PointsFor").assertCountEquals(0)
        // The category cards are their own request and stay exactly where they were.
        rule.onNodeWithTag("nflTeam.statsCategory.passing").assertIsDisplayed()
    }

    @Test
    fun aMetricWithNoValueDrawsNoBarAndNoOrdinal() {
        // Remove this club's points-for from the captured rows: the metric has no rank, so it has no bar, while
        // every metric the feed did state keeps its own.
        val tables =
            NflTeamPageFixtures
                .standings()
                .map { table ->
                    table.copy(rows = table.rows.map { row -> if (row.team.key == bills) row.copy(pointsFor = null) else row })
                }
        show(checkNotNull(NflLeagueRanking.of(tables, bills)))

        rule.onAllNodesWithTag("nflTeam.ranks.bar.PointsFor", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithTag("nflTeam.ranks.barFill.PointsFor", useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithTag("nflTeam.ranks.rank.PointsFor", useUnmergedTree = true).assertTextEquals("—")
        rule.onNodeWithTag("nflTeam.ranks.value.PointsFor", useUnmergedTree = true).assertTextEquals("—")

        listOf(NflRankMetric.PointsAgainst, NflRankMetric.PointDifferential, NflRankMetric.WinPercent).forEach { metric ->
            rule.onNodeWithTag("nflTeam.ranks.bar.${metric.name}", useUnmergedTree = true).assertExists()
        }
    }
}
