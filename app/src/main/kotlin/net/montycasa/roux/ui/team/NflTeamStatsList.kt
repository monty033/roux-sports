@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.team

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.montycasa.roux.R
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.model.NflStatCategory
import net.montycasa.roux.domain.model.NflStatLine
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.ui.common.LoadFailure

private val VALUE_WIDTH = 72.dp

/**
 * The Team Stats tab: the club's season values, one section per category, in the feed's own order.
 *
 * The card's surface, corners, padding and title follow hockey's Team Stats tab, so the two sports' tabs read as the
 * same place. Nothing about the categories is typed here: the headings and labels are the feed's `displayName` values,
 * and the value is its `displayValue` - the only value every stat line carries.
 *
 * A line with a per-game value grows a second, muted line beneath the number. A line without one draws no second line;
 * silence is not filled with a zero.
 */
@Composable
internal fun NflTeamStatsList(
    statistics: NflTeamStatistics?,
    isLoading: Boolean,
    error: LoadError?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        statistics != null -> {
            NflTeamStatsCard(statistics, modifier)
        }

        error != null -> {
            LoadFailure(
                message = stringResource(R.string.nfl_team_stats_failed),
                onRetry = onRetry,
                retryTag = "nflTeam.statsRetry",
                modifier = modifier,
                tagPrefix = "nflTeam.stats",
            )
        }

        isLoading -> {
            Text(
                text = stringResource(R.string.nfl_team_stats_loading),
                style = MaterialTheme.typography.bodyMedium,
                modifier = modifier.padding(16.dp).testTag("nflTeam.statsLoading"),
            )
        }

        else -> {
            LoadFailure(
                message = stringResource(R.string.nfl_team_stats_failed),
                onRetry = onRetry,
                retryTag = "nflTeam.statsRetry",
                modifier = modifier,
                tagPrefix = "nflTeam.stats",
            )
        }
    }
}

/** One card on the club page's surface, with a section per category in feed order. */
@Composable
private fun NflTeamStatsCard(
    statistics: NflTeamStatistics,
    modifier: Modifier,
) {
    LazyColumn(
        modifier = modifier.testTag("nflTeam.stats"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(14.dp)
                    .testTag("nflTeam.statsCard"),
            ) {
                Text(
                    stringResource(R.string.team_tab_team_stats).uppercase(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                statistics.categories.forEachIndexed { index, category ->
                    if (index > 0) Spacer(Modifier.height(12.dp))
                    CategorySection(category)
                }
            }
        }
    }
}

@Composable
private fun CategorySection(category: NflStatCategory) {
    Column(Modifier.fillMaxWidth().testTag("nflTeam.statsCategory.${category.name}")) {
        Text(
            text = category.displayName,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        category.stats.forEach { line ->
            StatRow(category, line)
        }
    }
}

@Composable
private fun StatRow(
    category: NflStatCategory,
    line: NflStatLine,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag("nflTeam.statsRow.${category.name}.${line.abbreviation}"),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = line.label,
                modifier = Modifier.weight(1f).testTag("nflTeam.statsLabel.${category.name}.${line.abbreviation}"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = line.value,
                modifier =
                    Modifier
                        .width(VALUE_WIDTH)
                        .testTag("nflTeam.statsValue.${category.name}.${line.abbreviation}"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        // No per-game value means no second line: the feed's silence is not a zero. The line spans the row and ends
        // under the value, so a figure wider than the 72 dp value column is still read on one line.
        line.perGameValue?.let { perGame ->
            Text(
                text = stringResource(R.string.nfl_team_stats_per_game, perGame),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("nflTeam.statsPerGame.${category.name}.${line.abbreviation}"),
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
