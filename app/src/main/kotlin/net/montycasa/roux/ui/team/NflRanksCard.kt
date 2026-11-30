@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.team

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.montycasa.roux.R
import net.montycasa.roux.domain.model.NflStandingRow
import net.montycasa.roux.domain.policy.NflLeagueRanking
import net.montycasa.roux.domain.policy.NflRankMetric
import net.montycasa.roux.ui.common.MetricRankRow

/**
 * Football's league ranks, drawn above the category cards with the same card anatomy the tab already uses.
 *
 * The ranks are a projection of the standings the page already loads: points for, points against, point
 * differential and win percentage, each with this club's value and its competition rank out of every club the
 * tables state. A metric the club has no value for gets a dash and no bar.
 *
 * With no ranking there is no card at all - not an empty surface and not a placeholder row - so the list that owns
 * this card guards the null and this composable is only ever called with a ranking it can draw.
 */
@Composable
internal fun NflRanksCard(
    ranking: NflLeagueRanking,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("nflTeam.ranks"),
    ) {
        Text(
            text = stringResource(R.string.nfl_team_ranks_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f),
        )
        NflRankMetric.entries.forEach { metric ->
            MetricRankRow(
                label = stringResource(metric.label),
                value = metric.valueText(ranking.row),
                rank = ranking.rankOf(metric),
                clubCount = ranking.clubCount,
                barFraction = ranking.barFractionOf(metric),
                tagPrefix = "nflTeam.ranks",
                tagKey = metric.name,
            )
        }
    }
}

/** The metric's label, which is the tab's own wording for the feed's figure. */
private val NflRankMetric.label: Int
    get() =
        when (this) {
            NflRankMetric.PointsFor -> R.string.nfl_team_ranks_points_for
            NflRankMetric.PointsAgainst -> R.string.nfl_team_ranks_points_against
            NflRankMetric.PointDifferential -> R.string.nfl_team_ranks_point_differential
            NflRankMetric.WinPercent -> R.string.nfl_team_ranks_win_percentage
        }

/**
 * The value as a reader expects it: points as whole numbers, a differential with its sign, and the win percentage
 * exactly as the feed displays it (".900"). A figure the feed did not state is the em dash, never a zero.
 */
private fun NflRankMetric.valueText(row: NflStandingRow): String =
    when (this) {
        NflRankMetric.PointsFor -> row.pointsFor?.toString()
        NflRankMetric.PointsAgainst -> row.pointsAgainst?.toString()
        NflRankMetric.PointDifferential -> row.differential?.let { if (it > 0) "+$it" else it.toString() }
        NflRankMetric.WinPercent -> row.winPercent
    } ?: "—"
